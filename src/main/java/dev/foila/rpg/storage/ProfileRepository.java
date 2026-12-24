package dev.foila.rpg.storage;

import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 玩家資料的讀寫。SQL 只在 {@link Database} 的專用執行緒上執行。
 *
 * <p>存檔以 revision 保護：只有快照的 revision 大於資料庫中的值才會更新，
 * 舊快照晚到時整筆略過（技能表也不動）。同一玩家的讀寫順序由呼叫端以
 * {@link KeyedSequencer} 保證。
 */
public final class ProfileRepository implements ProfileStore {

    /** 基礎屬性對應的欄位名（attr_ 前綴，避開保留字）。 */
    private static final Map<PrimaryAttribute, String> COLUMN = new EnumMap<>(PrimaryAttribute.class);

    static {
        for (PrimaryAttribute a : PrimaryAttribute.values()) {
            COLUMN.put(a, "attr_" + a.key());
        }
    }

    private final Database db;

    public ProfileRepository(Database db) {
        this.db = db;
    }

    /** 讀取玩家；資料不存在時回傳新的初始狀態（首次存檔時才建立列）。 */
    @Override
    public CompletableFuture<PlayerProfile.Snapshot> load(UUID uuid, String name) {
        return db.run(conn -> loadBlocking(conn, uuid, name));
    }

    /** 以 upsert 寫入玩家與其技能（同一交易）；revision 不比資料庫新時略過並回傳 false。 */
    @Override
    public CompletableFuture<Boolean> save(PlayerProfile.Snapshot s) {
        return db.run(conn -> saveBlocking(conn, s));
    }

    private static PlayerProfile.Snapshot loadBlocking(Connection conn, UUID uuid, String name) throws SQLException {
        String classId = null;
        int level = 1;
        long xp = 0;
        int skillPoints = 0;
        int attributePoints = 0;
        long revision = 0;
        java.util.List<String> loadout = java.util.List.of();
        int resets = 0;
        Map<PrimaryAttribute, Integer> allocated = new EnumMap<>(PrimaryAttribute.class);
        boolean found = false;

        String sql = "SELECT name, class_id, level, xp, skill_points, attribute_points, revision, skill_loadout, skill_resets, "
                + String.join(", ", COLUMN.values()) + " FROM foila_player WHERE uuid = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setObject(1, uuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    found = true;
                    name = rs.getString("name");
                    classId = rs.getString("class_id");
                    level = rs.getInt("level");
                    xp = rs.getLong("xp");
                    skillPoints = rs.getInt("skill_points");
                    attributePoints = rs.getInt("attribute_points");
                    revision = rs.getLong("revision");
                    loadout = decodeLoadout(rs.getString("skill_loadout"));
                    resets = rs.getInt("skill_resets");
                    for (PrimaryAttribute a : PrimaryAttribute.values()) {
                        allocated.put(a, rs.getInt(COLUMN.get(a)));
                    }
                }
            }
        }
        Set<String> unlocked = new HashSet<>();
        if (found) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT skill_id FROM foila_player_skill WHERE uuid = ?")) {
                ps.setObject(1, uuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        unlocked.add(rs.getString(1));
                    }
                }
            }
        }
        return new PlayerProfile.Snapshot(uuid, name, classId, level, xp, skillPoints,
                attributePoints, allocated, unlocked, revision, loadout, resets);
    }

    /** 技能列以逗號分隔存放，空格是空字串（例如 "slash,,whirlwind,"）。 */
    static String encodeLoadout(java.util.List<String> loadout) {
        return String.join(",", loadout);
    }

    static java.util.List<String> decodeLoadout(String raw) {
        if (raw == null || raw.isEmpty()) {
            return java.util.List.of();
        }
        return java.util.Arrays.asList(raw.split(",", -1));
    }

    static boolean saveBlocking(Connection conn, PlayerProfile.Snapshot s) throws SQLException {
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            String cols = String.join(", ", COLUMN.values());
            String placeholders = String.join(", ", java.util.Collections.nCopies(COLUMN.size(), "?"));
            String updates = String.join(", ", COLUMN.values().stream().map(c -> c + " = EXCLUDED." + c).toList());
            String sql = "INSERT INTO foila_player (uuid, name, class_id, level, xp, skill_points, attribute_points, "
                    + cols + ", revision, updated_at, skill_loadout, skill_resets) VALUES (?, ?, ?, ?, ?, ?, ?, "
                    + placeholders + ", ?, ?, ?, ?)"
                    + " ON CONFLICT (uuid) DO UPDATE SET name = EXCLUDED.name, class_id = EXCLUDED.class_id,"
                    + " level = EXCLUDED.level, xp = EXCLUDED.xp, skill_points = EXCLUDED.skill_points,"
                    + " attribute_points = EXCLUDED.attribute_points, " + updates + ", revision = EXCLUDED.revision,"
                    + " updated_at = EXCLUDED.updated_at, skill_loadout = EXCLUDED.skill_loadout,"
                    + " skill_resets = EXCLUDED.skill_resets"
                    + " WHERE foila_player.revision < EXCLUDED.revision";
            int changed;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                int i = 1;
                ps.setObject(i++, s.uuid());
                ps.setString(i++, s.name());
                ps.setString(i++, s.classId());
                ps.setInt(i++, s.level());
                ps.setLong(i++, s.xp());
                ps.setInt(i++, s.skillPoints());
                ps.setInt(i++, s.attributePoints());
                for (PrimaryAttribute a : PrimaryAttribute.values()) {
                    ps.setInt(i++, s.allocated().getOrDefault(a, 0));
                }
                ps.setLong(i++, s.revision());
                ps.setTimestamp(i++, new Timestamp(System.currentTimeMillis()));
                ps.setString(i++, encodeLoadout(s.loadout()));
                ps.setInt(i, s.skillResets());
                changed = ps.executeUpdate();
            }
            if (changed == 0) {
                // 資料庫中已有相同或更新的版本：不覆寫，技能表也不動
                conn.commit();
                return false;
            }
            try (PreparedStatement del = conn.prepareStatement("DELETE FROM foila_player_skill WHERE uuid = ?")) {
                del.setObject(1, s.uuid());
                del.executeUpdate();
            }
            if (!s.unlocked().isEmpty()) {
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO foila_player_skill (uuid, skill_id) VALUES (?, ?)")) {
                    for (String skill : s.unlocked()) {
                        ins.setObject(1, s.uuid());
                        ins.setString(2, skill);
                        ins.addBatch();
                    }
                    ins.executeBatch();
                }
            }
            conn.commit();
            return true;
        } catch (SQLException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }
}
