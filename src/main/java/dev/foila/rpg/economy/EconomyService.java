package dev.foila.rpg.economy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Map;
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
    private final long startingBalanceCents;
    private final Logger log;

    private final ConcurrentHashMap<UUID, Account> accounts = new ConcurrentHashMap<>();
    /** 仍有未寫入交易（或寫入中）的帳戶，包含已卸載但尚未寫完的帳戶。 */
    private final Set<Account> unflushed = ConcurrentHashMap.newKeySet();
    /** 已離線但仍有交易未寫完的玩家：值在全部寫完時完成。重新載入要等它。 */
    private final Map<UUID, CompletableFuture<Void>> draining = new ConcurrentHashMap<>();

    /**
     * @param store               持久化層
     * @param retry               重試排程器（由插件擁有並在關閉時停止）
     * @param retryDelayMs        寫入失敗後的重試間隔
     * @param startingBalanceCents 玩家首次載入（無資料列）時的初始餘額，會記入交易紀錄
     * @param log                 錯誤記錄
     */
    public EconomyService(EconomyStore store, ScheduledExecutorService retry, long retryDelayMs,
                          long startingBalanceCents, Logger log) {
        if (startingBalanceCents < 0) {
            throw new IllegalArgumentException("初始餘額不可為負數");
        }
        if (retryDelayMs < 1) {
            throw new IllegalArgumentException("重試間隔必須 >= 1 毫秒");
        }
        this.store = store;
        this.retry = retry;
        this.retryDelayMs = retryDelayMs;
        this.startingBalanceCents = startingBalanceCents;
        this.log = log;
    }

    /**
     * 載入玩家的餘額。已載入或載入中時回傳同一個 future，不會重複讀取。
     * 若上一次登入還有交易未寫完，會等它們寫完才讀取餘額。
     * 失敗時會移除該帳戶，下次上線再試。
     */
    public CompletableFuture<Void> load(UUID player) {
        boolean[] created = {false};
        @SuppressWarnings("unchecked")
        CompletableFuture<Void>[] previous = new CompletableFuture[1];
        Account account = accounts.computeIfAbsent(player, id -> {
            created[0] = true;
            // 與 unload 的 compute 在同一個鍵上互斥，因此看得到最新的未寫完狀態
            previous[0] = draining.get(id);
            return new Account(id);
        });
        if (created[0]) {
            CompletableFuture<Void> before = previous[0] == null
                    ? CompletableFuture.completedFuture(null) : previous[0];
            before.thenCompose(ignored -> store.loadBalance(player))
                    .whenComplete((balance, ex) -> onLoaded(account, balance, ex));
        }
        return account.loadFuture;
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
    public OptionalLong balance(UUID player) {
        Account account = accounts.get(player);
        if (account == null) {
            return OptionalLong.empty();
        }
        synchronized (account) {
            return account.loaded ? OptionalLong.of(account.balance) : OptionalLong.empty();
        }
    }

    @Override
    public TxResult deposit(UUID player, long amountCents, String reason, String sourcePlugin) {
        if (amountCents <= 0) {
            return new TxResult(TxResult.Status.INVALID_AMOUNT, balance(player).orElse(0L));
        }
        return change(player, amountCents, reason, sourcePlugin);
    }

    @Override
    public TxResult withdraw(UUID player, long amountCents, String reason, String sourcePlugin) {
        if (amountCents <= 0) {
            return new TxResult(TxResult.Status.INVALID_AMOUNT, balance(player).orElse(0L));
        }
        return change(player, -amountCents, reason, sourcePlugin);
    }

    /** 內部：套用變動（delta 不為零）。 */
    TxResult change(UUID player, long delta, String reason, String sourcePlugin) {
        Account account = accounts.get(player);
        if (account == null) {
            return new TxResult(TxResult.Status.ACCOUNT_NOT_LOADED, 0L);
        }
        synchronized (account) {
            if (!account.loaded) {
                return new TxResult(TxResult.Status.ACCOUNT_NOT_LOADED, 0L);
            }
            long next;
            try {
                next = Math.addExact(account.balance, delta);
            } catch (ArithmeticException ex) {
                return new TxResult(TxResult.Status.OVERFLOW, account.balance);
            }
            if (next < 0) {
                return new TxResult(TxResult.Status.INSUFFICIENT_FUNDS, account.balance);
            }
            account.balance = next;
            appendLocked(account, delta, reason, sourcePlugin);
            return new TxResult(TxResult.Status.OK, next);
        }
    }

    // ---- 以下方法皆需持有 account 的鎖 ----

    private void onLoaded(Account account, OptionalLong balance, Throwable ex) {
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
            if (balance.isPresent()) {
                account.balance = balance.getAsLong();
            } else {
                account.balance = startingBalanceCents;
                if (startingBalanceCents > 0) {
                    appendLocked(account, startingBalanceCents, "starting-balance", "foila-economy");
                }
            }
            account.loaded = true;
            account.loadFuture.complete(null);
            kickLocked(account);
        }
    }

    private void appendLocked(Account account, long delta, String reason, String sourcePlugin) {
        account.pending.add(new LedgerEntry(UUID.randomUUID(), account.uuid, delta, account.balance,
                clip(reason), clip(sourcePlugin), Instant.now()));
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
        long balance;
        boolean loaded;
        boolean evicted;
        boolean flushing;
        boolean retryPending;
        final List<LedgerEntry> pending = new ArrayList<>();
        final List<CompletableFuture<Void>> drainWaiters = new ArrayList<>();

        Account(UUID uuid) {
            this.uuid = uuid;
        }
    }
}
