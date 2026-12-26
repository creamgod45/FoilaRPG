package dev.foila.rpg.storage.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 驗證目前 schema（{@code current_schema()}）的實際結構符合最新版本：程式用到的每個欄位都存在、型別正確、
 * 該 NOT NULL 的是 NOT NULL；{@code ON CONFLICT} 與冪等寫入依賴的主鍵／唯一鍵也必須存在。
 * 多出來的欄位或索引不算錯誤。
 *
 * <p>版本表只記版本號，無法察覺「版本號對、內容不對」；這個檢查在啟動時把結構漂移擋下來，
 * 而不是等到執行期才默默寫入失敗。新增步驟改了結構時，要同步更新 {@link #EXPECTED}。
 */
public final class SchemaVerifier {

    /** 預期欄位：資料表 → 欄位 → (information_schema 的 data_type, 是否必須 NOT NULL)。 */
    record Col(String table, String column, String type, boolean notNull) {
    }

    static final List<Col> EXPECTED = List.of(
            new Col("foila_schema_version", "version", "integer", true),

            new Col("foila_player", "uuid", "uuid", true),
            new Col("foila_player", "name", "character varying", true),
            new Col("foila_player", "class_id", "character varying", false),
            new Col("foila_player", "level", "integer", true),
            new Col("foila_player", "xp", "bigint", true),
            new Col("foila_player", "skill_points", "integer", true),
            new Col("foila_player", "updated_at", "timestamp with time zone", true),
            new Col("foila_player", "attribute_points", "integer", true),
            new Col("foila_player", "attr_str", "integer", true),
            new Col("foila_player", "attr_vit", "integer", true),
            new Col("foila_player", "attr_agi", "integer", true),
            new Col("foila_player", "attr_dex", "integer", true),
            new Col("foila_player", "attr_int", "integer", true),
            new Col("foila_player", "attr_luk", "integer", true),
            new Col("foila_player", "revision", "bigint", true),
            new Col("foila_player", "skill_loadout", "character varying", true),
            new Col("foila_player", "skill_resets", "integer", true),
            new Col("foila_player", "prog_group", "character varying", true),

            new Col("foila_player_skill", "uuid", "uuid", true),
            new Col("foila_player_skill", "skill_id", "character varying", true),
            new Col("foila_player_skill", "prog_group", "character varying", true),

            new Col("foila_economy_account", "uuid", "uuid", true),
            new Col("foila_economy_account", "balance_cents", "bigint", true),
            new Col("foila_economy_account", "updated_at", "timestamp with time zone", true),
            new Col("foila_economy_account", "currency", "character varying", true),

            new Col("foila_economy_ledger", "id", "bigint", true),
            new Col("foila_economy_ledger", "tx_id", "uuid", true),
            new Col("foila_economy_ledger", "uuid", "uuid", true),
            new Col("foila_economy_ledger", "amount_cents", "bigint", true),
            new Col("foila_economy_ledger", "balance_after_cents", "bigint", true),
            new Col("foila_economy_ledger", "reason", "character varying", true),
            new Col("foila_economy_ledger", "source_plugin", "character varying", true),
            new Col("foila_economy_ledger", "created_at", "timestamp with time zone", true),
            new Col("foila_economy_ledger", "currency", "character varying", true),

            new Col("foila_world_inventory", "uuid", "uuid", true),
            new Col("foila_world_inventory", "group_id", "character varying", true),
            new Col("foila_world_inventory", "revision", "bigint", true),
            new Col("foila_world_inventory", "data", "bytea", true),
            new Col("foila_world_inventory", "updated_at", "timestamp with time zone", true),

            new Col("foila_bag", "bag_id", "uuid", true),
            new Col("foila_bag", "bag_type", "character varying", true),
            new Col("foila_bag", "created_by", "uuid", false),
            new Col("foila_bag", "revision", "bigint", true),
            new Col("foila_bag", "data", "bytea", false),
            new Col("foila_bag", "locked_by", "uuid", false),
            new Col("foila_bag", "locked_at", "timestamp with time zone", false),
            new Col("foila_bag", "last_opened_by", "uuid", false),
            new Col("foila_bag", "last_opened_at", "timestamp with time zone", false),
            new Col("foila_bag", "created_at", "timestamp with time zone", true),
            new Col("foila_bag", "updated_at", "timestamp with time zone", true),

            new Col("foila_guild", "id", "bigint", true),
            new Col("foila_guild", "name", "character varying", true),
            new Col("foila_guild", "name_key", "character varying", true),
            new Col("foila_guild", "tag", "character varying", true),
            new Col("foila_guild", "leader", "uuid", true),
            new Col("foila_guild", "level", "integer", true),
            new Col("foila_guild", "currency", "character varying", true),
            new Col("foila_guild", "funds_cents", "bigint", true),
            new Col("foila_guild", "created_at", "timestamp with time zone", true),
            new Col("foila_guild", "updated_at", "timestamp with time zone", true),

            new Col("foila_guild_member", "uuid", "uuid", true),
            new Col("foila_guild_member", "guild_id", "bigint", true),
            new Col("foila_guild_member", "name", "character varying", true),
            new Col("foila_guild_member", "rank", "character varying", true),
            new Col("foila_guild_member", "contribution", "bigint", true),
            new Col("foila_guild_member", "joined_at", "timestamp with time zone", true),

            new Col("foila_guild_rank_perm", "guild_id", "bigint", true),
            new Col("foila_guild_rank_perm", "rank", "character varying", true),
            new Col("foila_guild_rank_perm", "perms", "integer", true),

            new Col("foila_guild_ledger", "id", "bigint", true),
            new Col("foila_guild_ledger", "guild_id", "bigint", true),
            new Col("foila_guild_ledger", "actor", "uuid", false),
            new Col("foila_guild_ledger", "kind", "character varying", true),
            new Col("foila_guild_ledger", "amount_cents", "bigint", true),
            new Col("foila_guild_ledger", "balance_after_cents", "bigint", true),
            new Col("foila_guild_ledger", "note", "character varying", true),
            new Col("foila_guild_ledger", "created_at", "timestamp with time zone", true),

            new Col("foila_accessory", "uuid", "uuid", true),
            new Col("foila_accessory", "grp", "character varying", true),
            new Col("foila_accessory", "slot", "character varying", true),
            new Col("foila_accessory", "item", "bytea", true),
            new Col("foila_accessory", "updated_at", "timestamp with time zone", true),

            new Col("foila_material_storage", "uuid", "uuid", true),
            new Col("foila_material_storage", "grp", "character varying", true),
            new Col("foila_material_storage", "material", "character varying", true),
            new Col("foila_material_storage", "amount", "bigint", true),
            new Col("foila_material_storage", "updated_at", "timestamp with time zone", true),

            new Col("foila_material_log", "id", "bigint", true),
            new Col("foila_material_log", "uuid", "uuid", true),
            new Col("foila_material_log", "grp", "character varying", true),
            new Col("foila_material_log", "material", "character varying", true),
            new Col("foila_material_log", "delta", "bigint", true),
            new Col("foila_material_log", "reason", "character varying", true),
            new Col("foila_material_log", "created_at", "timestamp with time zone", true)
    );

    /** 必須存在的唯一鍵（主鍵或唯一約束／唯一索引，欄位集合完全相同即可）。 */
    static final Map<String, List<Set<String>>> UNIQUE_KEYS = Map.ofEntries(
            Map.entry("foila_schema_version", List.of(Set.of("version"))),
            Map.entry("foila_player", List.of(Set.of("uuid", "prog_group"))),
            Map.entry("foila_player_skill", List.of(Set.of("uuid", "prog_group", "skill_id"))),
            Map.entry("foila_economy_account", List.of(Set.of("uuid", "currency"))),
            Map.entry("foila_economy_ledger", List.of(Set.of("id"), Set.of("tx_id"))),
            Map.entry("foila_world_inventory", List.of(Set.of("uuid", "group_id"))),
            Map.entry("foila_bag", List.of(Set.of("bag_id"))),
            Map.entry("foila_guild", List.of(Set.of("id"), Set.of("name_key"))),
            Map.entry("foila_guild_member", List.of(Set.of("uuid"))),
            Map.entry("foila_guild_rank_perm", List.of(Set.of("guild_id", "rank"))),
            Map.entry("foila_accessory", List.of(Set.of("uuid", "grp", "slot"))),
            Map.entry("foila_material_storage", List.of(Set.of("uuid", "grp", "material"))),
            Map.entry("foila_material_log", List.of(Set.of("id")))
    );

    private static final String COLUMNS_SQL = """
            SELECT table_name, column_name, data_type, is_nullable
            FROM information_schema.columns
            WHERE table_schema = current_schema() AND table_name LIKE 'foila\\_%'""";

    /** 每個有效、非部分、非運算式的唯一索引一列，列出它的鍵欄位。 */
    private static final String UNIQUE_SQL = """
            SELECT t.relname, i.indexrelid, a.attname
            FROM pg_index i
            JOIN pg_class t ON t.oid = i.indrelid
            JOIN pg_namespace n ON n.oid = t.relnamespace
            CROSS JOIN LATERAL unnest(i.indkey::int2[]) WITH ORDINALITY AS k(attnum, ord)
            JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.attnum
            WHERE n.nspname = current_schema()
              AND t.relname LIKE 'foila\\_%'
              AND i.indisunique AND i.indisvalid AND i.indpred IS NULL AND i.indexprs IS NULL
              AND k.ord <= i.indnkeyatts""";

    private SchemaVerifier() {
    }

    /** 回傳所有問題；空清單代表結構正確。 */
    public static List<String> verify(Connection conn) throws SQLException {
        Map<String, Map<String, String[]>> actual = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(COLUMNS_SQL);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                actual.computeIfAbsent(rs.getString(1), k -> new HashMap<>())
                        .put(rs.getString(2), new String[]{rs.getString(3), rs.getString(4)});
            }
        }
        List<String> problems = new ArrayList<>();
        Set<String> missingTables = new HashSet<>();
        for (Col c : EXPECTED) {
            Map<String, String[]> cols = actual.get(c.table());
            if (cols == null) {
                if (missingTables.add(c.table())) {
                    problems.add("缺少資料表 " + c.table());
                }
                continue;
            }
            String[] info = cols.get(c.column());
            if (info == null) {
                problems.add("缺少欄位 " + c.table() + "." + c.column());
                continue;
            }
            if (!info[0].equals(c.type())) {
                problems.add(c.table() + "." + c.column() + " 的型別是 " + info[0] + "，應為 " + c.type());
            }
            if (c.notNull() && !"NO".equals(info[1])) {
                problems.add(c.table() + "." + c.column() + " 應為 NOT NULL");
            }
        }

        Map<String, Map<Long, Set<String>>> uniques = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(UNIQUE_SQL);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                uniques.computeIfAbsent(rs.getString(1), k -> new HashMap<>())
                        .computeIfAbsent(rs.getLong(2), k -> new HashSet<>())
                        .add(rs.getString(3));
            }
        }
        for (Map.Entry<String, List<Set<String>>> e : UNIQUE_KEYS.entrySet()) {
            if (missingTables.contains(e.getKey())) {
                continue;
            }
            var present = uniques.getOrDefault(e.getKey(), Map.of()).values();
            for (Set<String> key : e.getValue()) {
                if (!present.contains(key)) {
                    problems.add(e.getKey() + " 缺少 " + key + " 的唯一鍵");
                }
            }
        }
        return problems;
    }
}
