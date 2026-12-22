package dev.foila.rpg.economy.cmi;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.regex.Pattern;

/**
 * config.yml 的 {@code economy.cmi-import}：一次性把 CMI 的玩家餘額搬進 FoilaRPG。
 *
 * <p>連線資訊預設從 CMI 自己的資料庫設定檔讀（{@code cmi-database-file}，讀 {@code mysql.hostname}、
 * {@code mysql.database}、{@code mysql.username}、{@code mysql.password}、{@code mysql.tablePrefix}）；
 * 這幾個鍵名是依 CMI 的公開說明推定的，讀不到時改填 {@code jdbc-url}、{@code username}、{@code password}
 * （密碼留空時讀環境變數 {@code FOILA_CMI_DB_PASSWORD}）。
 *
 * <p>CMI 的使用者資料表預設是 {@code CMI_users}，欄位 {@code player_uuid}（text）、{@code username}（text）、
 * {@code Balance}（double）。實際名稱不同時可以在這裡改；dry run 會列出資料表實際的欄位。
 *
 * @param cmiDatabaseFile CMI 資料庫設定檔（相對於伺服器根目錄）
 * @param jdbcUrl         直接指定的 JDBC 網址（空 = 用 CMI 設定檔組出來）
 * @param username        帳號（空 = 用 CMI 設定檔）
 * @param password        密碼（空 = 環境變數 FOILA_CMI_DB_PASSWORD，再不然用 CMI 設定檔）
 * @param table           資料表（空 = CMI 設定檔的 tablePrefix + users）
 * @param uuidColumn      玩家 UUID 欄位
 * @param nameColumn      玩家名稱欄位（只用來顯示）
 * @param balanceColumn   餘額欄位
 * @param targetCurrency  匯入到哪種貨幣
 */
public record CmiImportSettings(
        String cmiDatabaseFile,
        String jdbcUrl,
        String username,
        String password,
        String table,
        String uuidColumn,
        String nameColumn,
        String balanceColumn,
        String targetCurrency
) {

    /** 資料表與欄位名稱會直接放進 SQL，只接受英數與底線。 */
    public static final Pattern IDENT = Pattern.compile("[A-Za-z0-9_]{1,64}");

    public static final CmiImportSettings DEFAULTS = new CmiImportSettings("plugins/CMI/dataBaseInfo.yml", "", "", "",
            "", "player_uuid", "username", "Balance", "rpg");

    public static CmiImportSettings load(ConfigurationSection c, List<String> problems) {
        if (c == null) {
            return DEFAULTS;
        }
        CmiImportSettings s = new CmiImportSettings(
                c.getString("cmi-database-file", DEFAULTS.cmiDatabaseFile()).trim(),
                c.getString("jdbc-url", "").trim(),
                c.getString("username", "").trim(),
                c.getString("password", ""),
                c.getString("table", "").trim(),
                c.getString("uuid-column", DEFAULTS.uuidColumn()).trim(),
                c.getString("name-column", DEFAULTS.nameColumn()).trim(),
                c.getString("balance-column", DEFAULTS.balanceColumn()).trim(),
                c.getString("target-currency", DEFAULTS.targetCurrency()).trim());
        if (!s.table().isEmpty() && !IDENT.matcher(s.table()).matches()) {
            problems.add("economy.cmi-import.table 只能用英數與底線：" + s.table());
        }
        for (String[] col : new String[][]{{"uuid-column", s.uuidColumn()}, {"name-column", s.nameColumn()},
                {"balance-column", s.balanceColumn()}}) {
            if (!IDENT.matcher(col[1]).matches()) {
                problems.add("economy.cmi-import." + col[0] + " 只能用英數與底線：" + col[1]);
            }
        }
        if (!s.jdbcUrl().isEmpty() && !s.jdbcUrl().startsWith("jdbc:")) {
            problems.add("economy.cmi-import.jdbc-url 必須以 jdbc: 開頭");
        }
        return s;
    }
}
