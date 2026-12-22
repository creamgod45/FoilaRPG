package dev.foila.rpg.economy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 經濟服務：線上玩家餘額的記憶體快取，加上非同步寫入（write-behind）。
 *
 * <h2>為什麼是快取</h2>
 * Vault 的方法是同步回傳結果，而資料庫 I/O 是非同步的。因此餘額以記憶體為準：
 * 交易在快取內立即生效並回傳結果，再把交易排入該玩家的寫入佇列。
 *
 * <h2>寫入規則</h2>
 * <ul>
 *   <li>每位玩家同時只有一批寫入在進行（{@code flushing}），批次依發生順序寫入，因此資料庫的餘額與紀錄順序與記憶體一致。</li>
 *   <li>每批在一個資料庫交易內完成：更新餘額快照並插入所有交易紀錄，要嘛全部寫入，要嘛全部回滾。</li>
 *   <li>寫入失敗時，該批交易放回佇列前端，{@code retryDelayMs} 後重試，不會遺失也不會亂序。</li>
 *   <li>玩家離線時先移出快取，但會等待未寫入的交易全部寫完（{@link #unload}）。</li>
 *   <li>重新上線時，讀取餘額會排在上一次登入的交易全部寫完之後；否則會讀到尚未寫入的舊餘額，
 *       之後的寫入又以絕對餘額覆寫，造成金額遺失。</li>
 *   <li>每筆交易帶唯一的 {@code txId}，寫入層以它辨識已寫入的紀錄（重試不重複），
 *       並檢查資料庫餘額與帳本是否連續（見 {@link EconomyRepository}）。</li>
 * </ul>
 *
 * <h2>貨幣</h2>
 * 每位玩家每種貨幣（= 世界群組）各有一份餘額，帳本也各自連續；載入時一次讀入所有已設定的貨幣。
 * 不帶貨幣的方法用 {@link CurrencyResolver} 決定玩家目前的貨幣。貨幣之間沒有兌換：
 * {@link #transfer} 只允許同一種貨幣。
 *
 * <h2>執行緒</h2>
 * 所有公開方法都只做記憶體操作與非同步呼叫，不在呼叫端等待資料庫，因此可以在任何執行緒上呼叫。
 */
public final class EconomyService implements EconomyBridge {

    /** 預設的寫入失敗重試間隔（毫秒）。 */
    public static final long DEFAULT_RETRY_MS = 5_000L;

    /** 原因與來源插件名稱的最大長度（與資料表欄位一致）。 */
    static final int TEXT_MAX = 64;

    private final EconomyStore store;
    private final ScheduledExecutorService retry;
    private final long retryDelayMs;
    /** 貨幣代號 → 設定（保持設定檔順序）。 */
    private final Map<String, CurrencyDef> currencies;
    private final CurrencyResolver resolver;
    private final Logger log;

    private final ConcurrentHashMap<UUID, Account> accounts = new ConcurrentHashMap<>();
    /** 仍有未寫入交易（或寫入中）的帳戶，包含已卸載但尚未寫完的帳戶。 */
    private final Set<Account> unflushed = ConcurrentHashMap.newKeySet();
    /** 已離線但仍有交易未寫完的玩家：值在全部寫完時完成。重新載入要等它。 */
    private final Map<UUID, CompletableFuture<Void>> draining = new ConcurrentHashMap<>();

    /**
     * 單一貨幣（{@link CurrencyDef#LEGACY}）：分貨幣前的行為，給測試與沒有設定多種貨幣時使用。
     *
     * @param store               持久化層
     * @param retry               重試排程器（由插件擁有並在關閉時停止）
     * @param retryDelayMs        寫入失敗後的重試間隔
     * @param startingBalanceCents 玩家首次載入（無資料列）時的初始餘額，會記入交易紀錄
     * @param log                 錯誤記錄
     */
    public EconomyService(EconomyStore store, ScheduledExecutorService retry, long retryDelayMs,
                          long startingBalanceCents, Logger log) {
        this(store, retry, retryDelayMs,
                List.of(new CurrencyDef(CurrencyDef.LEGACY, "金幣", "金幣", startingBalanceCents)),
                CurrencyResolver.fixed(CurrencyDef.LEGACY), log);
    }

    /**
     * @param store        持久化層
     * @param retry        重試排程器（由插件擁有並在關閉時停止）
     * @param retryDelayMs 寫入失敗後的重試間隔
     * @param currencies   所有貨幣（至少一種，代號不可重複）
     * @param resolver     決定玩家或世界使用哪種貨幣；回傳的代號必須在 currencies 裡
     * @param log          錯誤記錄
     */
    public EconomyService(EconomyStore store, ScheduledExecutorService retry, long retryDelayMs,
                          List<CurrencyDef> currencies, CurrencyResolver resolver, Logger log) {
        if (retryDelayMs < 1) {
            throw new IllegalArgumentException("重試間隔必須 >= 1 毫秒");
        }
        if (currencies.isEmpty()) {
            throw new IllegalArgumentException("至少要有一種貨幣");
        }
        Map<String, CurrencyDef> m = new LinkedHashMap<>();
        for (CurrencyDef c : currencies) {
            if (m.putIfAbsent(c.id(), c) != null) {
                throw new IllegalArgumentException("貨幣代號重複：" + c.id());
            }
        }
        this.store = store;
        this.retry = retry;
        this.retryDelayMs = retryDelayMs;
        this.currencies = Collections.unmodifiableMap(m);
        this.resolver = resolver;
        this.log = log;
    }

    /** 已設定的貨幣（設定檔順序）。 */
    public Map<String, CurrencyDef> currencies() {
        return currencies;
    }

    /** 是否完全沒有載入中、已載入或尚未寫完的帳戶（一次性匯入要在這個狀態下進行）。 */
    public boolean idle() {
        return accounts.isEmpty() && unflushed.isEmpty() && draining.isEmpty();
    }

    /**
     * 載入玩家的餘額（玩家上線時呼叫）。已載入或載入中時回傳同一個 future，不會重複讀取。
     * 若上一次登入還有交易未寫完，會等它們寫完才讀取餘額。
     * 失敗時會移除該帳戶，下次上線再試。
     *
     * <p>如果帳戶先前因為離線交易被暫時載入（{@link #ensureLoaded}），直接沿用同一份，
     * 並改為常駐（直到 {@link #unload}），所以線上快取與離線交易永遠是同一份資料，不會衝突。
     */
    public CompletableFuture<Void> load(UUID player) {
        return loadAccount(player, true).loadFuture;
    }

    private Account loadAccount(UUID player, boolean pin) {
        boolean[] created = {false};
        @SuppressWarnings("unchecked")
        CompletableFuture<Void>[] previous = new CompletableFuture[1];
        Account account = accounts.compute(player, (id, existing) -> {
            if (existing != null) {
                if (pin) {
                    existing.pinned = true;
                }
                return existing;
            }
            created[0] = true;
            // 與 unload 的 compute 在同一個鍵上互斥，因此看得到最新的未寫完狀態
            previous[0] = draining.get(id);
            Account a = new Account(id);
            a.pinned = pin;
            return a;
        });
        if (created[0]) {
            CompletableFuture<Void> before = previous[0] == null
                    ? CompletableFuture.completedFuture(null) : previous[0];
            before.thenCompose(ignored -> store.loadBalances(player))
                    .whenComplete((balance, ex) -> onLoaded(account, balance, ex));
            if (!pin) {
                scheduleOfflineEviction(account, offlineIdleMs);
            }
        }
        return account;
    }

    /** 離線帳戶：等待載入的最長時間（毫秒）。 */
    private volatile long offlineLoadTimeoutMs = 3_000L;
    /** 離線帳戶：最後一次使用後多久移出記憶體（毫秒）。 */
    private volatile long offlineIdleMs = 60_000L;

    /** 調整離線帳戶的載入逾時與閒置時間（測試用；正式環境用預設值）。 */
    public void setOfflineAccess(long loadTimeoutMs, long idleMs) {
        if (loadTimeoutMs < 1 || idleMs < 1) {
            throw new IllegalArgumentException("逾時與閒置時間必須 >= 1 毫秒");
        }
        this.offlineLoadTimeoutMs = loadTimeoutMs;
        this.offlineIdleMs = idleMs;
    }

    /**
     * 確保玩家的帳戶在記憶體中（給 Vault 對離線玩家的查詢與交易使用，例如領地租金、商店付款給離線賣家）。
     * 已載入就立即回傳；否則從資料庫讀取，<b>在呼叫端阻塞等待</b>最多 {@link #setOfflineAccess 載入逾時}。
     *
     * <p>暫時載入的帳戶與線上帳戶走同一份快取與同一套寫入規則（交易照樣寫進帳本、餘額連續性照樣檢查），
     * 閒置一段時間後自動移出；玩家在這期間上線會直接沿用它。
     *
     * @return 帳戶是否可用（逾時或資料庫錯誤時為 false）
     */
    @Override
    public boolean ensureLoaded(UUID player) {
        Account account = accounts.get(player);
        if (account == null || !account.loadFuture.isDone()) {
            account = loadAccount(player, false);
            try {
                account.loadFuture.get(offlineLoadTimeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
                log.warning("離線玩家 " + player + " 的經濟資料載入失敗或逾時：" + rootMessage(ex));
                return false;
            }
        }
        synchronized (account) {
            account.lastUsed = System.currentTimeMillis();
            return account.loaded && !account.evicted;
        }
    }

    /** 暫時載入的帳戶閒置夠久（而且沒有改成常駐）就移出；還在使用就延後再檢查。 */
    private void scheduleOfflineEviction(Account account, long delayMs) {
        try {
            retry.schedule(() -> evictIfIdle(account), delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            // 插件關閉中：flushAll 會寫完所有交易
        }
    }

    private void evictIfIdle(Account account) {
        long[] again = {-1};
        @SuppressWarnings("unchecked")
        CompletableFuture<Void>[] drained = new CompletableFuture[1];
        accounts.compute(account.uuid, (id, current) -> {
            if (current != account) {
                return current;
            }
            synchronized (account) {
                if (account.pinned) {
                    return account;
                }
                long idle = System.currentTimeMillis() - account.lastUsed;
                if (!account.loadFuture.isDone() || idle < offlineIdleMs) {
                    again[0] = Math.max(1, offlineIdleMs - Math.max(0, idle));
                    return account;
                }
                account.evicted = true;
                drained[0] = drainLocked(account);
            }
            if (!drained[0].isDone()) {
                draining.put(id, drained[0]);
            }
            return null;
        });
        if (again[0] > 0) {
            scheduleOfflineEviction(account, again[0]);
        }
        if (drained[0] != null) {
            CompletableFuture<Void> done = drained[0];
            done.whenComplete((v, ex) -> draining.remove(account.uuid, done));
        }
    }

    /** 帳戶目前是否在記憶體中（測試用）。 */
    boolean cached(UUID player) {
        return accounts.containsKey(player);
    }

    /**
     * 玩家離線：立即移出快取（之後的交易會得到 ACCOUNT_NOT_LOADED），
     * 回傳的 future 在所有未寫入的交易寫完後才完成。
     */
    public CompletableFuture<Void> unload(UUID player) {
        @SuppressWarnings("unchecked")
        CompletableFuture<Void>[] drained = new CompletableFuture[1];
        accounts.compute(player, (id, account) -> {
            if (account != null) {
                synchronized (account) {
                    account.evicted = true;
                    drained[0] = drainLocked(account);
                }
                if (!drained[0].isDone()) {
                    draining.put(id, drained[0]);
                }
            }
            return null;
        });
        if (drained[0] == null) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> done = drained[0];
        done.whenComplete((v, ex) -> draining.remove(player, done));
        return done;
    }

    /** 關閉前使用：觸發所有未寫入帳戶的寫入，回傳的 future 在全部寫完後完成。 */
    public CompletableFuture<Void> flushAll() {
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Account account : unflushed) {
            synchronized (account) {
                futures.add(drainLocked(account));
            }
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    @Override
    public String currencyOf(UUID player) {
        return resolver.currencyOf(player);
    }

    @Override
    public String currencyOfWorld(String worldName) {
        return resolver.currencyOfWorld(worldName);
    }

    @Override
    public OptionalLong balance(UUID player) {
        return balance(player, resolver.currencyOf(player));
    }

    @Override
    public OptionalLong balance(UUID player, String currency) {
        Account account = accounts.get(player);
        if (account == null || !currencies.containsKey(currency)) {
            return OptionalLong.empty();
        }
        synchronized (account) {
            return account.loaded ? OptionalLong.of(account.balances.getOrDefault(currency, 0L)) : OptionalLong.empty();
        }
    }

    @Override
    public TxResult deposit(UUID player, long amountCents, String reason, String sourcePlugin) {
        return deposit(player, resolver.currencyOf(player), amountCents, reason, sourcePlugin);
    }

    @Override
    public TxResult withdraw(UUID player, long amountCents, String reason, String sourcePlugin) {
        return withdraw(player, resolver.currencyOf(player), amountCents, reason, sourcePlugin);
    }

    @Override
    public TxResult deposit(UUID player, String currency, long amountCents, String reason, String sourcePlugin) {
        if (amountCents <= 0) {
            return new TxResult(TxResult.Status.INVALID_AMOUNT, balance(player, currency).orElse(0L));
        }
        return change(player, currency, amountCents, reason, sourcePlugin);
    }

    @Override
    public TxResult withdraw(UUID player, String currency, long amountCents, String reason, String sourcePlugin) {
        if (amountCents <= 0) {
            return new TxResult(TxResult.Status.INVALID_AMOUNT, balance(player, currency).orElse(0L));
        }
        return change(player, currency, -amountCents, reason, sourcePlugin);
    }

    /**
     * 同一種貨幣的轉帳（例如 /pay）。兩人都必須已載入；先從付款人扣款，再入帳給收款人，
     * 入帳失敗（例如收款人剛好離線）時把錢退回付款人（帳本會有一筆退回紀錄）。
     * 回傳的餘額是付款人的。
     */
    public TxResult transfer(UUID from, UUID to, String currency, long amountCents, String sourcePlugin) {
        if (from.equals(to)) {
            return new TxResult(TxResult.Status.SAME_ACCOUNT, balance(from, currency).orElse(0L));
        }
        if (amountCents <= 0) {
            return new TxResult(TxResult.Status.INVALID_AMOUNT, balance(from, currency).orElse(0L));
        }
        if (balance(to, currency).isEmpty()) {
            return new TxResult(currencies.containsKey(currency) ? TxResult.Status.ACCOUNT_NOT_LOADED
                    : TxResult.Status.UNKNOWN_CURRENCY, balance(from, currency).orElse(0L));
        }
        TxResult out = change(from, currency, -amountCents, "pay-to:" + to, sourcePlugin);
        if (!out.ok()) {
            return out;
        }
        TxResult in = change(to, currency, amountCents, "pay-from:" + from, sourcePlugin);
        if (in.ok()) {
            return out;
        }
        TxResult refund = change(from, currency, amountCents, "pay-refund", sourcePlugin);
        if (!refund.ok()) {
            log.severe("轉帳退款失敗：" + from + " 的 " + amountCents + " 分（" + currency + "）："
                    + refund.status() + "；請以交易紀錄 pay-to:" + to + " 人工處理");
        }
        return new TxResult(in.status(), refund.ok() ? refund.balanceCents() : out.balanceCents());
    }

    /** 內部：套用變動（delta 不為零）。 */
    TxResult change(UUID player, String currency, long delta, String reason, String sourcePlugin) {
        if (!currencies.containsKey(currency)) {
            return new TxResult(TxResult.Status.UNKNOWN_CURRENCY, 0L);
        }
        Account account = accounts.get(player);
        if (account == null) {
            return new TxResult(TxResult.Status.ACCOUNT_NOT_LOADED, 0L);
        }
        synchronized (account) {
            if (!account.loaded) {
                return new TxResult(TxResult.Status.ACCOUNT_NOT_LOADED, 0L);
            }
            long current = account.balances.getOrDefault(currency, 0L);
            long next;
            try {
                next = Math.addExact(current, delta);
            } catch (ArithmeticException ex) {
                return new TxResult(TxResult.Status.OVERFLOW, current);
            }
            if (next < 0) {
                return new TxResult(TxResult.Status.INSUFFICIENT_FUNDS, current);
            }
            account.balances.put(currency, next);
            appendLocked(account, currency, delta, reason, sourcePlugin);
            return new TxResult(TxResult.Status.OK, next);
        }
    }

    // ---- 以下方法皆需持有 account 的鎖 ----

    private void onLoaded(Account account, Map<String, Long> stored, Throwable ex) {
        synchronized (account) {
            if (ex != null) {
                accounts.remove(account.uuid, account);
                log.log(Level.SEVERE, "載入玩家 " + account.uuid + " 的經濟資料失敗", ex);
                account.loadFuture.completeExceptionally(ex);
                return;
            }
            if (account.evicted) {
                // 載入途中玩家已離線，帳戶已被移出快取，不需要再做任何事
                account.loadFuture.complete(null);
                return;
            }
            for (CurrencyDef c : currencies.values()) {
                Long b = stored.get(c.id());
                if (b != null) {
                    account.balances.put(c.id(), b);
                } else {
                    account.balances.put(c.id(), c.startingBalanceCents());
                    if (c.startingBalanceCents() > 0) {
                        appendLocked(account, c.id(), c.startingBalanceCents(), "starting-balance", "foila-economy");
                    }
                }
            }
            account.loaded = true;
            account.loadFuture.complete(null);
            kickLocked(account);
        }
    }

    private void appendLocked(Account account, String currency, long delta, String reason, String sourcePlugin) {
        account.pending.add(new LedgerEntry(UUID.randomUUID(), account.uuid, currency, delta,
                account.balances.get(currency), clip(reason), clip(sourcePlugin), Instant.now()));
        unflushed.add(account);
        kickLocked(account);
    }

    /**
     * 若沒有進行中的寫入、沒有等待中的重試，且佇列非空，就送出整批佇列。
     * 寫入失敗後由重試計時器負責再試，避免資料庫故障期間每筆交易都重新嘗試並洗版 log。
     */
    private void kickLocked(Account account) {
        if (account.flushing || account.retryPending || account.pending.isEmpty()) {
            return;
        }
        account.flushing = true;
        List<LedgerEntry> batch = List.copyOf(account.pending);
        account.pending.clear();
        store.persist(account.uuid, batch).whenComplete((v, ex) -> onFlushed(account, batch, ex));
    }

    private void onFlushed(Account account, List<LedgerEntry> batch, Throwable ex) {
        List<CompletableFuture<Void>> done = List.of();
        synchronized (account) {
            account.flushing = false;
            if (ex != null) {
                // 放回前端，保持發生順序；之後的交易已在 pending 後方
                account.pending.addAll(0, batch);
                log.severe("經濟交易寫入失敗（玩家 " + account.uuid + "，" + batch.size() + " 筆），"
                        + retryDelayMs + " 毫秒後重試：" + rootMessage(ex));
                scheduleRetry(account);
                return;
            }
            if (!account.pending.isEmpty()) {
                kickLocked(account);
                return;
            }
            unflushed.remove(account);
            done = List.copyOf(account.drainWaiters);
            account.drainWaiters.clear();
        }
        // 在鎖外完成，避免等待者的後續動作在持鎖時執行
        done.forEach(f -> f.complete(null));
    }

    private void scheduleRetry(Account account) {
        account.retryPending = true;
        try {
            retry.schedule(() -> {
                synchronized (account) {
                    account.retryPending = false;
                    kickLocked(account);
                }
            }, retryDelayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            account.retryPending = false;
            log.severe("經濟重試排程已關閉，" + account.pending.size() + " 筆交易仍在記憶體中未寫入（玩家 " + account.uuid + "）");
        }
    }

    /** 回傳一個在「佇列為空且沒有寫入中」時完成的 future。 */
    private CompletableFuture<Void> drainLocked(Account account) {
        if (account.pending.isEmpty() && !account.flushing) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> waiter = new CompletableFuture<>();
        account.drainWaiters.add(waiter);
        kickLocked(account);
        return waiter;
    }

    private static String clip(String text) {
        if (text == null || text.isBlank()) {
            return "unknown";
        }
        return text.length() > TEXT_MAX ? text.substring(0, TEXT_MAX) : text;
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    /** 單一玩家的帳戶狀態。所有欄位只在持有自身的鎖時讀寫。 */
    private static final class Account {
        final UUID uuid;
        final CompletableFuture<Void> loadFuture = new CompletableFuture<>();
        /** 貨幣代號 → 餘額（分）；載入完成後每種已設定的貨幣都有值。 */
        final Map<String, Long> balances = new HashMap<>();
        boolean loaded;
        boolean evicted;
        /** 玩家上線載入的帳戶（常駐到離線）；false = 為了離線交易暫時載入，閒置後自動移出。 */
        volatile boolean pinned;
        /** 暫時載入的帳戶最後一次被使用的時間。 */
        long lastUsed = System.currentTimeMillis();
        boolean flushing;
        boolean retryPending;
        final List<LedgerEntry> pending = new ArrayList<>();
        final List<CompletableFuture<Void>> drainWaiters = new ArrayList<>();

        Account(UUID uuid) {
            this.uuid = uuid;
        }
    }
}
