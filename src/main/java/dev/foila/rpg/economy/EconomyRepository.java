package dev.foila.rpg.economy;

import dev.foila.rpg.storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 以 PostgreSQL 實作 {@link EconomyStore}。所有 SQL 都在 {@link Database} 的工作執行緒上執行。 */
public final class EconomyRepository implements EconomyStore {

    private static final String SELECT_BALANCE =
            "SELECT balance_cents FROM foila_economy_account WHERE uuid = ?";

    private static final String UPSERT_BALANCE = """
            INSERT INTO foila_economy_account (uuid, balance_cents, updated_at) VALUES (?, ?, now())
            ON CONFLICT (uuid) DO UPDATE SET balance_cents = EXCLUDED.balance_cents, updated_at = EXCLUDED.updated_at""";

    private static final String INSERT_LEDGER = """
            INSERT INTO foila_economy_ledger
                (uuid, amount_cents, balance_after_cents, reason, source_plugin, created_at)
            VALUES (?, ?, ?, ?, ?, ?)""";

    private final Database db;

    public EconomyRepository(Database db) {
        this.db = db;
    }

    @Override
    public CompletableFuture<OptionalLong> loadBalance(UUID player) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(SELECT_BALANCE)) {
                ps.setObject(1, player);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
                }
            }
        });
    }

    @Override
    public CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries) {
        return db.run(conn -> {
            persistBlocking(conn, player, entries);
            return null;
        });
    }

    private static void persistBlocking(Connection conn, UUID player, List<LedgerEntry> entries) throws SQLException {
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            long finalBalance = entries.get(entries.size() - 1).balanceAfterCents();
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_BALANCE)) {
                ps.setObject(1, player);
                ps.setLong(2, finalBalance);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(INSERT_LEDGER)) {
                for (LedgerEntry e : entries) {
                    ps.setObject(1, e.player());
                    ps.setLong(2, e.amountCents());
                    ps.setLong(3, e.balanceAfterCents());
                    ps.setString(4, e.reason());
                    ps.setString(5, e.sourcePlugin());
                    ps.setTimestamp(6, Timestamp.from(e.createdAt()));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            conn.commit();
        } catch (SQLException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }
}
