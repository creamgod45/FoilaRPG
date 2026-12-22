package dev.foila.rpg.bag;

import dev.foila.rpg.storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** {@code foila_bag} 的讀寫與鎖（資料庫 v6）。SQL 只在 {@link Database} 的工作執行緒上執行。 */
public final class BagRepository implements BagStore {

    private final Database db;

    public BagRepository(Database db) {
        this.db = db;
    }

    @Override
    public CompletableFuture<Optional<Info>> find(UUID bagId) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT bag_id, bag_type, created_by, last_opened_by, locked_by, revision, updated_at, data
                    FROM foila_bag WHERE bag_id = ?""")) {
                ps.setObject(1, bagId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(info(rs, true)) : Optional.empty();
                }
            }
        });
    }

    @Override
    public CompletableFuture<List<UUID>> findByPrefix(String prefix) {
        return db.run(conn -> {
            List<UUID> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT bag_id FROM foila_bag WHERE bag_id::text LIKE ? ORDER BY bag_id LIMIT 10")) {
                ps.setString(1, prefix.toLowerCase(java.util.Locale.ROOT).replaceAll("[^0-9a-f-]", "") + "%");
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getObject(1, UUID.class));
                    }
                }
            }
            return out;
        });
    }

    @Override
    public CompletableFuture<List<Info>> listFor(UUID player, int limit) {
        return db.run(conn -> {
            List<Info> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT bag_id, bag_type, created_by, last_opened_by, locked_by, revision, updated_at
                    FROM foila_bag WHERE created_by = ? OR last_opened_by = ?
                    ORDER BY updated_at DESC LIMIT ?""")) {
                ps.setObject(1, player);
                ps.setObject(2, player);
                ps.setInt(3, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(info(rs, false));
                    }
                }
            }
            return out;
        });
    }

    private static Info info(ResultSet rs, boolean withData) throws SQLException {
        Timestamp updated = rs.getTimestamp(7);
        return new Info(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getLong(6),
                updated == null ? null : updated.toInstant(),
                withData ? Optional.ofNullable(rs.getBytes(8)) : Optional.empty());
    }

    @Override
    public CompletableFuture<Void> create(UUID bagId, String type, UUID creator) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO foila_bag (bag_id, bag_type, created_by) VALUES (?, ?, ?) ON CONFLICT (bag_id) DO NOTHING")) {
                ps.setObject(1, bagId);
                ps.setString(2, type);
                ps.setObject(3, creator);
                ps.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Acquired> acquire(UUID bagId, String type, UUID player) {
        return db.run(conn -> inTx(conn, () -> {
            if (type != null) {
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO foila_bag (bag_id, bag_type) VALUES (?, ?) ON CONFLICT (bag_id) DO NOTHING")) {
                    ins.setObject(1, bagId);
                    ins.setString(2, type);
                    ins.executeUpdate();
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE foila_bag SET locked_by = ?, locked_at = now(),
                        last_opened_by = COALESCE(CAST(? AS uuid), last_opened_by),
                        last_opened_at = CASE WHEN ? THEN now() ELSE last_opened_at END
                    WHERE bag_id = ? AND (locked_by IS NULL OR locked_by = ?)
                    RETURNING bag_type, revision, data""")) {
                // 管理員（type 為 null）打開時不改「最後打開的玩家」，查詢時才找得到原本的主人
                ps.setObject(1, player);
                if (type == null) {
                    ps.setNull(2, java.sql.Types.OTHER);
                } else {
                    ps.setObject(2, player);
                }
                ps.setBoolean(3, type != null);
                ps.setObject(4, bagId);
                ps.setObject(5, player);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return new Acquired(true, player, rs.getString(1), rs.getLong(2),
                                Optional.ofNullable(rs.getBytes(3)));
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT locked_by, bag_type, revision FROM foila_bag WHERE bag_id = ?")) {
                ps.setObject(1, bagId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new Acquired(false, null, null, 0, Optional.empty()); // 不存在（type 為 null 時）
                    }
                    return new Acquired(false, rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3),
                            Optional.empty());
                }
            }
        }));
    }

    @Override
    public CompletableFuture<Boolean> save(UUID bagId, long revision, byte[] data, UUID player, boolean release) {
        return db.run(conn -> inTx(conn, () -> {
            int written;
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE foila_bag SET revision = ?, data = ?, updated_at = now()
                    WHERE bag_id = ? AND revision < ? AND (locked_by IS NULL OR locked_by = ?)""")) {
                ps.setLong(1, revision);
                ps.setBytes(2, data);
                ps.setObject(3, bagId);
                ps.setLong(4, revision);
                ps.setObject(5, player);
                written = ps.executeUpdate();
            }
            if (release) {
                unlock(conn, bagId, player);
            }
            return written > 0;
        }));
    }

    @Override
    public CompletableFuture<Void> release(UUID bagId, UUID player) {
        return db.run(conn -> {
            unlock(conn, bagId, player);
            return null;
        });
    }

    @Override
    public CompletableFuture<Integer> releaseAll(UUID player) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE foila_bag SET locked_by = NULL, locked_at = NULL WHERE locked_by = ?")) {
                ps.setObject(1, player);
                return ps.executeUpdate();
            }
        });
    }

    @Override
    public CompletableFuture<Optional<UUID>> forceUnlock(UUID bagId) {
        return db.run(conn -> inTx(conn, () -> {
            UUID holder = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT locked_by FROM foila_bag WHERE bag_id = ? FOR UPDATE")) {
                ps.setObject(1, bagId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        holder = rs.getObject(1, UUID.class);
                    }
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE foila_bag SET locked_by = NULL, locked_at = NULL WHERE bag_id = ?")) {
                ps.setObject(1, bagId);
                ps.executeUpdate();
            }
            return Optional.ofNullable(holder);
        }));
    }

    @Override
    public CompletableFuture<Reissued> reissue(UUID oldId, UUID newId) {
        return db.run(conn -> inTx(conn, () -> {
            String type;
            byte[] data;
            UUID lockedBy;
            UUID createdBy;
            UUID lastOpenedBy;
            long revision;
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT bag_type, data, locked_by, created_by, last_opened_by, revision
                    FROM foila_bag WHERE bag_id = ? FOR UPDATE""")) {
                ps.setObject(1, oldId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return new Reissued(false, "沒有這個提袋", null, Optional.empty());
                    }
                    type = rs.getString(1);
                    data = rs.getBytes(2);
                    lockedBy = rs.getObject(3, UUID.class);
                    createdBy = rs.getObject(4, UUID.class);
                    lastOpenedBy = rs.getObject(5, UUID.class);
                    revision = rs.getLong(6);
                }
            }
            if (RETIRED.equals(type)) {
                return new Reissued(false, "這個提袋已作廢過", type, Optional.empty());
            }
            if (lockedBy != null) {
                return new Reissued(false, "提袋正在被使用或有未寫完的內容（" + lockedBy + "）", type, Optional.empty());
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO foila_bag (bag_id, bag_type, created_by, last_opened_by, revision, data)
                    VALUES (?, ?, ?, ?, ?, ?)""")) {
                ps.setObject(1, newId);
                ps.setString(2, type);
                ps.setObject(3, createdBy);
                ps.setObject(4, lastOpenedBy);
                ps.setLong(5, revision);
                ps.setBytes(6, data);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE foila_bag SET bag_type = ?, data = NULL, revision = ?, updated_at = now()
                    WHERE bag_id = ?""")) {
                ps.setString(1, RETIRED);
                ps.setLong(2, Long.MAX_VALUE);
                ps.setObject(3, oldId);
                ps.executeUpdate();
            }
            return new Reissued(true, null, type, Optional.ofNullable(data));
        }));
    }

    private static void unlock(Connection conn, UUID bagId, UUID player) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE foila_bag SET locked_by = NULL, locked_at = NULL WHERE bag_id = ? AND locked_by = ?")) {
            ps.setObject(1, bagId);
            ps.setObject(2, player);
            ps.executeUpdate();
        }
    }

    @FunctionalInterface
    private interface TxWork<T> {
        T run() throws SQLException;
    }

    private static <T> T inTx(Connection conn, TxWork<T> work) throws SQLException {
        boolean old = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            T result = work.run();
            conn.commit();
            return result;
        } catch (SQLException | RuntimeException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(old);
        }
    }
}
