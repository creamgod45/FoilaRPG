package dev.foila.rpg.economy;

import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** 依世界群組分開貨幣：rpg（冷兵器世界）與 city（末日城市）各自一份餘額，不能互換。 */
class EconomyMultiCurrencyTest {

    private static final long WAIT = 5;

    private ExecutorService pool;
    private ScheduledExecutorService retry;
    /** 玩家 → 目前所在世界（模擬線上玩家）。 */
    private final Map<UUID, String> worlds = new ConcurrentHashMap<>();
    private WorldGroupCurrencyResolver resolver;

    @BeforeEach
    void setUp() {
        pool = Executors.newFixedThreadPool(2, r -> daemon(r, "test-db"));
        retry = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "test-retry"));
        Map<String, String> groups = Map.of("city", "city", "city_nether", "city");
        resolver = new WorldGroupCurrencyResolver(w -> groups.getOrDefault(w.toLowerCase(), "rpg"),
                Set.of("rpg", "city"), "rpg", id -> Optional.ofNullable(worlds.get(id)));
    }

    @AfterEach
    void tearDown() {
        retry.shutdownNow();
        pool.shutdownNow();
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private EconomyService service(FakeEconomyStore store, long cityStart) {
        return new EconomyService(store, retry, 5, List.of(
                new CurrencyDef("rpg", "金幣", "金幣", 0),
                new CurrencyDef("city", "城市幣", "城市幣", cityStart)), resolver, Logger.getLogger("test"));
    }

    @Test
    void resolverUsesWorldGroupThenLastWorldThenDefault() {
        UUID p = UUID.randomUUID();
        Assertions.assertEquals("rpg", resolver.currencyOf(p), "沒有任何紀錄：預設貨幣");
        worlds.put(p, "city");
        Assertions.assertEquals("city", resolver.currencyOf(p));
        worlds.put(p, "world_nether");
        Assertions.assertEquals("rpg", resolver.currencyOf(p), "沒有同名貨幣的群組用預設貨幣");
        worlds.remove(p);
        resolver.remember(p, "city_nether");
        Assertions.assertEquals("city", resolver.currencyOf(p), "離線：最後所在的世界");
        Assertions.assertEquals("city", resolver.currencyOfWorld("CITY"));
        Assertions.assertEquals("rpg", resolver.currencyOfWorld(null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new WorldGroupCurrencyResolver(
                w -> "rpg", Set.of("rpg"), "city", id -> Optional.empty()));
    }

    @Test
    void balancesAreSeparatePerCurrencyAndFollowCurrentWorld() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(pool);
        UUID p = UUID.randomUUID();
        store.balances.put(p, 1000L);                       // 分貨幣前的舊餘額 = rpg
        EconomyService s = service(store, 250);
        s.load(p).get(WAIT, TimeUnit.SECONDS);

        Assertions.assertEquals(1000L, s.balance(p, "rpg").getAsLong());
        Assertions.assertEquals(250L, s.balance(p, "city").getAsLong(), "city 第一次載入：初始餘額");
        Assertions.assertTrue(s.balance(p, "nope").isEmpty());

        worlds.put(p, "world");
        Assertions.assertEquals(1000L, s.balance(p).getAsLong());
        Assertions.assertTrue(s.withdraw(p, 300, "buy", "shop").ok());
        worlds.put(p, "city");
        Assertions.assertEquals(250L, s.balance(p).getAsLong(), "換到 city 世界：看到的是 city 的錢");
        Assertions.assertEquals(TxResult.Status.INSUFFICIENT_FUNDS, s.withdraw(p, 300, "buy", "shop").status(),
                "rpg 的錢不能在 city 用");
        Assertions.assertTrue(s.deposit(p, 50, "loot", "CityGen").ok());
        Assertions.assertEquals(TxResult.Status.UNKNOWN_CURRENCY, s.deposit(p, "nope", 5, "x", "y").status());

        s.flushAll().get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(700L, store.of("rpg").get(p));
        Assertions.assertEquals(300L, store.of("city").get(p));
        List<LedgerEntry> rows = store.ledgerOf(p);
        Assertions.assertEquals(List.of("city", "rpg", "city"), rows.stream().map(LedgerEntry::currency).toList());
        Assertions.assertEquals("starting-balance", rows.get(0).reason());

        // 重新載入：兩種貨幣都從資料庫讀回，不再發初始餘額
        s.unload(p).get(WAIT, TimeUnit.SECONDS);
        s.load(p).get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(700L, s.balance(p, "rpg").getAsLong());
        Assertions.assertEquals(300L, s.balance(p, "city").getAsLong());
        s.flushAll().get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(3, store.ledgerOf(p).size());
    }

    @Test
    void transferOnlyWithinOneCurrencyAndRefundsWhenReceiverIsGone() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(pool);
        EconomyService s = service(store, 0);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        store.balances.put(a, 500L);
        s.load(a).get(WAIT, TimeUnit.SECONDS);
        s.load(b).get(WAIT, TimeUnit.SECONDS);

        TxResult ok = s.transfer(a, b, "rpg", 200, "test");
        Assertions.assertTrue(ok.ok());
        Assertions.assertEquals(300L, ok.balanceCents());
        Assertions.assertEquals(200L, s.balance(b, "rpg").getAsLong());
        Assertions.assertEquals(0L, s.balance(b, "city").getAsLong(), "另一種貨幣不受影響");

        Assertions.assertEquals(TxResult.Status.SAME_ACCOUNT, s.transfer(a, a, "rpg", 1, "test").status());
        Assertions.assertEquals(TxResult.Status.INSUFFICIENT_FUNDS, s.transfer(a, b, "city", 1, "test").status());
        Assertions.assertEquals(TxResult.Status.INVALID_AMOUNT, s.transfer(a, b, "rpg", 0, "test").status());

        s.unload(b).get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(TxResult.Status.ACCOUNT_NOT_LOADED, s.transfer(a, b, "rpg", 50, "test").status());
        Assertions.assertEquals(300L, s.balance(a, "rpg").getAsLong(), "收款人不在：不扣款");

        s.flushAll().get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(300L, store.of("rpg").get(a));
        Assertions.assertEquals(200L, store.of("rpg").get(b));
        Assertions.assertTrue(store.ledgerOf(a).stream().anyMatch(e -> e.reason().equals("pay-to:" + b)));
    }

    @Test
    void vaultUsesWorldParameterOrPlayersCurrentWorld() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(pool);
        EconomyService s = service(store, 0);
        UUID p = UUID.randomUUID();
        store.balances.put(p, 1000L);
        s.load(p).get(WAIT, TimeUnit.SECONDS);
        VaultEconomyProvider vault = new VaultEconomyProvider(s, new CurrencyDef("rpg", "金幣", "金幣", 0));
        OfflinePlayer op = offline(p);

        worlds.put(p, "city");
        Assertions.assertEquals(0.0, vault.getBalance(op), "沒帶世界：玩家目前在 city");
        Assertions.assertEquals(10.0, vault.getBalance(op, "world"), "帶世界參數：用那個世界的貨幣");
        EconomyResponse r = vault.withdrawPlayer(op, 1.0);
        Assertions.assertEquals(ResponseType.FAILURE, r.type, "city 沒有錢，不能扣 rpg 的");
        Assertions.assertEquals(ResponseType.SUCCESS, vault.depositPlayer(op, 2.5).type);
        Assertions.assertEquals(2.5, vault.getBalance(op, "city"));
        Assertions.assertEquals(ResponseType.SUCCESS, vault.withdrawPlayer(op, "world", 4).type);
        Assertions.assertEquals(6.0, vault.getBalance(op, "world"));
        Assertions.assertTrue(vault.has(op, "city", 2.5));
        Assertions.assertFalse(vault.has(op, "city", 2.51));
        Assertions.assertEquals("1.00 金幣", vault.format(1.0));

        s.flushAll().get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(600L, store.of("rpg").get(p));
        Assertions.assertEquals(250L, store.of("city").get(p));
    }

    @Test
    void offlinePlayersCanPayAndBePaidThroughVaultWithoutBreakingTheCache() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(pool);
        EconomyService s = service(store, 0);
        s.setOfflineAccess(2_000, 100);
        VaultEconomyProvider vault = new VaultEconomyProvider(s, new CurrencyDef("rpg", "金幣", "金幣", 0));
        UUID owner = UUID.randomUUID();
        UUID renter = UUID.randomUUID();
        store.balances.put(owner, 500L);
        store.balances.put(renter, 1000L);
        resolver.remember(owner, "city");        // 房東最後在 city 世界

        // 兩人都離線：租金從 rpg 扣、付給 rpg（帶世界參數，例如領地在冷兵器世界）
        Assertions.assertEquals(10.0, vault.getBalance(offline(renter)));
        Assertions.assertTrue(vault.has(offline(renter), 9.99));
        Assertions.assertEquals(ResponseType.SUCCESS, vault.withdrawPlayer(offline(renter), "world", 3).type);
        Assertions.assertEquals(ResponseType.SUCCESS, vault.depositPlayer(offline(owner), "world", 3).type);
        // 不帶世界：用房東最後所在的世界（city）
        Assertions.assertEquals(ResponseType.SUCCESS, vault.depositPlayer(offline(owner), 1).type);
        Assertions.assertTrue(vault.hasAccount(offline(owner)));

        s.flushAll().get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(700L, store.of("rpg").get(renter));
        Assertions.assertEquals(800L, store.of("rpg").get(owner));
        Assertions.assertEquals(100L, store.of("city").get(owner));
        Assertions.assertTrue(store.ledgerOf(owner).stream().allMatch(e -> e.reason().equals("vault-deposit")));

        // 房東在暫時載入期間上線：沿用同一份帳戶並改為常駐，不會再被移出
        s.load(owner).get(WAIT, TimeUnit.SECONDS);
        Thread.sleep(400);
        Assertions.assertTrue(s.cached(owner), "上線的玩家不會被當成閒置的離線帳戶移出");
        Assertions.assertFalse(s.cached(renter), "閒置的離線帳戶會被移出記憶體");
        Assertions.assertEquals(800L, s.balance(owner, "rpg").getAsLong());

        // 移出後再交易：重新從資料庫讀，帳本保持連續
        Assertions.assertEquals(ResponseType.SUCCESS, vault.depositPlayer(offline(renter), "world", 0.5).type);
        s.flushAll().get(WAIT, TimeUnit.SECONDS);
        Assertions.assertEquals(750L, store.of("rpg").get(renter));
        Assertions.assertEquals(0, store.conflicts.get(), "線上快取與離線交易不可產生不連續");
        Assertions.assertTrue(s.ensureLoaded(renter));

        // 資料庫讀不到：回報失敗，不改任何東西
        FakeEconomyStore broken = new FakeEconomyStore(pool) {
            @Override
            public java.util.concurrent.CompletableFuture<Map<String, Long>> loadBalances(UUID player) {
                return java.util.concurrent.CompletableFuture.failedFuture(new java.sql.SQLException("down"));
            }
        };
        EconomyService s2 = service(broken, 0);
        VaultEconomyProvider v2 = new VaultEconomyProvider(s2, "金幣", "金幣");
        EconomyResponse r = v2.depositPlayer(offline(owner), 1);
        Assertions.assertEquals(ResponseType.FAILURE, r.type);
        Assertions.assertEquals("帳戶尚未載入", r.errorMessage);
    }

    private static OfflinePlayer offline(UUID id) {
        return (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    case "toString" -> "FakeOfflinePlayer(" + id + ")";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
