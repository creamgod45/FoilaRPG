package dev.foila.rpg.economy.cmi;

import org.bukkit.configuration.file.YamlConfiguration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 從 CMI 的 MySQL 讀使用者餘額（唯讀，只執行 SELECT）。是阻塞 I/O，只能在非 tick 執行緒呼叫。
 * MySQL 驅動程式由伺服器本身提供（Paper／Folia 內建 com.mysql.cj.jdbc.Driver）。
 */
public final class CmiSource {

    /** 實際使用的連線目標（密碼不顯示）。 */
    public record Target(String jdbcUrl, String username, String password, String table, String from) {
        @Override
        public String toString() {
            return jdbcUrl + "，帳號 " + username + "，資料表 " + table + "（" + from + "）";
        }
    }

    private final CmiImportSettings settings;
    private final Path serverRoot;
    private final Map<String, String> env;

    public CmiSource(CmiImportSettings settings, Path serverRoot, Map<String, String> env) {
        this.settings = settings;
        this.serverRoot = serverRoot;
        this.env = env;
    }

    /** 決定連線目標：config 有填的優先，其餘從 CMI 的資料庫設定檔補。 */
    public Target target() {
        String url = settings.jdbcUrl();
        String user = settings.username();
        String pass = settings.password();
        String table = settings.table();
        String from = "config.yml";
        if (pass == null || pass.isEmpty()) {
            pass = env.getOrDefault("FOILA_CMI_DB_PASSWORD", "");
        }
        if (url.isEmpty() || user.isEmpty() || table.isEmpty() || pass.isEmpty()) {
            Path file = serverRoot.resolve(settings.cmiDatabaseFile());
            if (!Files.isRegularFile(file)) {
                throw new IllegalStateException("找不到 CMI 的資料庫設定檔 " + file
                        + "；請在 economy.cmi-import 填 jdbc-url、username、password、table");
            }
            YamlConfiguration cmi = YamlConfiguration.loadConfiguration(file.toFile());
            from = "config.yml + " + settings.cmiDatabaseFile();
            String method = cmi.getString("storage.method", "");
            if (!method.isEmpty() && !method.equalsIgnoreCase("mysql")) {
                throw new IllegalStateException("CMI 的 storage.method 是 " + method + "，不是 MySQL；"
                        + "請在 economy.cmi-import 直接填 jdbc-url");
            }
            if (url.isEmpty()) {
                String host = cmi.getString("mysql.hostname", "");
                String database = cmi.getString("mysql.database", "");
                if (host.isEmpty() || database.isEmpty()) {
                    throw new IllegalStateException(settings.cmiDatabaseFile() + " 沒有 mysql.hostname 或 mysql.database；"
                            + "請在 economy.cmi-import 直接填 jdbc-url");
                }
                url = "jdbc:mysql://" + host + "/" + database
                        + "?useSSL=" + cmi.getBoolean("mysql.useSSL", false)
                        + "&allowPublicKeyRetrieval=true&characterEncoding=utf8";
            }
            if (user.isEmpty()) {
                user = cmi.getString("mysql.username", "");
            }
            if (pass.isEmpty()) {
                pass = cmi.getString("mysql.password", "");
            }
            if (table.isEmpty()) {
                table = cmi.getString("mysql.tablePrefix", "CMI_") + "users";
            }
        }
        if (!CmiImportSettings.IDENT.matcher(table).matches()) {
            throw new IllegalStateException("CMI 資料表名稱只能用英數與底線：" + table);
        }
        return new Target(url, user, pass, table, from);
    }

    /** 讀出所有使用者的 UUID、名稱與餘額。欄位不存在時，錯誤訊息會列出資料表實際的欄位。 */
    public List<CmiRow> readAll(Target t) throws SQLException {
        loadDriver();
        Properties props = new Properties();
        props.setProperty("user", t.username());
        props.setProperty("password", t.password());
        try (Connection conn = DriverManager.getConnection(t.jdbcUrl(), props)) {
            conn.setReadOnly(true);
            List<String> columns = columns(conn, t.table());
            if (columns.isEmpty()) {
                throw new SQLException("CMI 資料庫裡找不到資料表 " + t.table());
            }
            for (String col : List.of(settings.uuidColumn(), settings.nameColumn(), settings.balanceColumn())) {
                if (columns.stream().noneMatch(c -> c.equalsIgnoreCase(col))) {
                    throw new SQLException("資料表 " + t.table() + " 沒有欄位 " + col + "；實際欄位：" + columns
                            + "（請修改 economy.cmi-import 的欄位名稱）");
                }
            }
            String sql = "SELECT `" + settings.uuidColumn() + "`, `" + settings.nameColumn() + "`, `"
                    + settings.balanceColumn() + "` FROM `" + t.table() + "`";
            List<CmiRow> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    double b = rs.getDouble(3);
                    out.add(new CmiRow(rs.getString(1), rs.getString(2), rs.wasNull() ? null : b));
                }
            }
            return out;
        }
    }

    private static List<String> columns(Connection conn, String table) throws SQLException {
        List<String> out = new ArrayList<>();
        DatabaseMetaData md = conn.getMetaData();
        for (String name : List.of(table, table.toLowerCase(java.util.Locale.ROOT))) {
            try (ResultSet rs = md.getColumns(conn.getCatalog(), null, name, null)) {
                while (rs.next()) {
                    out.add(rs.getString("COLUMN_NAME"));
                }
            }
            if (!out.isEmpty()) {
                break;
            }
        }
        return out;
    }

    private static void loadDriver() {
        for (String name : List.of("com.mysql.cj.jdbc.Driver", "org.mariadb.jdbc.Driver")) {
            try {
                Class.forName(name);
                return;
            } catch (ClassNotFoundException ignored) {
                // 試下一個
            }
        }
    }
}
