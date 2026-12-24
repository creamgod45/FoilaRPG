package dev.foila.rpg.economy;

import dev.foila.rpg.storage.Database;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 以 PostgreSQL 實作 {@link EconomyStore}。所有 SQL 都在 {@link Database} 的工作執行緒上執行，全部使用 PreparedStatement。 */
public final class EconomyRepository implements EconomyStore {

    private static final String SELECT_BALANCE =
            "SELECT balance_cents FROM foila_economy_account WHERE uuid = ? AND currency = ?";

    private static final String SELECT_BALANCES =
            "SELECT currency, balance_cents FROM foila_economy_account WHERE uuid = ?";

    /** 鎖定玩家所有貨幣的餘額列（依貨幣排序，固定加鎖順序）。 */
    private static final String SELECT_BALANCES_FOR_UPDATE = SELECT_BALANCES + " ORDER BY currency FOR UPDATE";

    private static final String SELECT_EXISTING_TX =
            "SELECT tx_id FROM foila_economy_ledger WHERE tx_id = ANY (?)";

    private static final String UPSERT_BALANCE = """
            INSERT INTO foila_economy_account (uuid, currency, balance_cents, updated_at) VALUES (?, ?, ?, now())
            ON CONFLICT (uuid, currency) DO UPDATE SET balance_cents = EXCLUDED.balance_cents, updated_at = EXCLUDED.updated_at""";

    private static final String INSERT_LEDGER = """
            INSERT INTO foila_economy_ledger
                (tx_id, uuid, currency, amount_cents, balance_after_cents, reason, source_plugin, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)""";

    private final Database db;

    public EconomyRepository(Database db) {
        this.db = db;
    }

    @Override
    public CompletableFuture<OptionalLong> loadBalance(UUID player) {
        return loadBalance(player, CurrencyDef.LEGACY);
    }

