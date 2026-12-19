package dev.foila.rpg.storage;

import dev.foila.rpg.config.Settings;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * PostgreSQL 存取層。
 *
 * <p>所有 SQL 都在同一條專用執行緒上執行，連線只由該執行緒持有：
 * JDBC 連線不是執行緒安全的，且 Folia 上事件會在多個區域執行緒觸發，
 * 直接共用連線會產生難以重現的錯誤。呼叫端只能透過 {@link #run} 投遞工作並取得 Future。
 */
public final class Database implements AutoCloseable {

    /** 目前的資料表版本。新增結構時遞增，並在 {@link #migrate} 加入對應步驟。 */
    public static final int SCHEMA_VERSION = 2;

    private final Settings.DbSettings settings;
    private final ExecutorService executor;
    private Connection connection;

    public Database(Settings.DbSettings settings) {
        this.settings = settings;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "FoilaRPG-DB");
            t.setDaemon(true);
            return t;
        });
    }

    /** 建立連線並執行遷移。啟動時同步等待，失敗則拋出例外。 */
    public void open() throws Exception {
        Class.forName("org.postgresql.Driver");
        executor.submit(() -> {
            connection = DriverManager.getConnection(settings.url(), settings.username(), settings.password());
            connection.setAutoCommit(true);
            migrate();
            return null;
        }).get(30, TimeUnit.SECONDS);
    }

    /** 在 DB 執行緒上執行工作。 */
    public <T> CompletableFuture<T> run(Function<Connection, T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(work.apply(connection));
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                }
            });
        } catch (RuntimeException rejected) {
            future.completeExceptionally(rejected);
        }
        return future;
    }

    private void migrate() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS foila_schema_version (version INT PRIMARY KEY)");
        }
        int current = 0;
        try (Statement st = connection.createStatement();
             var rs = st.executeQuery("SELECT COALESCE(MAX(version), 0) FROM foila_schema_version")) {
            if (rs.next()) {
                current = rs.getInt(1);
            }
        }
        if (current > SCHEMA_VERSION) {
            throw new SQLException("資料庫版本 " + current + " 高於插件支援的 " + SCHEMA_VERSION + "，請勿降版");
        }
        for (int target = current + 1; target <= SCHEMA_VERSION; target++) {
            applyStep(target);
        }
    }

    private void applyStep(int version) throws SQLException {
        boolean oldAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (Statement st = connection.createStatement()) {
            if (version == 1) {
                st.execute("""
                        CREATE TABLE IF NOT EXISTS foila_player (
                            uuid UUID PRIMARY KEY,
                            name VARCHAR(32) NOT NULL,
                            class_id VARCHAR(32),
                            level INT NOT NULL,
                            xp BIGINT NOT NULL,
                            skill_points INT NOT NULL,
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                        )""");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS foila_player_skill (
                            uuid UUID NOT NULL REFERENCES foila_player(uuid) ON DELETE CASCADE,
                            skill_id VARCHAR(64) NOT NULL,
                            PRIMARY KEY (uuid, skill_id)
                        )""");
            }
            if (version == 2) {
                // 六大基礎屬性與未分配屬性點（欄位以 attr_ 前綴，避開 PostgreSQL 保留字）
                st.execute("ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attribute_points INT NOT NULL DEFAULT 0");
                for (String col : new String[]{"attr_str", "attr_vit", "attr_agi", "attr_dex", "attr_int", "attr_luk"}) {
                    st.execute("ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS " + col + " INT NOT NULL DEFAULT 0");
                }
            }
            try (var ps = connection.prepareStatement(
                    "INSERT INTO foila_schema_version (version) VALUES (?)")) {
                ps.setInt(1, version);
                ps.executeUpdate();
            }
            connection.commit();
        } catch (SQLException ex) {
            connection.rollback();
            throw ex;
        } finally {
            connection.setAutoCommit(oldAutoCommit);
        }
    }

    @Override
    public void close() {
        try {
            executor.submit(() -> {
                if (connection != null) {
                    connection.close();
                }
                return null;
            }).get(10, TimeUnit.SECONDS);
        } catch (Exception ignored) {
            // 關閉時盡力而為，錯誤已由呼叫端的 flush 報告
        } finally {
            executor.shutdown();
        }
    }
}
