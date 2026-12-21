package dev.foila.rpg.storage;

import dev.foila.rpg.config.Settings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 單一 SQL 逾時：一般工作超時會被取消；維護工作（遷移、回退、備份）不受限制，結束後連線恢復預設。
 *
 * <p>只在設定 {@code FOILA_TEST_DB_URL} 時執行。連線池只有一條連線，確保維護後歸還的就是同一條。
 */
class DatabaseTimeoutPostgresTest {

    private static Database db;

    @BeforeAll
    static void open() {
        String url = System.getenv("FOILA_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未設定 FOILA_TEST_DB_URL，略過 PostgreSQL 測試");
        db = new Database(new Settings.DbSettings(url,
                System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres"),
                System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", ""),
                1, 0, 5000, 10000, 30000, 1, 1000));
    }

    @AfterAll
    static void close() {
        if (db != null) {
            db.close();
        }
    }

    private static String currentTimeout() throws Exception {
        return db.run(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW statement_timeout")) {
                rs.next();
                return rs.getString(1);
            }
        }).get(10, TimeUnit.SECONDS);
    }

    @Test
    void slowStatementIsCancelled() {
        long start = System.nanoTime();
        ExecutionException ex = Assertions.assertThrows(ExecutionException.class, () -> db.run(conn -> {
            try (Statement st = conn.createStatement()) {
                st.execute("SELECT pg_sleep(5)");
            }
            return null;
        }).get(20, TimeUnit.SECONDS));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        Throwable cause = ex.getCause();
        while (cause != null && !(cause instanceof SQLException)) {
            cause = cause.getCause();
        }
        Assertions.assertNotNull(cause, "應該是 SQLException：" + ex);
        Assertions.assertEquals("57014", ((SQLException) cause).getSQLState(), "應該是 query_canceled");
        Assertions.assertTrue(elapsedMs < 4000, "1 秒逾時應遠早於 5 秒的 SQL 結束，實際 " + elapsedMs + " ms");
    }

    @Test
    void maintenanceWorkIsNotLimitedAndConnectionIsRestoredAfterwards() throws Exception {
        Assertions.assertEquals("1s", currentTimeout());
        String inside = db.runMaintenance(conn -> {
            try (Statement st = conn.createStatement()) {
                st.execute("SELECT pg_sleep(1.5)");
            }
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SHOW statement_timeout")) {
                rs.next();
                return rs.getString(1);
            }
        }).get(20, TimeUnit.SECONDS);
        Assertions.assertEquals("0", inside);
        // 同一條連線歸還後，又回到 1 秒的預設逾時
        Assertions.assertEquals("1s", currentTimeout());
    }

    @Test
    void socketTimeoutLeavesRoomForTheServerToCancelFirst() {
        Assertions.assertEquals(31, Database.socketTimeoutSeconds(1000));
        Assertions.assertEquals(41, Database.socketTimeoutSeconds(10_000));
        Assertions.assertEquals(32, Database.socketTimeoutSeconds(1001));
    }
}
