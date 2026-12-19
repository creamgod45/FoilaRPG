package dev.foila.rpg.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.foila.rpg.config.Settings;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * PostgreSQL 存取層：HikariCP 連線池 + 獨立的工作執行緒池。
 *
 * <p>規則：
 * <ul>
 *   <li>所有 JDBC 操作都在 {@link #run} 投遞的工作執行緒上執行，絕不在區域 tick 執行緒上。</li>
 *   <li>每個工作借用一條連線，用完歸還連線池；交易由工作本身控制。</li>
 *   <li>SQL 以 PreparedStatement 手寫，不使用 ORM。</li>
 * </ul>
 */
public final class Database implements AutoCloseable {

    /** 目前的資料表版本。新增結構時遞增，並在 {@link #migrate} 加入對應步驟。 */
    public static final int SCHEMA_VERSION = 4;

    /** 工作（使用連線）的函式介面，允許拋出 SQLException。 */
    @FunctionalInterface
    public interface Work<T> {
        T apply(Connection connection) throws SQLException;
    }

    private final HikariDataSource dataSource;
    private final ExecutorService workers;

    public Database(Settings.DbSettings s) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(s.url());
        cfg.setUsername(s.username());
        cfg.setPassword(s.password());
        cfg.setPoolName("FoilaRPG-Pool");
        cfg.setMaximumPoolSize(s.maxPoolSize());
        cfg.setMinimumIdle(s.minIdle());
        cfg.setConnectionTimeout(s.connectionTimeoutMs());
        cfg.setIdleTimeout(s.idleTimeoutMs());
        cfg.setMaxLifetime(s.maxLifetimeMs());
        this.dataSource = new HikariDataSource(cfg);

        AtomicInteger n = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(s.workerThreads(), r -> {
            Thread t = new Thread(r, "FoilaRPG-DB-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /** 建立連線、執行遷移。啟動時同步等待，失敗則拋出例外。 */
    public void open() throws Exception {
        Class.forName("org.postgresql.Driver");
        run(conn -> {
            migrate(conn);
            return null;
        }).get(30, TimeUnit.SECONDS);
    }

    /**
     * 在工作執行緒上借用一條連線執行 {@code work}，結束後歸還連線池。
     * 例外會包成 {@link CompletionException} 傳給 Future。
     */
    public <T> CompletableFuture<T> run(Work<T> work) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try (Connection c = dataSource.getConnection()) {
                    return work.apply(c);
                } catch (SQLException ex) {
                    throw new CompletionException(ex);
                }
            }, workers);
        } catch (RejectedExecutionException ex) {
            // 插件關閉後才送出的工作：以失敗的 future 回報，不讓例外直接傳到呼叫端
            return CompletableFuture.failedFuture(ex);
        }
    }

    /** 連線池目前的狀態摘要（供除錯指令或 log 使用）。 */
    public String poolStats() {
        return "active=" + dataSource.getHikariPoolMXBean().getActiveConnections()
                + " idle=" + dataSource.getHikariPoolMXBean().getIdleConnections()
                + " waiting=" + dataSource.getHikariPoolMXBean().getThreadsAwaitingConnection();
    }

    private void migrate(Connection connection) throws SQLException {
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
            applyStep(connection, target);
        }
    }

    private void applyStep(Connection connection, int version) throws SQLException {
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
            if (version == 3) {
                // 資料版本：upsert 只套用比資料庫中更新的快照，防止舊快照晚到造成回檔
                st.execute("ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS revision BIGINT NOT NULL DEFAULT 0");
            }
            if (version == 4) {
                // 經濟：餘額快照 + 交易紀錄（每筆交易一列）。金額以「分」為單位的 BIGINT 儲存。
                // tx_id 唯一：重試寫入時用來辨識已寫入的紀錄，避免重複。
                st.execute("""
                        CREATE TABLE IF NOT EXISTS foila_economy_account (
                            uuid UUID PRIMARY KEY,
                            balance_cents BIGINT NOT NULL CHECK (balance_cents >= 0),
                            updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                        )""");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS foila_economy_ledger (
                            id BIGSERIAL PRIMARY KEY,
                            tx_id UUID NOT NULL UNIQUE,
                            uuid UUID NOT NULL,
                            amount_cents BIGINT NOT NULL,
                            balance_after_cents BIGINT NOT NULL,
                            reason VARCHAR(64) NOT NULL,
                            source_plugin VARCHAR(64) NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL
                        )""");
                st.execute("CREATE INDEX IF NOT EXISTS foila_economy_ledger_uuid_time ON foila_economy_ledger (uuid, created_at)");
            }
            try (var ps = connection.prepareStatement("INSERT INTO foila_schema_version (version) VALUES (?)")) {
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
        workers.shutdown();
        try {
            if (!workers.awaitTermination(10, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException ex) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }
}
