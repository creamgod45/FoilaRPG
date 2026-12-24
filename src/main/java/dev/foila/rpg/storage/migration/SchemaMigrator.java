package dev.foila.rpg.storage.migration;

import dev.foila.rpg.migration.MigrationLog;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 執行版本步驟：查狀態、規劃與執行升級（全部／到某版／單步／指定類別）、dry run、回退（含備份）。
 *
 * <h2>嚴格版本管控</h2>
 * {@code foila_schema_version} 每個已完成的版本一列：版本號（主鍵）、類別名稱、checksum
 * （{@link Migration#checksum()}）、執行時間 {@code applied_at}、單步耗時 {@code execution_ms}、
 * 執行順序 {@code installed_rank}、是否為補記的 {@code baseline}。每次啟動與每次手動操作前檢查：
 * <ul>
 *   <li>版本必須是 1..N 連續，不可缺號；不可高於程式支援的最新版本。</li>
 *   <li>執行順序（installed_rank）必須與版本順序一致：只能一版一版往上升。</li>
 *   <li>已記錄的 checksum 與類別名稱必須與程式相同。</li>
 * </ul>
 * 任何一項不符就拒絕升級與回退（狀態查詢與 dry run 仍可使用），並寫入遷移紀錄檔。
 *
 * <h2>baseline</h2>
 * 舊版插件只記錄版本號。這些列在第一次升級（或回退）時補記目前程式的類別名稱與 checksum，
 * 並標記 {@code baseline = true}；這只代表「從這時起開始比對」，無法證明舊版插件當時執行的內容
 * （例如 e47f63c 的 v3 其實是經濟資料表）。內容是否正確由 {@link SchemaVerifier} 的結構驗證負責。
 *
 * <h2>交易與鎖</h2>
 * 每一個升級步驟一個交易；整個回退（備份 + 所有 down + 刪除版本列）一個交易，任何失敗都會完整回滾。
 * 每個交易一開始取得 {@code pg_advisory_xact_lock}（避免兩個實例或兩個管理員同時操作），並設定
 * {@code lock_timeout}；取得鎖之後重新檢查版本狀態，與規劃時不同就中止。
 *
 * <h2>備份</h2>
 * 每次升級（自動或手動）與回退真正寫入前，先用 {@link DbBackupStore} 把所有 foila_ 資料表匯出成檔案，
 * 並把備份時間、位置、版本與 schema checksum 寫入遷移紀錄與備份清單（backup-index.tsv）。
 * 備份失敗就不執行。回退時可以用 {@code --restore <備份 id>} 指定用哪份備份還原資料。
 *
 * <h2>紀錄</h2>
 * 每次操作寫入 {@link MigrationLog}（插件資料夾下的 logs/migration.log）：觸發者、起訖版本、
 * 每一步的類別名稱、結果與耗時、錯誤訊息。
 *
 * <p>所有方法都會阻塞，必須在 {@code Database} 的工作執行緒上呼叫，不可在 tick 執行緒上呼叫。
 */
public final class SchemaMigrator {

    /** advisory lock 的鍵（"Foila" 的 ASCII）。 */
    static final long LOCK_KEY = 0x466F696C61L;

    /** 等待資料表鎖的上限。 */
    static final String LOCK_TIMEOUT = "10s";

    static final String BACKUP_PREFIX = "foila_bak_";

    /** 版本表與備份紀錄表。不屬於任何版本步驟，每次升級或回退前冪等地確保存在。 */
    static final List<String> BOOTSTRAP = List.of(
            "CREATE TABLE IF NOT EXISTS foila_schema_version (version INT PRIMARY KEY)",
            "ALTER TABLE foila_schema_version ADD COLUMN IF NOT EXISTS name VARCHAR(128)",
            "ALTER TABLE foila_schema_version ADD COLUMN IF NOT EXISTS checksum CHAR(64)",
            "ALTER TABLE foila_schema_version ADD COLUMN IF NOT EXISTS applied_at TIMESTAMPTZ",
            "ALTER TABLE foila_schema_version ADD COLUMN IF NOT EXISTS execution_ms BIGINT",
            "ALTER TABLE foila_schema_version ADD COLUMN IF NOT EXISTS installed_rank INT",
            "ALTER TABLE foila_schema_version ADD COLUMN IF NOT EXISTS baseline BOOLEAN NOT NULL DEFAULT false");

    private static final String INSERT_VERSION = """
            INSERT INTO foila_schema_version (version, name, checksum, applied_at, execution_ms, installed_rank, baseline)
            VALUES (?, ?, ?, now(), ?, (SELECT COALESCE(MAX(installed_rank), 0) + 1 FROM foila_schema_version), false)""";

    private static final String BASELINE_VERSION = """
            UPDATE foila_schema_version
            SET name = ?, checksum = ?, baseline = true,
                installed_rank = COALESCE(installed_rank,
                    (SELECT COALESCE(MAX(installed_rank), 0) + 1 FROM foila_schema_version))
            WHERE version = ? AND checksum IS NULL""";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT);

    /** 已記錄的版本。舊版插件寫入的列，除了 version 以外都可能是 null。 */
    public record Applied(int version, String name, String checksum, Instant appliedAt,
                          Long executionMs, Integer installedRank, boolean baseline) {
    }

    /**
     * 資料庫目前的版本狀態。
     *
     * @param needsBaseline 舊版插件執行過、沒有 checksum 的版本，下次升級或回退時補記
     * @param problems      版本表異常（缺號、順序不對、checksum 或名稱不符、高於程式支援的版本）；
     *                      非空時拒絕升級與回退
     */
    public record Status(boolean versionTableExists, int current, List<Applied> applied,
                         List<Migration> pending, List<Applied> needsBaseline, List<String> problems) {
        public boolean upToDate() {
            return problems.isEmpty() && pending.isEmpty();
        }
    }

    /** @param baseline 執行前要補記 baseline 的版本 */
    public record MigrationPlan(int from, List<Migration> steps, List<Applied> baseline) {
        public int to() {
            return steps.isEmpty() ? from : steps.get(steps.size() - 1).version();
        }
    }

    /** @param verifyProblems 升到最新版時的結構驗證結果；沒有驗證（dry run 或沒有升到最新）時為 null */
    public record MigrateOutcome(MigrationPlan plan, List<Migration> applied, List<String> dryRunLines,
                                 List<String> verifyProblems) {
    }

    /**
     * @param steps    要回退的步驟，版本由高到低
     * @param affected 會被改動或覆蓋的既有資料表與目前列數
     * @param warnings 會刪除或覆蓋資料的說明
     * @param restore  回退後要用來還原資料的備份；不還原時為 null
     */
    public record RollbackPlan(int from, int target, List<Migration> steps, Map<String, Long> affected,
                               boolean losesData, List<String> warnings, List<Applied> baseline,
                               DbBackupStore.BackupInfo restore) {
    }

    /** @param backup 執行前的備份；dry run 時為 null */
    public record RollbackOutcome(RollbackPlan plan, DbBackupStore.BackupInfo backup, List<String> dryRunLines) {
    }

    /** @param verifyProblems 已是最新版本時的結構驗證結果；有待執行步驟或版本表異常時為 null */
    public record StartupCheck(Status status, List<String> verifyProblems) {
        public boolean ready() {
            return status.upToDate() && verifyProblems != null && verifyProblems.isEmpty();
        }
    }

    @FunctionalInterface
    private interface TxWork<T> {
        T run() throws SQLException;
    }

    private final List<Migration> migrations;
    private final Clock clock;
    private volatile MigrationLog log = MigrationLog.NONE;
    private volatile DbBackupStore backupStore;

    public SchemaMigrator() {
        this(Migrations.all(), Clock.systemDefaultZone());
    }

    SchemaMigrator(List<Migration> migrations, Clock clock) {
        Migrations.validate(migrations);
        this.migrations = List.copyOf(migrations);
        this.clock = clock;
    }

    /** 設定檔案備份的位置。沒有設定時，升級與回退會拒絕執行（不會在沒有備份的情況下寫入）。 */
    public void setBackupStore(DbBackupStore store) {
        this.backupStore = store;
    }

    public DbBackupStore backupStore() {
        return backupStore;
    }

    /** 設定遷移紀錄的去處（預設不記錄）。 */
    public void setLog(MigrationLog log) {
        this.log = log == null ? MigrationLog.NONE : log;
    }

    public int latest() {
        return migrations.get(migrations.size() - 1).version();
    }

    public List<Migration> migrations() {
        return migrations;
    }

    // ---------------------------------------------------------------- 狀態

    /** 讀取版本狀態並做嚴格檢查。不會建立任何資料表（dry run 與狀態查詢不寫入）。 */
    public Status status(Connection conn) throws SQLException {
        if (!tableExists(conn, "foila_schema_version")) {
            return new Status(false, 0, List.of(), migrations, List.of(), List.of());
        }
        List<Applied> applied = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT * FROM foila_schema_version ORDER BY version")) {
            Set<String> cols = columnNames(rs.getMetaData());
            while (rs.next()) {
                Timestamp at = cols.contains("applied_at") ? rs.getTimestamp("applied_at") : null;
                applied.add(new Applied(
                        rs.getInt("version"),
                        cols.contains("name") ? rs.getString("name") : null,
                        cols.contains("checksum") ? trimOrNull(rs.getString("checksum")) : null,
                        at == null ? null : at.toInstant(),
                        cols.contains("execution_ms") ? (Long) rs.getObject("execution_ms") : null,
                        cols.contains("installed_rank") ? (Integer) rs.getObject("installed_rank") : null,
                        cols.contains("baseline") && rs.getBoolean("baseline")));
            }
        }
        int current = applied.isEmpty() ? 0 : applied.get(applied.size() - 1).version();
        List<String> problems = new ArrayList<>();

        // 連續：1..current 每一版都要有
        Set<Integer> present = applied.stream().map(Applied::version).collect(Collectors.toSet());
        List<String> missing = new ArrayList<>();
        for (int v = 1; v <= current; v++) {
            if (!present.contains(v)) {
                missing.add("v" + v);
            }
        }
        if (!missing.isEmpty() || applied.stream().anyMatch(a -> a.version() < 1)) {
            problems.add("版本表不連續（缺少 " + String.join("、", missing) + "），不可跳號，請人工檢查 foila_schema_version");
        }
        if (current > latest()) {
            problems.add("資料庫版本 v" + current + " 高於插件支援的 v" + latest() + "，請勿降版");
        }

        // 順序：installed_rank 必須隨版本遞增（只檢查有記錄的列）
        Applied prev = null;
        for (Applied a : applied) {
            if (a.installedRank() == null) {
                continue;
            }
            if (prev != null && a.installedRank() <= prev.installedRank()) {
                problems.add("執行順序不對：v" + a.version() + " 的執行順序 #" + a.installedRank()
                        + " 不在 v" + prev.version() + "（#" + prev.installedRank() + "）之後，版本必須一版一版往上升");
            }
            prev = a;
        }

        // checksum 與類別名稱
        for (Applied a : applied) {
            Optional<Migration> m = migrations.stream().filter(x -> x.version() == a.version()).findFirst();
            if (m.isEmpty()) {
                continue;
            }
            if (a.name() != null && !a.name().equals(m.get().name())) {
                problems.add("v" + a.version() + " 的類別名稱不符：資料庫記錄 " + a.name() + "，程式是 " + m.get().name());
            }
            if (a.checksum() != null && !a.checksum().equals(m.get().checksum())) {
                problems.add("v" + a.version() + " " + m.get().name() + " 的 checksum 不符：資料庫 "
                        + abbreviate(a.checksum()) + "，程式 " + abbreviate(m.get().checksum())
                        + "（已發布的步驟被修改過，或資料庫跑過不同內容的同版本步驟）");
            }
        }
        List<Applied> needsBaseline = applied.stream()
                .filter(a -> a.checksum() == null && a.version() >= 1 && a.version() <= latest())
                .toList();
        List<Migration> pending = migrations.stream().filter(m -> m.version() > current).toList();
        return new Status(true, current, applied, pending, needsBaseline, problems);
    }

    /** 結構驗證，見 {@link SchemaVerifier}。 */
    public List<String> verify(Connection conn) throws SQLException {
        return SchemaVerifier.verify(conn);
    }

    /** 啟動檢查（手動模式）：讀狀態，已是最新版本時驗證結構，並寫入遷移紀錄。不寫入資料庫。 */
    public StartupCheck startupCheck(Connection conn, String actor) throws SQLException {
        MigrationLog.Run run = log.begin("startup-check", actor, "");
        try {
            Status s = status(conn);
            logStatus(run, s);
            List<String> problems = null;
            if (s.upToDate()) {
                problems = verify(conn);
                logVerify(run, problems);
            }
            StartupCheck check = new StartupCheck(s, problems);
            String summary = !s.problems().isEmpty() ? "版本表檢查不通過，拒絕啟用"
                    : !s.pending().isEmpty() ? "v" + s.current() + "，有 " + s.pending().size() + " 個待執行步驟，進入維護模式"
                    : check.ready() ? "v" + s.current() + "，結構驗證通過"
                    : "v" + s.current() + "，結構驗證失敗";
            run.end(s.problems().isEmpty() && (s.pending().isEmpty() ? check.ready() : true), summary, null);
            return check;
        } catch (SQLException | RuntimeException ex) {
            run.end(false, "啟動檢查失敗", ex);
            throw ex;
        }
    }

    // ---------------------------------------------------------------- 升級

    /** 依請求規劃要執行的升級步驟（不寫入）。請求不合理或版本表檢查不通過時拋出 {@link MigrationException}。 */
    public MigrationPlan planMigrate(Connection conn, MigrateRequest req) throws SQLException {
        Status s = status(conn);
        requireHealthy(s);
        int current = s.current();
        List<Migration> pending = s.pending();
        List<Migration> steps = switch (req.kind()) {
            case LATEST -> pending;
            case NEXT -> pending.isEmpty() ? List.of() : List.of(pending.get(0));
            case TO -> {
                int v = req.version();
                if (v > latest()) {
                    throw new MigrationException("目標 v" + v + " 超過插件支援的最新版本 v" + latest());
                }
                if (v <= current) {
                    throw new MigrationException("資料庫已在 v" + current + "，--to 必須大於目前版本（要往回請用 rollback）");
                }
                yield pending.stream().filter(m -> m.version() <= v).toList();
            }
            case STEP -> {
                int v = req.version();
                if (v > latest() || v < 1) {
                    throw new MigrationException("沒有 v" + v + " 這個步驟（最新是 v" + latest() + "）");
                }
                if (v <= current) {
                    throw new MigrationException("v" + v + " 已經執行過（資料庫目前在 v" + current + "）");
                }
                if (v != current + 1) {
                    Migration next = pending.get(0);
                    throw new MigrationException("--step 只能執行下一個待執行的步驟 v" + next.version() + " "
                            + next.name() + "，不可跳號；要連續執行到 v" + v + " 請用 --to " + v);
                }
                yield List.of(pending.get(0));
            }
            case ONLY -> planOnly(req.names(), current);
        };
        return new MigrationPlan(current, steps, s.needsBaseline());
    }

    private List<Migration> planOnly(List<String> names, int current) throws MigrationException {
        Set<Migration> chosen = new LinkedHashSet<>();
        List<String> unknown = new ArrayList<>();
        for (String n : names) {
            Optional<Migration> m = migrations.stream()
                    .filter(x -> x.name().equalsIgnoreCase(n.trim()) || x.getClass().getName().equalsIgnoreCase(n.trim()))
                    .findFirst();
            if (m.isPresent()) {
                chosen.add(m.get());
            } else {
                unknown.add(n);
            }
        }
        if (!unknown.isEmpty()) {
            throw new MigrationException("找不到 migration 類別：" + String.join("、", unknown) + "（可用："
                    + migrations.stream().map(Migration::name).collect(Collectors.joining("、")) + "）");
        }
        List<Migration> done = chosen.stream().filter(m -> m.version() <= current).toList();
        if (!done.isEmpty()) {
            throw new MigrationException("已經執行過：" + done.stream().map(Migration::toString).collect(Collectors.joining("、"))
                    + "（資料庫目前在 v" + current + "）");
        }
        List<Migration> sorted = chosen.stream().sorted(Comparator.comparingInt(Migration::version)).toList();
        int expected = current + 1;
        for (Migration m : sorted) {
            if (m.version() != expected) {
                Migration missing = migrations.get(expected - 1);
                throw new MigrationException(m + " 需要先執行 " + missing
                        + "；--only 不可跳過前面尚未執行的步驟（版本必須一版一版往上升）");
            }
            expected++;
        }
        return sorted;
    }

    /** dry run：列出會執行的步驟與完整 SQL。 */
    public List<String> describe(MigrationPlan plan) {
        List<String> out = new ArrayList<>();
        if (plan.steps().isEmpty() && plan.baseline().isEmpty()) {
            out.add("沒有要執行的步驟（資料庫在 v" + plan.from() + "）");
            return out;
        }
        out.add("將從 v" + plan.from() + " 升級到 v" + plan.to() + "，共 " + plan.steps().size() + " 步，每步一個交易。");
        out.add("== 執行前備份：所有 foila_ 資料表以 COPY 匯出成 CSV（含 manifest 與 SHA-256）到 "
                + (backupStore == null ? "<未設定備份位置>" : backupStore.root().toString()) + "/<時間>_v" + plan.from() + "_migrate/");
        out.add("== 每個交易開頭：");
        out.add("  SET LOCAL lock_timeout = '" + LOCK_TIMEOUT + "';");
        out.add("  SELECT pg_advisory_xact_lock(" + LOCK_KEY + ");");
        for (String sql : BOOTSTRAP) {
            appendSql(out, sql);
        }
        describeBaseline(out, plan.baseline());
        for (Migration m : plan.steps()) {
            out.add("== v" + m.version() + " " + m.name() + "：" + m.description());
            out.add("   checksum " + m.checksum());
            for (String sql : m.up()) {
                appendSql(out, sql);
            }
            out.add("  INSERT INTO foila_schema_version (version, name, checksum, applied_at, execution_ms, installed_rank, baseline)"
                    + " VALUES (" + m.version() + ", '" + m.name() + "', '" + m.checksum() + "', now(), <耗時>, <下一個順序>, false);");
        }
        return out;
    }

    private void describeBaseline(List<String> out, List<Applied> baseline) {
        if (baseline.isEmpty()) {
            return;
        }
        out.add("== 補記 baseline（舊版插件執行過、沒有 checksum 的版本；只代表從此開始比對，內容由結構驗證負責）");
        for (Applied a : baseline) {
            Migration m = migrations.get(a.version() - 1);
            out.add("  UPDATE foila_schema_version SET name = '" + m.name() + "', checksum = '" + m.checksum()
                    + "', baseline = true, installed_rank = COALESCE(installed_rank, <下一個順序>) WHERE version = "
                    + a.version() + " AND checksum IS NULL;");
        }
    }

    /**
     * 依請求升級（或 dry run），寫入遷移紀錄。升到最新版本時會驗證結構，結果放在
     * {@link MigrateOutcome#verifyProblems()}（不拋例外，由呼叫端決定如何處理）。
     */
    public MigrateOutcome migrate(Connection conn, MigrateRequest req, String actor) throws SQLException {
        MigrationLog.Run run = log.begin(req.dryRun() ? "migrate dry-run" : "migrate", actor, describeRequest(req));
        int from = -1;
        try {
            MigrationPlan plan = planMigrate(conn, req);
            from = plan.from();
            run.info("資料庫目前 v" + plan.from() + "，計畫執行 " + plan.steps().size() + " 步"
                    + (plan.steps().isEmpty() ? "" : "：" + plan.steps().stream().map(Migration::toString)
                    .collect(Collectors.joining("、")) + "，目標 v" + plan.to())
                    + (plan.baseline().isEmpty() ? "" : "；需補記 baseline：" + plan.baseline().stream()
                    .map(a -> "v" + a.version()).collect(Collectors.joining("、"))));
            if (req.dryRun()) {
                List<String> lines = describe(plan);
                run.info("dry run（未寫入資料庫），會執行的內容：\n" + String.join("\n", lines));
                run.end(true, "dry run 完成，未寫入；v" + plan.from() + " → v" + plan.to(), null);
                return new MigrateOutcome(plan, List.of(), lines, null);
            }
            if (!plan.steps().isEmpty() || !plan.baseline().isEmpty()) {
                createBackup(conn, "migrate", actor, plan.from(), run);
            }
            if (!plan.baseline().isEmpty()) {
                inTransaction(conn, () -> {
                    lockAndBootstrap(conn);
                    requireHealthy(status(conn));
                    baselineIfNeeded(conn, run);
                    return null;
                });
            }
            List<Migration> done = apply(conn, plan, run);
            List<String> problems = null;
            int now = plan.to();
            if (now == latest()) {
                problems = verify(conn);
                logVerify(run, problems);
            }
            boolean ok = problems == null || problems.isEmpty();
            run.end(ok, "v" + plan.from() + " → v" + now + "，執行 " + done.size() + " 步"
                    + (ok ? "" : "，但結構驗證失敗"), null);
            return new MigrateOutcome(plan, done, List.of(), problems);
        } catch (SQLException | RuntimeException ex) {
            run.end(false, from < 0 ? "未執行任何步驟" : "從 v" + from + " 升級中止", ex);
            throw ex;
        }
    }

    /** 自動模式：升到最新後驗證結構；版本表檢查或結構驗證不通過時拋出例外。 */
    public List<Migration> migrateToLatestAndVerify(Connection conn, String actor) throws SQLException {
        MigrateOutcome out = migrate(conn, MigrateRequest.latest(false), actor);
        if (out.verifyProblems() != null && !out.verifyProblems().isEmpty()) {
            throw new SchemaMismatchException(out.verifyProblems());
        }
        return out.applied();
    }

    private List<Migration> apply(Connection conn, MigrationPlan plan, MigrationLog.Run run) throws SQLException {
        List<Migration> done = new ArrayList<>();
        for (Migration m : plan.steps()) {
            long t0 = System.nanoTime();
            try {
                inTransaction(conn, () -> {
                    lockAndBootstrap(conn);
                    Status s = status(conn);
                    requireHealthy(s);
                    baselineIfNeeded(conn, run);
                    if (s.current() != m.version() - 1) {
                        throw new MigrationException("執行 " + m + " 前資料庫版本是 v" + s.current() + "，預期 v"
                                + (m.version() - 1) + "（可能有其他人同時操作），已中止");
                    }
                    long sqlStart = System.nanoTime();
                    try (Statement st = conn.createStatement()) {
                        for (String sql : m.up()) {
                            st.execute(sql);
                        }
                    }
                    long sqlMs = (System.nanoTime() - sqlStart) / 1_000_000;
                    try (PreparedStatement ps = conn.prepareStatement(INSERT_VERSION)) {
                        ps.setInt(1, m.version());
                        ps.setString(2, m.name());
                        ps.setString(3, m.checksum());
                        ps.setLong(4, sqlMs);
                        ps.executeUpdate();
                    }
                    return null;
                });
            } catch (SQLException | RuntimeException ex) {
                run.step("v" + m.version() + " " + m.name(), false, (System.nanoTime() - t0) / 1_000_000, ex.getMessage());
                throw ex;
            }
            run.step("v" + m.version() + " " + m.name(), true, (System.nanoTime() - t0) / 1_000_000, null);
            done.add(m);
        }
        return done;
    }

    // ---------------------------------------------------------------- 回退

    /** 規劃回退到 {@code target}（不使用備份還原資料）。 */
    public RollbackPlan planRollback(Connection conn, int target) throws SQLException {
        return planRollback(conn, target, null);
    }

    /**
     * 規劃回退到 {@code target}（不寫入）：要執行的 down、受影響的資料表與列數、資料遺失警告。
     * {@code restore} 不為 null 時，回退後用該備份的內容取代資料；此時 {@code target} 可以等於目前版本
     * （只還原資料、不改結構）。備份必須是 {@code target} 版本，且結構 checksum 與目前程式相同。
     */
    public RollbackPlan planRollback(Connection conn, int target, DbBackupStore.BackupInfo restore) throws SQLException {
        Status s = status(conn);
        requireHealthy(s);
        int current = s.current();
        if (target < 0) {
            throw new MigrationException("目標版本不可小於 0");
        }
        if (restore == null && target >= current) {
            throw new MigrationException("目標 v" + target + " 必須小於目前版本 v" + current
                    + "（只想還原資料、不改結構時，請用 --restore 指定備份）");
        }
        if (restore != null && target > current) {
            throw new MigrationException("還原的目標 v" + target + " 不可大於目前版本 v" + current);
        }
        if (restore != null) {
            if (restore.schemaVersion() != target) {
                throw new MigrationException("備份 " + restore.id() + " 是 v" + restore.schemaVersion()
                        + " 的資料，只能用在回退到 v" + restore.schemaVersion() + "（目前要求 v" + target + "）");
            }
            String expected = DbBackupStore.schemaChecksum(migrations, target);
            if (!expected.equals(restore.schemaChecksum())) {
                throw new MigrationException("備份 " + restore.id() + " 的結構 checksum " + abbreviate(restore.schemaChecksum())
                        + " 與目前程式的 v" + target + "（" + abbreviate(expected) + "）不同，無法安全還原");
            }
        }
        List<Migration> steps = migrations.stream()
                .filter(m -> m.version() > target && m.version() <= current)
                .sorted(Comparator.comparingInt(Migration::version).reversed())
                .toList();

        Set<String> tables = new LinkedHashSet<>();
        steps.forEach(m -> tables.addAll(m.backupTables()));
        if (restore != null) {
            restore.tables().stream().map(DbBackupStore.TableBackup::table)
                    .filter(t -> !t.equals(DbBackupStore.VERSION_TABLE)).forEach(tables::add);
        }
        Map<String, Long> affected = new LinkedHashMap<>();
        for (String t : tables) {
            if (tableExists(conn, t)) {
                affected.put(t, countRows(conn, t));
            }
        }
        List<String> warnings = new ArrayList<>();
        for (Migration m : steps) {
            if (m.downLosesData()) {
                String rows = m.backupTables().stream()
                        .filter(affected::containsKey)
                        .map(t -> t + " 目前 " + affected.get(t) + " 列")
                        .collect(Collectors.joining("、"));
                warnings.add(m + "：" + m.downWarning() + (rows.isEmpty() ? "" : "（" + rows + "）"));
            }
        }
        if (restore != null) {
            String replaced = restore.tables().stream()
                    .filter(t -> !t.table().equals(DbBackupStore.VERSION_TABLE))
                    .map(t -> t.table() + "（目前 " + affected.getOrDefault(t.table(), 0L) + " 列 → 備份 " + t.rows() + " 列）")
                    .collect(Collectors.joining("、"));
            warnings.add("用備份 " + restore.id() + "（" + restore.createdAt() + "）取代資料：" + replaced
                    + "；這份備份之後的所有變更都會消失");
        }
        return new RollbackPlan(current, target, steps, affected, !warnings.isEmpty(), warnings, s.needsBaseline(), restore);
    }

    /** dry run：列出回退前的備份、down SQL、版本表變更與還原內容。 */
    public List<String> describe(RollbackPlan plan) {
        List<String> out = new ArrayList<>();
        out.add("將從 v" + plan.from() + " 回退到 v" + plan.target() + "，回退 " + plan.steps().size() + " 步"
                + (plan.restore() == null ? "" : "並用備份 " + plan.restore().id() + " 還原資料")
                + "，全部在同一個交易內（失敗則完整回滾）：");
        if (plan.losesData()) {
            out.add("!! 警告：這次操作會刪除或覆蓋資料，執行時必須加上 --confirm-data-loss");
            plan.warnings().forEach(w -> out.add("!!   " + w));
        }
        out.add("== 執行前備份：所有 foila_ 資料表以 COPY 匯出成 CSV（含 manifest 與 SHA-256）到 "
                + (backupStore == null ? "<未設定備份位置>" : backupStore.root().toString()) + "/<時間>_v" + plan.from() + "_rollback/");
        plan.affected().forEach((t, rows) -> out.add("   " + t + "：" + rows + " 列"));
        out.add("  SET LOCAL lock_timeout = '" + LOCK_TIMEOUT + "';");
        out.add("  SELECT pg_advisory_xact_lock(" + LOCK_KEY + ");");
        for (String sql : BOOTSTRAP) {
            appendSql(out, sql);
        }
        describeBaseline(out, plan.baseline());
        for (Migration m : plan.steps()) {
            out.add("== 回退 v" + m.version() + " " + m.name() + (m.downLosesData() ? "（會刪除資料）" : ""));
            if (m.down().isEmpty()) {
                out.add("  -- 不需要改結構");
            }
            for (String sql : m.down()) {
                appendSql(out, sql);
            }
            out.add("  DELETE FROM foila_schema_version WHERE version = " + m.version() + ";");
        }
        if (plan.restore() != null) {
            DbBackupStore.BackupInfo b = plan.restore();
            List<DbBackupStore.TableBackup> data = b.tables().stream()
                    .filter(t -> !t.table().equals(DbBackupStore.VERSION_TABLE)).toList();
            out.add("== 用備份 " + b.id() + " 還原資料（" + b.dir() + "）");
            if (!data.isEmpty()) {
                out.add("  TRUNCATE TABLE " + String.join(", ", data.stream().map(DbBackupStore.TableBackup::table).toList()) + ";");
            }
            for (DbBackupStore.TableBackup t : data) {
                out.add("  COPY " + t.table() + " (" + String.join(", ", t.columns()) + ") FROM STDIN WITH (FORMAT csv, HEADER true);  -- "
                        + t.file() + "，" + t.rows() + " 列");
            }
            out.add("  -- 之後把 serial 序列調到各表最大 id 之後");
        }
        return out;
    }

    /** {@link #rollback(Connection, int, boolean, boolean, String, String)}，不用備份還原資料。 */
    public RollbackOutcome rollback(Connection conn, int target, boolean confirmDataLoss, boolean dryRun,
                                    String actor) throws SQLException {
        return rollback(conn, target, confirmDataLoss, dryRun, null, actor);
    }

    /**
     * 回退到 {@code target}（或 dry run），寫入遷移紀錄。執行前一律先做檔案備份。
     * 會刪除或覆蓋資料時必須 {@code confirmDataLoss}，否則拋出 {@link MigrationException} 且不做任何變更。
     *
     * @param restoreId 不為 null 時，回退後用這份備份（{@link DbBackupStore} 的 id）的內容取代資料
     */
    public RollbackOutcome rollback(Connection conn, int target, boolean confirmDataLoss, boolean dryRun,
                                    String restoreId, String actor) throws SQLException {
        MigrationLog.Run run = log.begin(dryRun ? "rollback dry-run" : "rollback", actor,
                "目標 v" + target + (restoreId == null ? "" : " --restore " + restoreId)
                        + (confirmDataLoss ? " --confirm-data-loss" : ""));
        int from = -1;
        try {
            DbBackupStore.BackupInfo restore = null;
            if (restoreId != null) {
                restore = findVerifiedBackup(restoreId);
                run.info("還原來源：備份 " + restore.id() + "（" + restore.createdAt() + "，" + restore.summary()
                        + "，schema checksum " + restore.schemaChecksum() + "），檔案 SHA-256 檢查通過");
            }
            RollbackPlan plan = planRollback(conn, target, restore);
            from = plan.from();
            run.info("資料庫目前 v" + plan.from() + "，計畫回退 " + plan.steps().size() + " 步"
                    + (plan.steps().isEmpty() ? "" : "：" + plan.steps().stream().map(Migration::toString)
                    .collect(Collectors.joining("、")))
                    + "，目標 v" + plan.target()
                    + (plan.affected().isEmpty() ? "" : "；受影響的資料表：" + plan.affected().entrySet().stream()
                    .map(e -> e.getKey() + "（" + e.getValue() + " 列）").collect(Collectors.joining("、"))));
            plan.warnings().forEach(w -> run.info("警告：會刪除或覆蓋資料：" + w));
            if (dryRun) {
                List<String> lines = describe(plan);
                run.info("dry run（未寫入資料庫），會執行的內容：\n" + String.join("\n", lines));
                run.end(true, "dry run 完成，未寫入；v" + plan.from() + " → v" + plan.target(), null);
                return new RollbackOutcome(plan, null, lines);
            }
            if (plan.losesData() && !confirmDataLoss) {
                throw new MigrationException("這次操作會刪除或覆蓋資料，已拒絕執行：" + String.join("；", plan.warnings())
                        + "。確認後請加上 --confirm-data-loss（執行前會先備份）");
            }
            DbBackupStore.BackupInfo backup = createBackup(conn, "rollback", actor, plan.from(), run);
            try {
                execRollback(conn, plan, run);
            } catch (SQLException | IOException | RuntimeException ex) {
                run.info("回退交易已回滾：以上回退與還原都未生效（執行前的備份 " + backup.id() + " 保留）");
                throw ex;
            }
            run.end(true, "v" + plan.from() + " → v" + plan.target() + "，回退 " + plan.steps().size() + " 步"
                    + (plan.restore() == null ? "" : "，已用備份 " + plan.restore().id() + " 還原資料")
                    + "，執行前備份 " + backup.id(), null);
            return new RollbackOutcome(plan, backup, List.of());
        } catch (IOException ex) {
            MigrationException wrapped = new MigrationException("讀寫備份檔失敗：" + ex.getMessage());
            wrapped.initCause(ex);
            run.end(false, from < 0 ? "未執行任何回退" : "從 v" + from + " 回退中止", wrapped);
            throw wrapped;
        } catch (SQLException | RuntimeException ex) {
            run.end(false, from < 0 ? "未執行任何回退" : "從 v" + from + " 回退中止", ex);
            throw ex;
        }
    }

    private void execRollback(Connection conn, RollbackPlan plan, MigrationLog.Run run) throws SQLException, IOException {
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            lockAndBootstrap(conn);
            Status s = status(conn);
            requireHealthy(s);
            if (s.current() != plan.from()) {
                throw new MigrationException("規劃回退時資料庫在 v" + plan.from() + "，現在是 v" + s.current()
                        + "（可能有其他人同時操作），已中止");
            }
            baselineIfNeeded(conn, run);
            try (Statement st = conn.createStatement()) {
                for (Migration m : plan.steps()) {
                    long t0 = System.nanoTime();
                    String what = "回退 v" + m.version() + " " + m.name();
                    try {
                        for (String sql : m.down()) {
                            st.execute(sql);
                        }
                        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM foila_schema_version WHERE version = ?")) {
                            ps.setInt(1, m.version());
                            ps.executeUpdate();
                        }
                        run.step(what, true, (System.nanoTime() - t0) / 1_000_000, null);
                    } catch (SQLException | RuntimeException ex) {
                        run.step(what, false, (System.nanoTime() - t0) / 1_000_000, ex.getMessage());
                        throw ex;
                    }
                }
            }
            if (plan.restore() != null) {
                long t0 = System.nanoTime();
                String what = "用備份 " + plan.restore().id() + " 還原資料（" + plan.restore().totalRows() + " 列）";
                try {
                    requireStore().restore(conn, plan.restore());
                    run.step(what, true, (System.nanoTime() - t0) / 1_000_000, null);
                } catch (SQLException | IOException | RuntimeException ex) {
                    run.step(what, false, (System.nanoTime() - t0) / 1_000_000, ex.getMessage());
                    throw ex;
                }
            }
            conn.commit();
        } catch (SQLException | IOException | RuntimeException ex) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    // ---------------------------------------------------------------- 備份

    /** 列出檔案備份（最新在前）。 */
    public List<DbBackupStore.BackupInfo> listBackups() throws SQLException {
        try {
            return requireStore().list();
        } catch (IOException ex) {
            throw new MigrationException("讀取備份清單失敗：" + ex.getMessage());
        }
    }

    private DbBackupStore.BackupInfo findVerifiedBackup(String id) throws SQLException, IOException {
        DbBackupStore store = requireStore();
        DbBackupStore.BackupInfo b = store.find(id).orElseThrow(() -> new MigrationException(
                "找不到備份 " + id + "（備份清單：" + store.indexFile() + "）"));
        List<String> problems = store.verifyFiles(b);
        if (!problems.isEmpty()) {
            throw new MigrationException("備份 " + id + " 的檔案檢查不通過：" + String.join("；", problems));
        }
        return b;
    }

    private DbBackupStore.BackupInfo createBackup(Connection conn, String operation, String actor, int version,
                                                  MigrationLog.Run run) throws SQLException {
        long t0 = System.nanoTime();
        try {
            DbBackupStore.BackupInfo b = requireStore().create(conn, operation, actor, version, migrations);
            run.step("執行前備份（v" + version + "，" + b.tables().size() + " 個資料表、" + b.totalRows() + " 列）",
                    true, (System.nanoTime() - t0) / 1_000_000, null);
            run.info("備份紀錄：id=" + b.id() + "，時間=" + b.createdAt() + "，版本=v" + b.schemaVersion()
                    + "，schema checksum=" + b.schemaChecksum() + "，位置=" + b.dir().toAbsolutePath()
                    + "，清單=" + requireStore().indexFile().toAbsolutePath());
            for (DbBackupStore.TableBackup t : b.tables()) {
                run.info("  " + t.file() + "：" + t.rows() + " 列，SHA-256 " + t.sha256());
            }
            return b;
        } catch (SQLException | RuntimeException ex) {
            run.step("執行前備份", false, (System.nanoTime() - t0) / 1_000_000, ex.getMessage());
            throw ex;
        }
    }

    private DbBackupStore requireStore() throws MigrationException {
        DbBackupStore store = backupStore;
        if (store == null) {
            throw new MigrationException("未設定資料庫備份位置，拒絕在沒有備份的情況下升級或回退");
        }
        return store;
    }

    // ---------------------------------------------------------------- 工具

    /** 在已持有鎖的交易內，補記沒有 checksum 的舊版本列。 */
    private void baselineIfNeeded(Connection conn, MigrationLog.Run run) throws SQLException {
        List<Applied> todo = status(conn).needsBaseline();
        for (Applied a : todo) {
            Migration m = migrations.get(a.version() - 1);
            try (PreparedStatement ps = conn.prepareStatement(BASELINE_VERSION)) {
                ps.setString(1, m.name());
                ps.setString(2, m.checksum());
                ps.setInt(3, a.version());
                ps.executeUpdate();
            }
            run.info("補記 baseline：v" + a.version() + " " + m.name() + " checksum " + m.checksum()
                    + "（舊版插件執行時未記錄內容，從此開始比對）");
        }
    }

    private static void logStatus(MigrationLog.Run run, Status s) {
        run.info("版本表：" + (s.versionTableExists() ? "v" + s.current() : "不存在（全新資料庫）")
                + "，待執行 " + s.pending().size() + " 步"
                + (s.pending().isEmpty() ? "" : "：" + s.pending().stream().map(Migration::toString)
                .collect(Collectors.joining("、")))
                + (s.needsBaseline().isEmpty() ? "" : "；需補記 baseline：" + s.needsBaseline().stream()
                .map(a -> "v" + a.version()).collect(Collectors.joining("、"))));
        s.problems().forEach(p -> run.info("版本表檢查不通過：" + p));
    }

    private static void logVerify(MigrationLog.Run run, List<String> problems) {
        if (problems.isEmpty()) {
            run.info("結構驗證：通過");
        } else {
            problems.forEach(p -> run.info("結構驗證失敗：" + p));
        }
    }

    private static String describeRequest(MigrateRequest req) {
        String base = switch (req.kind()) {
            case LATEST -> "升到最新";
            case TO -> "--to " + req.version();
            case STEP -> "--step " + req.version();
            case NEXT -> "--step next";
            case ONLY -> "--only " + String.join(",", req.names());
        };
        return base + (req.dryRun() ? " --dry-run" : "");
    }

    static String backupName(String stamp, String table) {
        return BACKUP_PREFIX + stamp + "_" + table;
    }

    private static void requireHealthy(Status s) throws MigrationException {
        if (!s.problems().isEmpty()) {
            throw new MigrationException("版本表檢查不通過，拒絕執行：" + String.join("；", s.problems()));
        }
    }

    private static void lockAndBootstrap(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("SET LOCAL lock_timeout = '" + LOCK_TIMEOUT + "'");
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            ps.setLong(1, LOCK_KEY);
            ps.execute();
        }
        try (Statement st = conn.createStatement()) {
            for (String sql : BOOTSTRAP) {
                st.execute(sql);
            }
        }
    }

    private static <T> T inTransaction(Connection conn, TxWork<T> work) throws SQLException {
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            T result = work.run();
            conn.commit();
            return result;
        } catch (SQLException | RuntimeException ex) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    static boolean tableExists(Connection conn, String table) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private static long countRows(Connection conn, String table) throws SQLException {
        // 表名只來自程式內的常數或依常數產生的備份名，不含使用者輸入
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static Set<String> columnNames(ResultSetMetaData md) throws SQLException {
        Set<String> out = new HashSet<>();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            out.add(md.getColumnName(i).toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static String trimOrNull(String s) {
        return s == null ? null : s.trim();
    }

    private static String abbreviate(String checksum) {
        return checksum.length() > 12 ? checksum.substring(0, 12) + "…" : checksum;
    }

    private static void appendSql(List<String> out, String sql) {
        for (String line : (sql + ";").split("\n")) {
            out.add("  " + line);
        }
    }
}
