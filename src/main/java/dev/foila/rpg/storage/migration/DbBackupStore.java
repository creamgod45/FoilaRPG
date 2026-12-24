package dev.foila.rpg.storage.migration;

import dev.foila.rpg.migration.BackupIndex;
import org.postgresql.PGConnection;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * 資料庫檔案備份。每次升級或回退前，把目前 schema 內所有 {@code foila_} 資料表以 PostgreSQL 的
 * {@code COPY ... TO STDOUT (FORMAT csv, HEADER true)} 匯出到插件資料夾：
 *
 * <pre>
 * plugins/FoilaRPG/backups/db/
 *   backup-index.tsv                      備份清單（每次備份一列）
 *   20261220-051233-120_v3_migrate/       一次備份
 *     manifest.properties                 版本、checksum、各資料表的列數、欄位、檔案 SHA-256
 *     foila_player.csv ...
 * </pre>
 *
 * 匯出在 REPEATABLE READ 唯讀交易內進行，所有資料表來自同一個快照。
 *
 * <p>{@code schema_checksum} 是「v1..v版本 每一步的 {@link Migration#checksum()}」串接後的 SHA-256，
 * 代表這份備份的資料表結構。用備份還原時（{@code rollback --restore}），備份的版本必須等於回退目標，
 * 而且 schema_checksum 必須與目前程式相同，各 CSV 的 SHA-256 也必須相符，否則拒絕還原。
 */
public final class DbBackupStore {

    public static final String MANIFEST = "manifest.properties";
    public static final List<String> INDEX_COLUMNS = List.of(
            "id", "created_at", "operation", "actor", "schema_version", "schema_checksum", "path", "tables");

    /** 還原時的資料表順序：被參照的表在前（外鍵）；其他表依名稱排在後面。 */
    private static final List<String> ORDER = List.of(
            "foila_player", "foila_player_skill", "foila_economy_account", "foila_economy_ledger");

    /** 不還原的表：版本表由回退流程維護，不從備份覆蓋。 */
    static final String VERSION_TABLE = "foila_schema_version";

    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT);

    /** 一個資料表在備份中的內容。 */
    public record TableBackup(String table, String file, long rows, List<String> columns, String sha256) {
    }

    /** 一份備份。 */
    public record BackupInfo(String id, Path dir, Instant createdAt, String operation, String actor,
                             int schemaVersion, String schemaChecksum, List<TableBackup> tables) {
        public long totalRows() {
            return tables.stream().mapToLong(TableBackup::rows).sum();
        }

        public String summary() {
            return "v" + schemaVersion + "，" + tables.size() + " 個資料表、" + totalRows() + " 列，位置 " + dir;
        }
    }

    private final Path root;
    private final Clock clock;
    private final BackupIndex index;

    public DbBackupStore(Path root) {
        this(root, Clock.systemDefaultZone());
    }

    DbBackupStore(Path root, Clock clock) {
        this.root = root;
        this.clock = clock;
        this.index = new BackupIndex(root.resolve("backup-index.tsv"), INDEX_COLUMNS);
    }

    public Path root() {
        return root;
    }

    public Path indexFile() {
        return index.file();
    }

    /** 版本 1..version 每一步 checksum 串接後的 SHA-256；version 0 時是空字串的雜湊。 */
    public static String schemaChecksum(List<Migration> migrations, int version) {
        StringBuilder sb = new StringBuilder();
        for (Migration m : migrations) {
            if (m.version() <= version) {
                sb.append('v').append(m.version()).append(':').append(m.checksum()).append('\n');
            }
        }
        return BackupIndex.sha256(sb.toString());
    }

    // ---------------------------------------------------------------- 建立

    /**
     * 匯出所有 foila_ 資料表。使用呼叫端的連線，在自己的唯讀交易內完成（呼叫前連線不可有進行中的交易）。
     * 失敗時刪除不完整的備份資料夾並拋出例外。
     */
    public BackupInfo create(Connection conn, String operation, String actor, int schemaVersion,
                             List<Migration> migrations) throws SQLException {
        Instant now = clock.instant();
        String id = ID_TIME.format(now.atZone(ZoneId.systemDefault())) + "_v" + schemaVersion + "_"
                + operation.replaceAll("[^A-Za-z0-9-]", "-");
        Path dir = root.resolve(id);
        String schemaChecksum = schemaChecksum(migrations, schemaVersion);
        boolean oldAutoCommit = conn.getAutoCommit();
        int oldIsolation = conn.getTransactionIsolation();
        List<TableBackup> tables = new ArrayList<>();
        try {
            Files.createDirectories(dir);
            conn.setAutoCommit(false);
            conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            try (Statement st = conn.createStatement()) {
                st.execute("SET TRANSACTION READ ONLY");
            }
            PgCopy copy = pgCopy(conn);
            for (String table : listTables(conn)) {
                Path file = dir.resolve(table + ".csv");
                long rows;
                try (OutputStream out = Files.newOutputStream(file)) {
                    rows = copy.copyOut("COPY (SELECT * FROM " + table + ") TO STDOUT WITH (FORMAT csv, HEADER true)", out);
                }
                tables.add(new TableBackup(table, file.getFileName().toString(), rows, columns(conn, table),
                        BackupIndex.sha256(file)));
            }
            conn.commit();
            BackupInfo info = new BackupInfo(id, dir, now, operation, actor, schemaVersion, schemaChecksum, tables);
            writeManifest(info);
            index.append(List.of(id, now.toString(), operation, actor, String.valueOf(schemaVersion), schemaChecksum,
                    dir.toAbsolutePath().toString(),
                    String.join(",", tables.stream().map(t -> t.table() + "(" + t.rows() + ")").toList())));
            return info;
        } catch (IOException | SQLException | RuntimeException ex) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            deleteQuietly(dir);
            if (ex instanceof SQLException sql) {
                throw sql;
            }
            throw new MigrationException("建立資料庫備份失敗（" + dir + "）：" + ex.getMessage());
        } finally {
            conn.setTransactionIsolation(oldIsolation);
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    // ---------------------------------------------------------------- 查詢

    /** 所有備份，最新在前。讀不懂的資料夾略過。 */
    public List<BackupInfo> list() throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<BackupInfo> out = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path d : dirs.filter(Files::isDirectory).toList()) {
                if (Files.exists(d.resolve(MANIFEST))) {
                    try {
                        out.add(readManifest(d));
                    } catch (IOException | RuntimeException ignored) {
                        // 不完整或手動改壞的備份不列出
                    }
                }
            }
        }
        out.sort(Comparator.comparing(BackupInfo::createdAt).thenComparing(BackupInfo::id).reversed());
        return out;
    }

    public Optional<BackupInfo> find(String id) throws IOException {
        Path d = root.resolve(id).normalize();
        if (!d.startsWith(root.normalize()) || !Files.exists(d.resolve(MANIFEST))) {
            return Optional.empty();
        }
        return Optional.of(readManifest(d));
    }

    /** 檢查每個 CSV 都存在且 SHA-256 與 manifest 相同；回傳問題清單。 */
    public List<String> verifyFiles(BackupInfo info) throws IOException {
        List<String> problems = new ArrayList<>();
        for (TableBackup t : info.tables()) {
            Path f = info.dir().resolve(t.file());
            if (!Files.exists(f)) {
                problems.add("缺少檔案 " + f);
            } else if (!BackupIndex.sha256(f).equals(t.sha256())) {
                problems.add(f.getFileName() + " 的 SHA-256 與備份紀錄不符（檔案被修改或損壞）");
            }
        }
        return problems;
    }

    // ---------------------------------------------------------------- 還原

    /**
     * 在呼叫端的交易內，用備份內容取代資料表內容（版本表除外）：TRUNCATE 備份中的資料表後以 COPY 匯入，
     * 再把 serial 序列調到最大值之後。結構必須已經是備份的版本（由呼叫端檢查 schema_checksum）。
     */
    public void restore(Connection conn, BackupInfo info) throws SQLException, IOException {
        List<TableBackup> data = info.tables().stream()
                .filter(t -> !t.table().equals(VERSION_TABLE))
                .sorted(Comparator.comparingInt(t -> orderOf(t.table())))
                .toList();
        if (data.isEmpty()) {
            return;
        }
        for (TableBackup t : data) {
            if (!SchemaMigrator.tableExists(conn, t.table())) {
                throw new MigrationException("備份中的資料表 " + t.table() + " 在目前的資料庫不存在，無法還原");
            }
        }
        try (Statement st = conn.createStatement()) {
            st.execute("TRUNCATE TABLE " + String.join(", ", data.stream().map(TableBackup::table).toList()));
        }
        PgCopy copy = pgCopy(conn);
        for (TableBackup t : data) {
            try (InputStream in = Files.newInputStream(info.dir().resolve(t.file()))) {
                long rows = copy.copyIn("COPY " + t.table() + " (" + String.join(", ", t.columns())
                        + ") FROM STDIN WITH (FORMAT csv, HEADER true)", in);
                if (rows != t.rows()) {
                    throw new MigrationException(t.table() + " 匯入 " + rows + " 列，備份記錄是 " + t.rows() + " 列");
                }
            }
            resetSequences(conn, t.table());
        }
    }

    // ---------------------------------------------------------------- 工具

    static List<String> listTables(Connection conn) throws SQLException {
        List<String> tables = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = current_schema() AND c.relkind IN ('r', 'p')
                  AND c.relname LIKE 'foila\\_%' AND c.relname NOT LIKE 'foila\\_bak\\_%'""");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                tables.add(rs.getString(1));
            }
        }
        tables.sort(Comparator.comparingInt(DbBackupStore::orderOf).thenComparing(Comparator.naturalOrder()));
        return tables;
    }

    private static int orderOf(String table) {
        if (table.equals(VERSION_TABLE)) {
            return -1;
        }
        int i = ORDER.indexOf(table);
        return i < 0 ? ORDER.size() : i;
    }

    private static List<String> columns(Connection conn, String table) throws SQLException {
        List<String> cols = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = ? ORDER BY ordinal_position""")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cols.add(rs.getString(1));
                }
            }
        }
        return cols;
    }

    private static void resetSequences(Connection conn, String table) throws SQLException {
        List<String[]> seqs = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT column_name, pg_get_serial_sequence(quote_ident(table_name), column_name)
                FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = ?""")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    if (rs.getString(2) != null) {
                        seqs.add(new String[]{rs.getString(1), rs.getString(2)});
                    }
                }
            }
        }
        for (String[] s : seqs) {
            try (PreparedStatement ps = conn.prepareStatement("SELECT setval(?, COALESCE((SELECT MAX(" + s[0]
                    + ") FROM " + table + "), 1), (SELECT MAX(" + s[0] + ") FROM " + table + ") IS NOT NULL)")) {
                ps.setString(1, s[1]);
                ps.execute();
            }
        }
    }

    /** PostgreSQL COPY 的最小介面：同時支援「與插件同一份」和「別的類別載入器載入」的驅動程式連線。 */
    interface PgCopy {
        long copyOut(String sql, OutputStream out) throws SQLException, IOException;

        long copyIn(String sql, InputStream in) throws SQLException, IOException;
    }

    /**
     * 取得連線的 COPY API。
     * <p>
     * 不能只用 {@code conn.unwrap(PGConnection.class)}：伺服器上若有別的插件也帶了未搬移套件名稱的
     * PostgreSQL 驅動程式（或插件被熱重載過），連線池拿到的實際連線可能來自另一個類別載入器，
     * 它實作的是「另一份」{@code org.postgresql.PGConnection}，unwrap 會失敗
     * （Cannot unwrap to org.postgresql.PGConnection）。這時改用反射，呼叫那份驅動程式自己的
     * {@code getCopyAPI()}、{@code copyOut}、{@code copyIn}。
     */
    static PgCopy pgCopy(Connection conn) throws SQLException {
        Connection raw = conn.isWrapperFor(Connection.class) ? conn.unwrap(Connection.class) : conn;
        if (raw instanceof PGConnection pg) {
            var api = pg.getCopyAPI();
            return new PgCopy() {
                @Override
                public long copyOut(String sql, OutputStream out) throws SQLException, IOException {
                    return api.copyOut(sql, out);
                }

                @Override
                public long copyIn(String sql, InputStream in) throws SQLException, IOException {
                    return api.copyIn(sql, in);
                }
            };
        }
        return reflectiveCopy(raw);
    }

    /** 不經過插件自己的 PostgreSQL 類別，直接用連線所屬驅動程式的 COPY API（測試也直接呼叫）。 */
    static PgCopy reflectiveCopy(Connection raw) throws SQLException {
        Object api;
        Method out;
        Method in;
        try {
            Method getCopyApi = publicMethod(raw.getClass(), "getCopyAPI");
            if (getCopyApi == null) {
                throw new SQLException("連線不是 PostgreSQL 連線，無法使用 COPY：" + raw.getClass().getName());
            }
            api = getCopyApi.invoke(raw);
            out = publicMethod(api.getClass(), "copyOut", String.class, OutputStream.class);
            in = publicMethod(api.getClass(), "copyIn", String.class, InputStream.class);
            if (out == null || in == null) {
                throw new SQLException("PostgreSQL 驅動程式的 CopyManager 缺少 copyOut/copyIn：" + api.getClass().getName());
            }
        } catch (IllegalAccessException ex) {
            throw new SQLException("無法存取 PostgreSQL COPY API：" + ex.getMessage(), ex);
        } catch (InvocationTargetException ex) {
            throw asSql(ex.getCause());
        }
        Object copyApi = api;
        return new PgCopy() {
            @Override
            public long copyOut(String sql, OutputStream o) throws SQLException, IOException {
                return invokeCopy(out, copyApi, sql, o);
            }

            @Override
            public long copyIn(String sql, InputStream i) throws SQLException, IOException {
                return invokeCopy(in, copyApi, sql, i);
            }
        };
    }

    /** 在類別本身或它實作的公開介面上找公開方法（實作類別可能不是 public）。 */
    private static Method publicMethod(Class<?> type, String name, Class<?>... params) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            if (java.lang.reflect.Modifier.isPublic(c.getModifiers())) {
                try {
                    return c.getMethod(name, params);
                } catch (NoSuchMethodException ignored) {
                    // 繼續往上找
                }
            }
            for (Class<?> i : c.getInterfaces()) {
                if (java.lang.reflect.Modifier.isPublic(i.getModifiers())) {
                    try {
                        return i.getMethod(name, params);
                    } catch (NoSuchMethodException ignored) {
                        // 換下一個介面
                    }
                }
            }
        }
        return null;
    }

    private static long invokeCopy(Method m, Object api, String sql, Object stream) throws SQLException, IOException {
        try {
            return ((Number) m.invoke(api, sql, stream)).longValue();
        } catch (IllegalAccessException ex) {
            throw new SQLException("無法存取 PostgreSQL COPY API：" + ex.getMessage(), ex);
        } catch (InvocationTargetException ex) {
            Throwable c = ex.getCause();
            if (c instanceof IOException io) {
                throw io;
            }
            throw asSql(c);
        }
    }

    private static SQLException asSql(Throwable t) {
        if (t instanceof SQLException sql) {
            return sql;
        }
        if (t instanceof RuntimeException rt) {
            throw rt;
        }
        if (t instanceof Error err) {
            throw err;
        }
        return new SQLException(String.valueOf(t), t);
    }

    private void writeManifest(BackupInfo info) throws IOException {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("id", info.id());
        p.put("created_at", info.createdAt().toString());
        p.put("operation", info.operation());
        p.put("actor", info.actor());
        p.put("schema_version", String.valueOf(info.schemaVersion()));
        p.put("schema_checksum", info.schemaChecksum());
        p.put("tables", String.join(",", info.tables().stream().map(TableBackup::table).toList()));
        for (TableBackup t : info.tables()) {
            p.put("table." + t.table() + ".file", t.file());
            p.put("table." + t.table() + ".rows", String.valueOf(t.rows()));
            p.put("table." + t.table() + ".columns", String.join(",", t.columns()));
            p.put("table." + t.table() + ".sha256", t.sha256());
        }
        Properties props = new Properties();
        props.putAll(p);
        try (Writer w = Files.newBufferedWriter(info.dir().resolve(MANIFEST), StandardCharsets.UTF_8)) {
            props.store(w, "FoilaRPG database backup");
        }
    }

    private static BackupInfo readManifest(Path dir) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(dir.resolve(MANIFEST), StandardCharsets.UTF_8)) {
            p.load(r);
        }
        List<TableBackup> tables = new ArrayList<>();
        String list = p.getProperty("tables", "");
        if (!list.isBlank()) {
            for (String t : list.split(",")) {
                String cols = p.getProperty("table." + t + ".columns", "");
                tables.add(new TableBackup(t, p.getProperty("table." + t + ".file"),
                        Long.parseLong(p.getProperty("table." + t + ".rows")),
                        cols.isBlank() ? List.of() : List.of(cols.split(",")),
                        p.getProperty("table." + t + ".sha256")));
            }
        }
        return new BackupInfo(p.getProperty("id"), dir, Instant.parse(p.getProperty("created_at")),
                p.getProperty("operation"), p.getProperty("actor"),
                Integer.parseInt(p.getProperty("schema_version")), p.getProperty("schema_checksum"), tables);
    }

    private static void deleteQuietly(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // 清不掉的殘留不影響正確性：沒有 manifest 的資料夾不會被列為備份
        }
    }
}
