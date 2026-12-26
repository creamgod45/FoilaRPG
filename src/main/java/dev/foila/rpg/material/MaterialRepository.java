package dev.foila.rpg.material;

import dev.foila.rpg.storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 素材倉庫的資料表（v10）：{@code foila_material_storage} 每位玩家、每個進度群組、每種素材一列，只記數量；
 * 每次增減都在同一個交易裡寫一筆 {@code foila_material_log}（查問題、查複製用，不會自動刪除）。
 * 扣素材一律用「數量夠才扣」的條件式 UPDATE，不會扣成負數；多種素材一起扣時有一種不夠就整筆取消。
 */
public final class MaterialRepository {

    private static final String LOAD = "SELECT material, amount FROM foila_material_storage"
            + " WHERE uuid = ? AND grp = ? AND amount > 0";
    private static final String ADD = """
            INSERT INTO foila_material_storage (uuid, grp, material, amount, updated_at) VALUES (?, ?, ?, ?, now())
            ON CONFLICT (uuid, grp, material)
            DO UPDATE SET amount = foila_material_storage.amount + EXCLUDED.amount, updated_at = now()
            RETURNING amount""";
    private static final String TAKE = "UPDATE foila_material_storage SET amount = amount - ?, updated_at = now()"
            + " WHERE uuid = ? AND grp = ? AND material = ? AND amount >= ? RETURNING amount";
    private static final String LOG = "INSERT INTO foila_material_log (uuid, grp, material, delta, reason)"
            + " VALUES (?, ?, ?, ?, ?)";

    private final Database db;

    public MaterialRepository(Database db) {
        this.db = db;
    }

    /** 玩家在這個群組的所有素材（數量 &gt; 0）。 */
    public CompletableFuture<Map<String, Long>> load(UUID uuid, String grp) {
        return db.run(c -> {
            Map<String, Long> out = new LinkedHashMap<>();
            try (PreparedStatement ps = c.prepareStatement(LOAD)) {
                ps.setObject(1, uuid);
                ps.setString(2, grp);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString(1), rs.getLong(2));
                    }
                }
            }
            return out;
        });
    }

    /** 存入（數量都要 &gt; 0）；回傳每種素材存入後的數量。 */
    public CompletableFuture<Map<String, Long>> add(UUID uuid, String grp, Map<String, Long> amounts, String reason) {
        return db.run(c -> tx(c, () -> {
            Map<String, Long> out = new LinkedHashMap<>();
            for (Map.Entry<String, Long> e : amounts.entrySet()) {
                if (e.getValue() <= 0) {
                    continue;
                }
                try (PreparedStatement ps = c.prepareStatement(ADD)) {
                    ps.setObject(1, uuid);
                    ps.setString(2, grp);
                    ps.setString(3, e.getKey());
                    ps.setLong(4, e.getValue());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        out.put(e.getKey(), rs.getLong(1));
                    }
                }
                log(c, uuid, grp, e.getKey(), e.getValue(), reason);
            }
            return out;
        }));
    }

    /**
     * 扣素材（全部夠才扣，有一種不夠就整筆取消）；成功時回傳每種素材扣完的數量，不夠時 empty。
     */
    public CompletableFuture<Optional<Map<String, Long>>> take(UUID uuid, String grp, Map<String, Long> amounts,
                                                                String reason) {
        return db.run(c -> tx(c, () -> {
            Map<String, Long> out = new LinkedHashMap<>();
            for (Map.Entry<String, Long> e : amounts.entrySet()) {
                if (e.getValue() <= 0) {
                    continue;
                }
                try (PreparedStatement ps = c.prepareStatement(TAKE)) {
                    ps.setLong(1, e.getValue());
                    ps.setObject(2, uuid);
                    ps.setString(3, grp);
                    ps.setString(4, e.getKey());
                    ps.setLong(5, e.getValue());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new Insufficient();
                        }
                        out.put(e.getKey(), rs.getLong(1));
                    }
                }
                log(c, uuid, grp, e.getKey(), -e.getValue(), reason);
            }
            return Optional.of(out);
        })).exceptionally(ex -> {
            Throwable t = ex instanceof java.util.concurrent.CompletionException && ex.getCause() != null ? ex.getCause() : ex;
            if (t instanceof Insufficient || t.getCause() instanceof Insufficient) {
                return Optional.empty();
            }
            throw t instanceof RuntimeException r ? r : new java.util.concurrent.CompletionException(t);
        });
    }

    private static void log(Connection c, UUID uuid, String grp, String material, long delta, String reason)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(LOG)) {
            ps.setObject(1, uuid);
            ps.setString(2, grp);
            ps.setString(3, material);
            ps.setLong(4, delta);
            ps.setString(5, reason.length() > 64 ? reason.substring(0, 64) : reason);
            ps.executeUpdate();
        }
    }

    /** 數量不夠：讓交易回滾的內部訊號。 */
    private static final class Insufficient extends RuntimeException {
        Insufficient() {
            super("素材不夠", null, false, false);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T get() throws SQLException;
    }

    private static <T> T tx(Connection c, SqlWork<T> work) throws SQLException {
        boolean old = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            T r = work.get();
            c.commit();
            return r;
        } catch (SQLException | RuntimeException ex) {
            c.rollback();
            throw ex;
        } finally {
            c.setAutoCommit(old);
        }
    }
}
