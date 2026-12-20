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
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + table + " WHERE uuid = ?")) {
                    ps.setObject(1, PLAYER);
                    ps.executeUpdate();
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
}
