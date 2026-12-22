package dev.foila.rpg.inventory;

import dev.foila.rpg.storage.Database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code foila_world_inventory} 的讀寫（資料庫 v6）。SQL 只在 {@link Database} 的工作執行緒上執行。
 * 寫入以 revision 保護：只有比資料庫新的快照才會覆蓋，重複或較舊的寫入直接略過。
 */
public final class WorldInventoryRepository implements WorldInventoryStore {

    private static final String LOAD = "SELECT data FROM foila_world_inventory WHERE uuid = ? AND group_id = ?";
    private static final String SAVE = """
            INSERT INTO foila_world_inventory (uuid, group_id, revision, data, updated_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (uuid, group_id) DO UPDATE SET revision = EXCLUDED.revision, data = EXCLUDED.data,
                updated_at = EXCLUDED.updated_at
            WHERE foila_world_inventory.revision < EXCLUDED.revision""";

    private final Database db;

    public WorldInventoryRepository(Database db) {
        this.db = db;
    }

    @Override
    public CompletableFuture<Optional<byte[]>> load(UUID uuid, String group) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(LOAD)) {
                ps.setObject(1, uuid);
                ps.setString(2, group);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(rs.getBytes(1)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public CompletableFuture<Boolean> save(UUID uuid, String group, long revision, byte[] data) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(SAVE)) {
                ps.setObject(1, uuid);
                ps.setString(2, group);
                ps.setLong(3, revision);
                ps.setBytes(4, data);
                ps.setTimestamp(5, new Timestamp(System.currentTimeMillis()));
                return ps.executeUpdate() > 0;
            }
        });
    }
}
