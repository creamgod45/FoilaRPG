package dev.foila.rpg.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.foila.rpg.config.Settings;
import dev.foila.rpg.storage.migration.Migration;
import dev.foila.rpg.storage.migration.Migrations;
import dev.foila.rpg.storage.migration.SchemaMigrator;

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
 *   <li>每條 SQL 有逾時（{@code database.pool.statement-timeout-ms}），結構遷移等維護工作改用 {@link #runMaintenance}。</li>
 * </ul>
 */
public final class Database implements AutoCloseable {

    /**
     * 目前的資料表版本（= 最新步驟的版本號）。版本步驟在 {@code dev.foila.rpg.storage.migration}，每版一個類別。
     * 已發布的步驟不可再修改，要改結構一律新增步驟（規則見 {@link Migration}）。
     */
    public static final int SCHEMA_VERSION = Migrations.latest();

    /** 工作（使用連線）的函式介面，允許拋出 SQLException。 */
    @FunctionalInterface
    public interface Work<T> {
        T apply(Connection connection) throws SQLException;
    }

    private final HikariDataSource dataSource;
    private final ExecutorService workers;
    private final SchemaMigrator migrator = new SchemaMigrator();
    private final long statementTimeoutMs;

    public Database(Settings.DbSettings s) {
        try {
            Class.forName("org.postgresql.Driver");
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException("找不到 PostgreSQL JDBC 驅動程式", ex);
        }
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
        this.statementTimeoutMs = s.statementTimeoutMs();
        if (statementTimeoutMs > 0) {
            // 每條連線的預設 SQL 逾時：伺服器端取消超時的 SQL（SQLState 57014）
            cfg.addDataSourceProperty("options", "-c statement_timeout=" + statementTimeoutMs);
            // 網路層逾時：資料庫完全沒有回應（斷線、卡死）時，工作執行緒也不會永遠等下去
            cfg.addDataSourceProperty("socketTimeout", String.valueOf(socketTimeoutSeconds(statementTimeoutMs)));
        }
        this.dataSource = new HikariDataSource(cfg);

        AtomicInteger n = new AtomicInteger();
        this.workers = Executors.newFixedThreadPool(s.workerThreads(), r -> {
            Thread t = new Thread(r, "FoilaRPG-DB-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * 自動模式：升級到最新版本並驗證結構，啟動時同步等待，失敗則拋出例外（插件因此停用）。
     * 結構與最新版本不符時拋出 {@link dev.foila.rpg.storage.migration.SchemaMismatchException}。
     * 手動模式不呼叫這個方法，改由 {@code /foiladb} 指令透過 {@link #migrator()} 執行。
     */
    public void open() throws Exception {
        runMaintenance(conn -> migrator.migrateToLatestAndVerify(conn, "自動（啟動）")).get(120, TimeUnit.SECONDS);
    }

    /** 版本步驟執行器。它的方法都會阻塞，必須透過 {@link #run} 在工作執行緒上呼叫。 */
    public SchemaMigrator migrator() {
        return migrator;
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

    /**
     * 維護工作（結構遷移、回退、備份）：與 {@link #run} 相同，但這條連線暫時不受 SQL 逾時與網路逾時限制，
     * 因為大型資料表的備份與 ALTER 可能合理地超過一般查詢的逾時。結束後恢復預設再歸還連線池。
     */
    public <T> CompletableFuture<T> runMaintenance(Work<T> work) {
        if (statementTimeoutMs <= 0) {
            return run(work);
        }
        return run(conn -> {
            int previousNetworkTimeout = conn.getNetworkTimeout();
            try (Statement st = conn.createStatement()) {
                st.execute("SET statement_timeout = 0");
            }
            conn.setNetworkTimeout(workers, 0);
            try {
                return work.apply(conn);
            } finally {
                try {
                    if (!conn.getAutoCommit()) {
                        conn.rollback();
                        conn.setAutoCommit(true);
                    }
                    try (Statement st = conn.createStatement()) {
                        // 回到連線建立時的預設值（即 options 設定的 statement_timeout）
                        st.execute("RESET statement_timeout");
                    }
                    conn.setNetworkTimeout(workers, previousNetworkTimeout);
                } catch (SQLException ex) {
                    // 無法恢復就讓這條連線作廢，不把不受限制的連線還回池裡
                    conn.abort(workers);
                }
            }
        });
    }

    /** 這個連線池的單一 SQL 逾時（毫秒），0 表示不限制。 */
    public long statementTimeoutMs() {
        return statementTimeoutMs;
    }

    /** 網路逾時 = SQL 逾時 + 30 秒（無條件進位到秒），讓伺服器端先取消 SQL，網路逾時只處理完全沒有回應的情況。 */
    static int socketTimeoutSeconds(long statementTimeoutMs) {
        return (int) Math.min(Integer.MAX_VALUE, (statementTimeoutMs + 999) / 1000 + 30);
    }

    /** 連線池目前的狀態摘要（供除錯指令或 log 使用）。 */
    public String poolStats() {
        return "active=" + dataSource.getHikariPoolMXBean().getActiveConnections()
                + " idle=" + dataSource.getHikariPoolMXBean().getIdleConnections()
                + " waiting=" + dataSource.getHikariPoolMXBean().getThreadsAwaitingConnection();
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
