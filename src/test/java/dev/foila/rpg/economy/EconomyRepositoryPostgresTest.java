package dev.foila.rpg.economy;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.storage.Database;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 對真實 PostgreSQL 驗證經濟寫入的冪等與連續性檢查。
 * 只在設定 {@code FOILA_TEST_DB_URL} 時執行；請指向專用的測試資料庫。
 */
class EconomyRepositoryPostgresTest {

    private static Database db;
    private static EconomyRepository repo;
    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID MULTI = UUID.randomUUID();
    private static final UUID IMPORTED = UUID.randomUUID();

    @BeforeAll
    static void open() throws Exception {
        String url = System.getenv("FOILA_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未設定 FOILA_TEST_DB_URL，略過 PostgreSQL 測試");
        db = new Database(new Settings.DbSettings(url,
                System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres"),
                System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", ""),
                4, 1, 5000, 10000, 30000, 4));
        db.migrator().setBackupStore(new dev.foila.rpg.storage.migration.DbBackupStore(
                java.nio.file.Files.createTempDirectory("foila-db-backup")));
        db.open();
        repo = new EconomyRepository(db);
    }

    @AfterAll
    static void close() throws Exception {
        if (db == null) {
            return;
        }
        db.run(conn -> {
            for (String table : List.of("foila_economy_ledger", "foila_economy_account")) {
                for (UUID id : List.of(PLAYER, MULTI, IMPORTED)) {
                    try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table + " WHERE uuid = ?")) {
                        ps.setObject(1, id);
                        ps.executeUpdate();
                    }
                }
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
        db.close();
    }

    private static LedgerEntry entry(long amount, long after, String reason) {
        return new LedgerEntry(UUID.randomUUID(), PLAYER, amount, after, reason, "test", Instant.now());
    }

    private static long balance() throws Exception {
        return repo.loadBalance(PLAYER).get(10, TimeUnit.SECONDS).orElse(-1L);
    }

    private static int rows() throws Exception {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM foila_economy_ledger WHERE uuid = ?")) {
                ps.setObject(1, PLAYER);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        }).get(10, TimeUnit.SECONDS);
    }

    private static void assertConflict(List<LedgerEntry> batch) {
        ExecutionException ex = Assertions.assertThrows(ExecutionException.class,
                () -> repo.persist(PLAYER, batch).get(10, TimeUnit.SECONDS));
        Assertions.assertInstanceOf(LedgerConflictException.class, ex.getCause(), String.valueOf(ex.getCause()));
    }

    @Test
    void persistIsIdempotentAndRejectsDiscontinuousBalances() throws Exception {
        LedgerEntry a = entry(100, 100, "a");
        LedgerEntry b = entry(50, 150, "b");
        repo.persist(PLAYER, List.of(a, b)).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(150L, balance());
        Assertions.assertEquals(2, rows());

        // 「已提交但回應遺失」後重送同一批：不重複寫入
        repo.persist(PLAYER, List.of(a, b)).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(2, rows());
        Assertions.assertEquals(150L, balance());

        // 重試批次 = 已寫入的前綴 + 新紀錄
        LedgerEntry c = entry(25, 175, "c");
        repo.persist(PLAYER, List.of(b, c)).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(3, rows());
        Assertions.assertEquals(175L, balance());

        // 起始餘額與資料庫不連續：拒絕，且不改變任何資料
        assertConflict(List.of(entry(10, 1009, "stale")));
        Assertions.assertEquals(3, rows());
        Assertions.assertEquals(175L, balance());

        // 已寫入的紀錄不是前綴（新紀錄排在已寫入紀錄之前）：拒絕
        assertConflict(List.of(entry(5, 180, "x"), a));
        Assertions.assertEquals(3, rows());

        // 批次本身不連續：拒絕
        assertConflict(List.of(entry(5, 180, "y"), entry(5, 999, "z")));
        Assertions.assertEquals(175L, balance());

        // 餘額不可為負（資料表 CHECK）
        ExecutionException negative = Assertions.assertThrows(ExecutionException.class,
                () -> repo.persist(PLAYER, List.of(entry(-200, -25, "neg"))).get(10, TimeUnit.SECONDS));
        Assertions.assertNotNull(negative.getCause());
        Assertions.assertEquals(3, rows());
        Assertions.assertEquals(175L, balance());
    }

    private static LedgerEntry entry(UUID player, String currency, long amount, long after) {
        return new LedgerEntry(UUID.randomUUID(), player, currency, amount, after, "t", "test", Instant.now());
    }

    @Test
    void eachCurrencyHasItsOwnBalanceAndChain() throws Exception {
        LedgerEntry r1 = entry(MULTI, "rpg", 100, 100);
        LedgerEntry c1 = entry(MULTI, "city", 40, 40);
        LedgerEntry r2 = entry(MULTI, "rpg", -30, 70);
        repo.persist(MULTI, List.of(r1, c1, r2)).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(java.util.Map.of("rpg", 70L, "city", 40L), repo.loadBalances(MULTI).get(10, TimeUnit.SECONDS));
        Assertions.assertEquals(40L, repo.loadBalance(MULTI, "city").get(10, TimeUnit.SECONDS).orElseThrow());

        // 重送已寫入的前綴 + 新的 city 紀錄：city 的連續性以 city 自己的鏈檢查
        LedgerEntry c2 = entry(MULTI, "city", 10, 50);
        repo.persist(MULTI, List.of(c1, r2, c2)).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(50L, repo.loadBalance(MULTI, "city").get(10, TimeUnit.SECONDS).orElseThrow());
        Assertions.assertEquals(70L, repo.loadBalance(MULTI, "rpg").get(10, TimeUnit.SECONDS).orElseThrow());

        // 用 rpg 的餘額接 city 的鏈：拒絕
        ExecutionException ex = Assertions.assertThrows(ExecutionException.class,
                () -> repo.persist(MULTI, List.of(entry(MULTI, "city", 5, 75))).get(10, TimeUnit.SECONDS));
        Assertions.assertInstanceOf(LedgerConflictException.class, ex.getCause());
        Assertions.assertEquals(50L, repo.loadBalance(MULTI, "city").get(10, TimeUnit.SECONDS).orElseThrow());
    }

    @Test
    void importCreditIsIdempotentAndAddsToExistingBalance() throws Exception {
        repo.persist(IMPORTED, List.of(entry(IMPORTED, "rpg", 500, 500))).get(10, TimeUnit.SECONDS);
        dev.foila.rpg.economy.cmi.CmiImportPlan plan = dev.foila.rpg.economy.cmi.CmiImportPlan.of(List.of(
                new dev.foila.rpg.economy.cmi.CmiRow(IMPORTED.toString(), "Imp", 12.34)));

        dev.foila.rpg.economy.cmi.CmiImporter.Preview before = db.run(conn ->
                dev.foila.rpg.economy.cmi.CmiImporter.preview(conn, plan, "rpg")).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(1, before.toImport());
        Assertions.assertEquals(1, before.playersWithBalance());
        Assertions.assertEquals(500L, repo.loadBalance(IMPORTED, "rpg").get(10, TimeUnit.SECONDS).orElseThrow(), "預覽不寫入");

        java.nio.file.Path report = java.nio.file.Files.createTempDirectory("cmi").resolve("r/report.tsv");
        for (int i = 0; i < 2; i++) {
            int round = i;
            dev.foila.rpg.economy.cmi.CmiImporter.Result r = db.run(conn -> {
                try {
                    return dev.foila.rpg.economy.cmi.CmiImporter.apply(conn, plan, "rpg", report);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).get(10, TimeUnit.SECONDS);
            Assertions.assertEquals(round == 0 ? 1 : 0, r.imported(), "第二次執行不會重複加錢");
            Assertions.assertEquals(round == 0 ? 0 : 1, r.alreadyImported());
            Assertions.assertTrue(r.failures().isEmpty(), r.failures().toString());
        }
        Assertions.assertEquals(1734L, repo.loadBalance(IMPORTED, "rpg").get(10, TimeUnit.SECONDS).orElseThrow());
        Assertions.assertTrue(java.nio.file.Files.readString(report).contains("already"));
        int rows = db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM foila_economy_ledger WHERE uuid = ? AND reason = 'cmi_import' AND source_plugin = 'CMI'"
                            + " AND amount_cents = 1234 AND balance_after_cents = 1734")) {
                ps.setObject(1, IMPORTED);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            }
        }).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(1, rows);

        // 匯入後，經濟服務照常讀到並能繼續寫（帳本連續）
        EconomyService s = new EconomyService(repo, java.util.concurrent.Executors.newSingleThreadScheduledExecutor(),
                5, List.of(new CurrencyDef("rpg", "金幣", "金幣", 0), new CurrencyDef("city", "城市幣", "城市幣", 0)),
                CurrencyResolver.fixed("rpg"), java.util.logging.Logger.getLogger("test"));
        s.load(IMPORTED).get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(1734L, s.balance(IMPORTED, "rpg").getAsLong());
        Assertions.assertTrue(s.withdraw(IMPORTED, 34, "t", "t").ok());
        s.flushAll().get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(1700L, repo.loadBalance(IMPORTED, "rpg").get(10, TimeUnit.SECONDS).orElseThrow());
    }
}