    /** 指定貨幣的餘額快照；沒有帳戶時為 empty。 */
    public CompletableFuture<OptionalLong> loadBalance(UUID player, String currency) {
        return db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(SELECT_BALANCE)) {
                ps.setObject(1, player);
                ps.setString(2, currency);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? OptionalLong.of(rs.getLong(1)) : OptionalLong.empty();
                }
            }
        });
    }

    @Override
    public CompletableFuture<Map<String, Long>> loadBalances(UUID player) {
        return db.run(conn -> {
            Map<String, Long> out = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(SELECT_BALANCES)) {
                ps.setObject(1, player);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString(1), rs.getLong(2));
                    }
                }
            }
            return out;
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
     *   <li>鎖定該玩家所有貨幣的餘額列（{@code FOR UPDATE}）。</li>
     *   <li>查出這批中已寫入的 txId。已寫入的必須是這批的前綴（先前「已提交但回應遺失」的那一批），
     *       否則視為衝突。全部已寫入時只確認每種貨幣的餘額一致就結束。</li>
     *   <li>連續性檢查（每種貨幣各自檢查）：資料庫餘額（沒有列時為 0）必須等於該貨幣第一筆尚未寫入的紀錄之前的餘額，
     *       否則拋出 {@link LedgerConflictException}，整批回滾，不覆寫任何資料。</li>
     *   <li>插入其餘紀錄，並把每種貨幣的餘額更新為該貨幣最後一筆的 balanceAfter。</li>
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
            Map<String, Long> current = lockBalances(conn, player);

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

            // 每種貨幣：已寫入部分最後的餘額、未寫入部分第一筆之前的餘額、整批最後的餘額
            Map<String, Long> lastWritten = new LinkedHashMap<>();
            Map<String, Long> expectedBefore = new LinkedHashMap<>();
            Map<String, Long> last = new LinkedHashMap<>();
            for (int i = 0; i < entries.size(); i++) {
                LedgerEntry e = entries.get(i);
                if (i < written) {
                    lastWritten.put(e.currency(), e.balanceAfterCents());
                } else if (!expectedBefore.containsKey(e.currency())) {
                    Long prev = lastWritten.get(e.currency());
                    expectedBefore.put(e.currency(), prev != null ? prev : e.balanceAfterCents() - e.amountCents());
                }
                last.put(e.currency(), e.balanceAfterCents());
            }

            if (written == entries.size()) {
                for (Map.Entry<String, Long> e : last.entrySet()) {
                    long actual = current.getOrDefault(e.getKey(), 0L);
                    if (actual != e.getValue()) {
                        throw new LedgerConflictException("玩家 " + player + " 的交易已全部寫入，但資料庫 " + e.getKey()
                                + " 餘額 " + actual + " 不等於帳本餘額 " + e.getValue());
                    }
                }
                conn.commit();
                return;
            }
            for (Map.Entry<String, Long> e : expectedBefore.entrySet()) {
                long actual = current.getOrDefault(e.getKey(), 0L);
                if (actual != e.getValue()) {
                    throw new LedgerConflictException("玩家 " + player + " 的資料庫 " + e.getKey() + " 餘額 " + actual
                            + " 與帳本預期的 " + e.getValue() + " 不連續，已拒絕寫入（請檢查是否有其他來源修改了餘額）");
                }
            }

            insertLedger(conn, entries.subList(written, entries.size()));
            for (String currency : expectedBefore.keySet()) {
                upsertBalance(conn, player, currency, last.get(currency));
            }
            conn.commit();
        } catch (SQLException | RuntimeException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    /** 匯入一筆入帳的結果。 */
    public enum ImportResult {
        /** 已寫入（新增一筆交易紀錄並更新餘額）。 */
        IMPORTED,
        /** 這個 txId 已經寫入過（重複執行），沒有任何變動。 */
        ALREADY_IMPORTED
    }

    /**
     * 一次性匯入用的入帳（例如從 CMI 搬餘額）：在一個交易內鎖定玩家的餘額列，
     * {@code txId} 已存在就什麼都不做，否則寫入一筆紀錄並把餘額加上 {@code amountCents}。
     * txId 由呼叫端以固定規則產生（同一位玩家每次都一樣），因此重複執行不會重複加錢。
     *
     * <p>只能在該玩家的帳戶沒有載入到記憶體時呼叫（見 {@link EconomyService#idle()}），
     * 否則記憶體中的餘額會與資料庫不一致，之後的寫入會因連續性檢查被拒絕。
     */
    public static ImportResult importCreditBlocking(Connection conn, UUID player, String currency, long amountCents,
                                                    UUID txId, String reason, String sourcePlugin) throws SQLException {
        if (amountCents <= 0) {
            throw new IllegalArgumentException("匯入金額必須為正數：" + amountCents);
        }
        boolean oldAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            Map<String, Long> current = lockBalances(conn, player);
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM foila_economy_ledger WHERE tx_id = ?")) {
                ps.setObject(1, txId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        conn.commit();
                        return ImportResult.ALREADY_IMPORTED;
                    }
                }
            }
            long after = Math.addExact(current.getOrDefault(currency, 0L), amountCents);
            insertLedger(conn, List.of(new LedgerEntry(txId, player, currency, amountCents, after,
                    reason, sourcePlugin, java.time.Instant.now())));
            upsertBalance(conn, player, currency, after);
            conn.commit();
            return ImportResult.IMPORTED;
        } catch (SQLException | RuntimeException ex) {
            conn.rollback();
            throw ex;
        } finally {
            conn.setAutoCommit(oldAutoCommit);
        }
    }

    private static Map<String, Long> lockBalances(Connection conn, UUID player) throws SQLException {
        Map<String, Long> current = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(SELECT_BALANCES_FOR_UPDATE)) {
            ps.setObject(1, player);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    current.put(rs.getString(1), rs.getLong(2));
                }
            }
        }
        return current;
    }

    private static void insertLedger(Connection conn, List<LedgerEntry> rows) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(INSERT_LEDGER)) {
            for (LedgerEntry e : rows) {
                ps.setObject(1, e.txId());
                ps.setObject(2, e.player());
                ps.setString(3, e.currency());
                ps.setLong(4, e.amountCents());
                ps.setLong(5, e.balanceAfterCents());
                ps.setString(6, e.reason());
                ps.setString(7, e.sourcePlugin());
                ps.setTimestamp(8, Timestamp.from(e.createdAt()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void upsertBalance(Connection conn, UUID player, String currency, long balance) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(UPSERT_BALANCE)) {
            ps.setObject(1, player);
            ps.setString(2, currency);
            ps.setLong(3, balance);
            ps.executeUpdate();
        }
    }

    /** 批次本身的一致性：同一玩家，且同一種貨幣中每筆的 balanceAfter = 前一筆的 balanceAfter + amount。 */
    private static void checkChain(UUID player, List<LedgerEntry> entries) throws LedgerConflictException {
        Map<String, Long> previous = new HashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            LedgerEntry e = entries.get(i);
            if (!e.player().equals(player)) {
                throw new LedgerConflictException("批次中混入其他玩家的紀錄：" + e.player());
            }
            Long prev = previous.get(e.currency());
            if (prev != null && prev + e.amountCents() != e.balanceAfterCents()) {
                throw new LedgerConflictException("玩家 " + player + " 的批次紀錄本身不連續（第 " + i + " 筆，"
                        + e.currency() + "）");
            }
            previous.put(e.currency(), e.balanceAfterCents());
        }
    }
}
