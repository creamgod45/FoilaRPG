package dev.foila.rpg.economy;

import dev.foila.rpg.storage.Database;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 以 PostgreSQL 實作 {@link EconomyStore}。所有 SQL 都在 {@link Database} 的工作執行緒上執行，全部使用 PreparedStatement。 */
public final class EconomyRepository implements EconomyStore {

    private static final String SELECT_BALANCE =
            "SELECT balance_cents FROM foila_economy_account WHERE uuid = ?";

    private static final String SELECT_BALANCE_FOR_UPDATE = SELECT_BALANCE + " FOR UPDATE";

    private static final String SELECT_EXISTING_TX =
            "SELECT tx_id FROM foila_economy_ledger WHERE tx_id = ANY (?)";

    private static final String UPSERT_BALANCE = """
            INSERT INTO foila_economy_account (uuid, balance_cents, updated_at) VALUES (?, ?, now())
            ON CONFLICT (uuid) DO UPDATE SET balance_cents = EXCLUDED.balance_cents, updated_at = EXCLUDED.updated_at""";

    private static final String INSERT_LEDGER = """
            INSERT INTO foila_economy_ledger
                (tx_id, uuid, amount_cents, balance_after_cents, reason, source_plugin, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)""";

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

    /**
     * 在一個交易內寫入一批紀錄並更新餘額快照，可安全重試：
     * <ol>
     *   <li>鎖定該玩家的餘額列（{@code FOR UPDATE}）。</li>
     *   <li>查出這批中已寫入的 txId。已寫入的必須是這批的前綴（先前「已提交但回應遺失」的那一批），
     *       否則視為衝突。全部已寫入時只確認餘額一致就結束。</li>
     *   <li>連續性檢查：資料庫餘額（沒有列時為 0）必須等於第一筆尚未寫入的紀錄之前的餘額，
     *       否則拋出 {@link LedgerConflictException}，整批回滾，不覆寫任何資料。</li>
     *   <li>插入其餘紀錄，並把餘額更新為最後一筆的 balanceAfter。</li>
     * </ol>
     */
    static void persistBlocking(Connection conn, UUID player, List<LedgerEntry> entries) throws SQLException {
        if (entries.isEmpty()) {
            return;
        }
        checkChain(player, entries);
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            Long current = null;
            try (PreparedStatement ps = conn.prepareStatement(SELECT_BALANCE_FOR_UPDATE)) {
                ps.setObject(1, player);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        current = rs.getLong(1);
                    }
                }
            }

            Set<UUID> existing = new HashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(SELECT_EXISTING_TX)) {
                Array ids = conn.createArrayOf("uuid", entries.stream().map(LedgerEntry::txId).toArray());
                ps.setArray(1, ids);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        existing.add(rs.getObject(1, UUID.class));
                    }
                }
            }
            int written = 0;
            while (written < entries.size() && existing.contains(entries.get(written).txId())) {
                written++;
            }
            if (written != existing.size()) {
                throw new LedgerConflictException("玩家 " + player + " 的這批交易中，已寫入的紀錄不是連續的前綴");
            }

            long actual = current == null ? 0L : current;
            if (written == entries.size()) {
                long last = entries.get(entries.size() - 1).balanceAfterCents();
                if (actual != last) {
                    throw new LedgerConflictException("玩家 " + player + " 的交易已全部寫入，但資料庫餘額 "
                            + actual + " 不等於帳本餘額 " + last);
                }
                conn.commit();
                return;
            }
            long expected = written == 0
                    ? entries.get(0).balanceAfterCents() - entries.get(0).amountCents()
                    : entries.get(written - 1).balanceAfterCents();
            if (actual != expected) {
                throw new LedgerConflictException("玩家 " + player + " 的資料庫餘額 " + actual
                        + " 與帳本預期的 " + expected + " 不連續，已拒絕寫入（請檢查是否有其他來源修改了餘額）");
            }

            try (PreparedStatement ps = conn.prepareStatement(INSERT_LEDGER)) {
                for (LedgerEntry e : entries.subList(written, entries.size())) {
                    ps.setObject(1, e.txId());
                    ps.setObject(2, e.player());
                    ps.setLong(3, e.amountCents());
                    ps.setLong(4, e.balanceAfterCents());
                    ps.setString(5, e.reason());
                    ps.setString(6, e.sourcePlugin());
                    ps.setTimestamp(7, Timestamp.from(e.createdAt()));
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_BALANCE)) {
                ps.setObject(1, player);
                ps.setLong(2, entries.get(entries.size() - 1).balanceAfterCents());
                ps.executeUpdate();
            }
            conn.commit();
        } catch (SQLException | RuntimeException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    /** 批次本身的一致性：同一玩家，且每筆的 balanceAfter = 前一筆的 balanceAfter + amount。 */
    private static void checkChain(UUID player, List<LedgerEntry> entries) throws LedgerConflictException {
        for (int i = 0; i < entries.size(); i++) {
            LedgerEntry e = entries.get(i);
            if (!e.player().equals(player)) {
                throw new LedgerConflictException("批次中混入其他玩家的紀錄：" + e.player());
            }
            if (i > 0 && entries.get(i - 1).balanceAfterCents() + e.amountCents() != e.balanceAfterCents()) {
                throw new LedgerConflictException("玩家 " + player + " 的批次紀錄本身不連續（第 " + i + " 筆）");
            }
        }
    }
}
