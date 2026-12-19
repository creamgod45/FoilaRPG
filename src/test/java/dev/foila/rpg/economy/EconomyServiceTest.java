package dev.foila.rpg.economy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

class EconomyServiceTest {

    private static final long WAIT_SECONDS = 5;

    private ExecutorService dbPool;
    private ScheduledExecutorService retryTimer;

    @BeforeEach
    void setUp() {
        dbPool = Executors.newFixedThreadPool(3, r -> daemon(r, "test-db"));
        retryTimer = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "test-retry"));
    }

    @AfterEach
    void tearDown() {
        retryTimer.shutdownNow();
        dbPool.shutdownNow();
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private EconomyService service(EconomyStore store, long startingCents, long retryMs) {
        return new EconomyService(store, retryTimer, retryMs, startingCents, Logger.getLogger("test"));
    }

    private EconomyService service(EconomyStore store, long startingCents) {
        return service(store, startingCents, 5);
    }

    @Test
    void unloadedAccountRejectsTransactionsAndReportsNoBalance() {
        EconomyService s = service(new FakeEconomyStore(dbPool), 0);
        UUID p = UUID.randomUUID();
        Assertions.assertTrue(s.balance(p).isEmpty());
        Assertions.assertEquals(TxResult.Status.ACCOUNT_NOT_LOADED, s.deposit(p, 100, "drop", "EliteMobs").status());
        Assertions.assertEquals(TxResult.Status.ACCOUNT_NOT_LOADED, s.withdraw(p, 100, "buy", "shop").status());
    }

    @Test
    void newPlayerGetsStartingBalanceRecordedInLedger() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, 500);
        UUID p = UUID.randomUUID();

        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertEquals(500L, s.balance(p).getAsLong());

        s.flushAll().get(WAIT_SECONDS, TimeUnit.SECONDS);
        List<LedgerEntry> rows = store.ledgerOf(p);
        Assertions.assertEquals(1, rows.size());
        Assertions.assertEquals("starting-balance", rows.get(0).reason());
        Assertions.assertEquals(500L, store.balances.get(p));
    }

    @Test
    void existingPlayerKeepsStoredBalanceWithoutNewStartingEntry() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        UUID p = UUID.randomUUID();
        store.balances.put(p, 1234L);
        EconomyService s = service(store, 500);

        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertEquals(1234L, s.balance(p).getAsLong());
        s.flushAll().get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertTrue(store.ledgerOf(p).isEmpty());
    }

    @Test
    void insufficientFundsChangesNothingAndWritesNothing() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, 0);
        UUID p = UUID.randomUUID();
        store.balances.put(p, 100L);
        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);

        TxResult r = s.withdraw(p, 101, "buy", "shop");
        Assertions.assertEquals(TxResult.Status.INSUFFICIENT_FUNDS, r.status());
        Assertions.assertEquals(100L, r.balanceCents());
        Assertions.assertEquals(100L, s.balance(p).getAsLong());

        s.flushAll().get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertTrue(store.ledgerOf(p).isEmpty());
    }

    @Test
    void invalidAmountsAndOverflowAreRejected() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, Long.MAX_VALUE - 10);
        UUID p = UUID.randomUUID();
        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);

        Assertions.assertEquals(TxResult.Status.INVALID_AMOUNT, s.deposit(p, 0, "x", "x").status());
        Assertions.assertEquals(TxResult.Status.INVALID_AMOUNT, s.deposit(p, -5, "x", "x").status());
        Assertions.assertEquals(TxResult.Status.INVALID_AMOUNT, s.withdraw(p, 0, "x", "x").status());
        Assertions.assertEquals(TxResult.Status.INVALID_AMOUNT, s.withdraw(p, -5, "x", "x").status());
        Assertions.assertEquals(TxResult.Status.OVERFLOW, s.deposit(p, 11, "x", "x").status());
        Assertions.assertEquals(Long.MAX_VALUE - 10, s.balance(p).getAsLong());
    }

    @Test
    void reasonAndSourceAreClippedAndBlankIsReplaced() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, 0);
        UUID p = UUID.randomUUID();
        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);

        s.deposit(p, 10, "r".repeat(100), "s".repeat(100));
        s.deposit(p, 10, " ", null);
        s.flushAll().get(WAIT_SECONDS, TimeUnit.SECONDS);

        List<LedgerEntry> rows = store.ledgerOf(p);
        Assertions.assertEquals(64, rows.get(0).reason().length());
        Assertions.assertEquals(64, rows.get(0).sourcePlugin().length());
        Assertions.assertEquals("unknown", rows.get(1).reason());
        Assertions.assertEquals("unknown", rows.get(1).sourcePlugin());
    }

    @Test
    void concurrentTransactionsStayConsistentWithTheLedger() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, 0);
        UUID p = UUID.randomUUID();
        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);

        int threads = 8;
        int perThread = 500;
        ExecutorService workers = Executors.newFixedThreadPool(threads, r -> daemon(r, "test-worker"));
        try {
            List<CompletableFuture<Integer>> tasks = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                tasks.add(CompletableFuture.supplyAsync(() -> {
                    int okWithdrawals = 0;
                    for (int i = 0; i < perThread; i++) {
                        s.deposit(p, 10, "drop", "EliteMobs");
                        if (i % 3 == 0 && s.withdraw(p, 5, "buy", "shop").ok()) {
                            okWithdrawals++;
                        }
                    }
                    return okWithdrawals;
                }, workers));
            }
            long okTotal = 0;
            for (CompletableFuture<Integer> f : tasks) {
                okTotal += f.get(WAIT_SECONDS * 4, TimeUnit.SECONDS);
            }
            long expected = (long) threads * perThread * 10 - okTotal * 5;
            Assertions.assertEquals(expected, s.balance(p).getAsLong());

            s.flushAll().get(WAIT_SECONDS * 4, TimeUnit.SECONDS);
            Assertions.assertEquals(expected, store.balances.get(p));

            // 紀錄順序與餘額快照必須一致：每筆的 balanceAfter 等於前面所有變動的累計
            long running = 0;
            for (LedgerEntry e : store.ledgerOf(p)) {
                running += e.amountCents();
                Assertions.assertEquals(running, e.balanceAfterCents());
            }
            Assertions.assertEquals(expected, running);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void failedWritesAreRetriedInOrderWithoutLoss() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, 0, 5);
        UUID p = UUID.randomUUID();
        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);

        store.failNext.set(3);
        for (int i = 1; i <= 10; i++) {
            s.deposit(p, 100, "step-" + i, "test");
        }
        s.flushAll().get(WAIT_SECONDS, TimeUnit.SECONDS);

        List<LedgerEntry> rows = store.ledgerOf(p);
        Assertions.assertEquals(10, rows.size());
        for (int i = 0; i < 10; i++) {
            Assertions.assertEquals("step-" + (i + 1), rows.get(i).reason());
        }
        Assertions.assertEquals(1000L, store.balances.get(p));
    }

    @Test
    void unloadWaitsForPendingWritesThenRemovesAccount() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        EconomyService s = service(store, 0);
        UUID p = UUID.randomUUID();
        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);
        s.deposit(p, 1, "a", "t");
        s.deposit(p, 2, "b", "t");
        s.deposit(p, 3, "c", "t");

        s.unload(p).get(WAIT_SECONDS, TimeUnit.SECONDS);

        Assertions.assertTrue(s.balance(p).isEmpty());
        Assertions.assertEquals(3, store.ledgerOf(p).size());
        Assertions.assertEquals(6L, store.balances.get(p));
        Assertions.assertEquals(TxResult.Status.ACCOUNT_NOT_LOADED, s.deposit(p, 1, "late", "t").status());
    }

    @Test
    void unloadDuringLoadDoesNotResurrectTheAccount() throws Exception {
        CompletableFuture<OptionalLong> gate = new CompletableFuture<>();
        EconomyStore gated = new EconomyStore() {
            @Override
            public CompletableFuture<OptionalLong> loadBalance(UUID player) {
                return gate;
            }

            @Override
            public CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries) {
                return CompletableFuture.completedFuture(null);
            }
        };
        EconomyService s = service(gated, 0);
        UUID p = UUID.randomUUID();

        CompletableFuture<Void> loading = s.load(p);
        s.unload(p).get(WAIT_SECONDS, TimeUnit.SECONDS);
        gate.complete(OptionalLong.of(999));

        loading.get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertTrue(s.balance(p).isEmpty());
        Assertions.assertEquals(TxResult.Status.ACCOUNT_NOT_LOADED, s.deposit(p, 1, "x", "t").status());
    }

    @Test
    void failedLoadRemovesAccountSoAReconnectCanRetry() throws Exception {
        UUID p = UUID.randomUUID();
        AtomicLoads loads = new AtomicLoads(p, 700L);
        EconomyService s = service(loads, 0);

        ExecutionException first = Assertions.assertThrows(ExecutionException.class,
                () -> s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS));
        Assertions.assertInstanceOf(SQLException.class, first.getCause());
        Assertions.assertTrue(s.balance(p).isEmpty());

        s.load(p).get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertEquals(700L, s.balance(p).getAsLong());
    }

    @Test
    void loadIsIdempotentWhileLoadedOrLoading() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(dbPool);
        store.balances.put(UUID.fromString("00000000-0000-0000-0000-000000000001"), 5L);
        EconomyService s = service(store, 0);
        UUID p = UUID.fromString("00000000-0000-0000-0000-000000000001");

        CompletableFuture<Void> a = s.load(p);
        CompletableFuture<Void> b = s.load(p);
        a.get(WAIT_SECONDS, TimeUnit.SECONDS);
        b.get(WAIT_SECONDS, TimeUnit.SECONDS);
        Assertions.assertEquals(5L, s.balance(p).getAsLong());
    }

    /** 第一次載入失敗、之後成功的持久化層。 */
    private static final class AtomicLoads implements EconomyStore {
        private final UUID player;
        private final long balance;
        private final java.util.concurrent.atomic.AtomicBoolean failedOnce = new java.util.concurrent.atomic.AtomicBoolean();

        AtomicLoads(UUID player, long balance) {
            this.player = player;
            this.balance = balance;
        }

        @Override
        public CompletableFuture<OptionalLong> loadBalance(UUID p) {
            if (p.equals(player) && failedOnce.compareAndSet(false, true)) {
                return CompletableFuture.failedFuture(new SQLException("連線逾時"));
            }
            return CompletableFuture.completedFuture(OptionalLong.of(balance));
        }

        @Override
        public CompletableFuture<Void> persist(UUID p, List<LedgerEntry> entries) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
