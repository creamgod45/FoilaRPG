package dev.foila.rpg.accessory;

import dev.foila.rpg.storage.Database;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 飾品欄的資料表（v10）：{@code foila_accessory} 每位玩家、每個進度群組、每個飾品欄一列，item 是
 * Paper 的 {@code ItemStack#serializeAsBytes}。存檔時整組換掉（同一個交易）。
 */
public final class AccessoryRepository {

    private final Database db;

    public AccessoryRepository(Database db) {
        this.db = db;
    }

    public CompletableFuture<Map<String, byte[]>> load(UUID uuid, String grp) {
        return db.run(c -> {
            Map<String, byte[]> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT slot, item FROM foila_accessory WHERE uuid = ? AND grp = ?")) {
                ps.setObject(1, uuid);
                ps.setString(2, grp);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString(1), rs.getBytes(2));
                    }
                }
            }
            return out;
        });
    }

    public CompletableFuture<Void> save(UUID uuid, String grp, Map<String, byte[]> slots) {
        return db.run(c -> {
            boolean old = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                try (PreparedStatement del = c.prepareStatement("DELETE FROM foila_accessory WHERE uuid = ? AND grp = ?")) {
                    del.setObject(1, uuid);
                    del.setString(2, grp);
                    del.executeUpdate();
                }
                try (PreparedStatement ins = c.prepareStatement(
                        "INSERT INTO foila_accessory (uuid, grp, slot, item, updated_at) VALUES (?, ?, ?, ?, now())")) {
                    for (Map.Entry<String, byte[]> e : slots.entrySet()) {
                        ins.setObject(1, uuid);
                        ins.setString(2, grp);
                        ins.setString(3, e.getKey());
                        ins.setBytes(4, e.getValue());
                        ins.addBatch();
                    }
                    if (!slots.isEmpty()) {
                        ins.executeBatch();
                    }
                }
                c.commit();
                return null;
            } catch (java.sql.SQLException | RuntimeException ex) {
                c.rollback();
                throw ex;
            } finally {
                c.setAutoCommit(old);
            }
        });
    }
}
