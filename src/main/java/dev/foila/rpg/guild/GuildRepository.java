package dev.foila.rpg.guild;

import dev.foila.rpg.core.guild.Guild;
import dev.foila.rpg.core.guild.GuildPerm;
import dev.foila.rpg.core.guild.GuildRank;
import dev.foila.rpg.storage.Database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 公會資料表（v8）的讀寫：每個變更一個交易，先鎖公會那一列（SELECT … FOR UPDATE），
 * 資金的每一筆變動都同時寫進 {@code foila_guild_ledger}。SQL 只在 {@link Database} 的工作執行緒上執行。
 */
public final class GuildRepository {

    /** 一筆流水帳。 */
    public record LedgerRow(long id, UUID actor, String kind, long amountCents, long balanceAfterCents, String note,
                            Timestamp at) {
    }

    /** 變更結果。 */
    public enum Status {
        OK, NOT_FOUND, NAME_TAKEN, ALREADY_IN_GUILD, FULL, NOT_MEMBER, INSUFFICIENT_FUNDS, DAILY_LIMIT, LEVEL_CHANGED,
        NOT_ENOUGH_CONTRIBUTION
    }

    /** 結果與變更後的公會（失敗時為變更前或 empty）。 */
    public record Result(Status status, Optional<Guild> guild, long amountCents) {
        static Result of(Status s, Optional<Guild> g) {
            return new Result(s, g, 0);
        }

        public boolean ok() {
            return status == Status.OK;
        }
    }

    private final Database db;

    public GuildRepository(Database db) {
        this.db = db;
    }

    public CompletableFuture<List<Guild>> loadAll() {
        return db.run(conn -> {
            List<Long> ids = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM foila_guild ORDER BY id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(rs.getLong(1));
                }
            }
            List<Guild> out = new ArrayList<>();
            for (long id : ids) {
                load(conn, id, false).ifPresent(out::add);
            }
            return out;
        });
    }

    static Optional<Guild> load(Connection conn, long id, boolean lock) throws SQLException {
        String sql = "SELECT name, tag, leader, level, currency, funds_cents FROM foila_guild WHERE id = ?"
                + (lock ? " FOR UPDATE" : "");
        String name;
        String tag;
        UUID leader;
        int level;
        String currency;
        long funds;
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                name = rs.getString(1);
                tag = rs.getString(2);
                leader = rs.getObject(3, UUID.class);
                level = rs.getInt(4);
                currency = rs.getString(5);
                funds = rs.getLong(6);
            }
        }
        Map<UUID, Guild.Member> members = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT uuid, name, rank, contribution FROM foila_guild_member WHERE guild_id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID u = rs.getObject(1, UUID.class);
                    GuildRank rank = GuildRank.find(rs.getString(3)).orElse(GuildRank.MEMBER);
                    members.put(u, new Guild.Member(u, rs.getString(2), rank, rs.getLong(4)));
                }
            }
        }
        Map<GuildRank, Set<GuildPerm>> perms = new EnumMap<>(GuildRank.class);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT rank, perms FROM foila_guild_rank_perm WHERE guild_id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    GuildRank.find(rs.getString(1)).ifPresent(r -> {
                        try {
                            perms.put(r, GuildPerm.fromMask(rs.getInt(2)));
                        } catch (SQLException ex) {
                            throw new IllegalStateException(ex);
                        }
                    });
                }
            }
        }
        return Optional.of(new Guild(id, name, tag, leader, level, currency, funds, members, perms));
    }

    /** 公會建立；名稱（不分大小寫）重複或建立者已在公會時失敗。 */
    public CompletableFuture<Result> create(String name, String tag, UUID leader, String leaderName, String currency) {
        return tx(conn -> {
            if (memberGuild(conn, leader).isPresent()) {
                return Result.of(Status.ALREADY_IN_GUILD, Optional.empty());
            }
            String key = name.toLowerCase(Locale.ROOT);
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM foila_guild WHERE name_key = ?")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return Result.of(Status.NAME_TAKEN, Optional.empty());
                    }
                }
            }
            long id;
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO foila_guild (name, name_key, tag, leader, currency)"
                    + " VALUES (?, ?, ?, ?, ?) RETURNING id")) {
                ps.setString(1, name);
                ps.setString(2, key);
                ps.setString(3, tag);
                ps.setObject(4, leader);
                ps.setString(5, currency);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            insertMember(conn, id, leader, leaderName, GuildRank.LEADER);
            ledger(conn, id, leader, "create", 0, 0, name);
            return Result.of(Status.OK, load(conn, id, false));
        });
    }

    /** 加入成員；已在任何公會或公會滿員時失敗。 */
    public CompletableFuture<Result> addMember(long guildId, UUID uuid, String name, GuildRank rank, int maxMembers) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            if (memberGuild(conn, uuid).isPresent()) {
                return Result.of(Status.ALREADY_IN_GUILD, g);
            }
            if (g.get().members().size() >= maxMembers) {
                return Result.of(Status.FULL, g);
            }
            insertMember(conn, guildId, uuid, name, rank);
            return Result.of(Status.OK, load(conn, guildId, false));
        });
    }

    public CompletableFuture<Result> removeMember(long guildId, UUID uuid) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM foila_guild_member WHERE guild_id = ? AND uuid = ?")) {
                ps.setLong(1, guildId);
                ps.setObject(2, uuid);
                if (ps.executeUpdate() == 0) {
                    return Result.of(Status.NOT_MEMBER, g);
                }
            }
            return Result.of(Status.OK, load(conn, guildId, false));
        });
    }

    public CompletableFuture<Result> setRank(long guildId, UUID uuid, GuildRank rank) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE foila_guild_member SET rank = ? WHERE guild_id = ? AND uuid = ?")) {
                ps.setString(1, rank.key());
                ps.setLong(2, guildId);
                ps.setObject(3, uuid);
                if (ps.executeUpdate() == 0) {
                    return Result.of(Status.NOT_MEMBER, g);
                }
            }
            return Result.of(Status.OK, load(conn, guildId, false));
        });
    }

    /** 轉讓會長：新會長必須是成員；原會長改為副會長。 */
    public CompletableFuture<Result> transferLeader(long guildId, UUID oldLeader, UUID newLeader) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            if (g.get().member(newLeader).isEmpty()) {
                return Result.of(Status.NOT_MEMBER, g);
            }
            try (PreparedStatement ps = conn.prepareStatement("UPDATE foila_guild SET leader = ?, updated_at = now() WHERE id = ?")) {
                ps.setObject(1, newLeader);
                ps.setLong(2, guildId);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE foila_guild_member SET rank = ? WHERE guild_id = ? AND uuid = ?")) {
                ps.setString(1, GuildRank.VICE.key());
                ps.setLong(2, guildId);
                ps.setObject(3, oldLeader);
                ps.executeUpdate();
                ps.setString(1, GuildRank.LEADER.key());
                ps.setObject(3, newLeader);
                ps.executeUpdate();
            }
            ledger(conn, guildId, oldLeader, "leader", 0, g.get().fundsCents(), newLeader.toString());
            return Result.of(Status.OK, load(conn, guildId, false));
        });
    }

    public CompletableFuture<Result> setPerms(long guildId, GuildRank rank, Set<GuildPerm> perms) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO foila_guild_rank_perm (guild_id, rank, perms)"
                    + " VALUES (?, ?, ?) ON CONFLICT (guild_id, rank) DO UPDATE SET perms = EXCLUDED.perms")) {
                ps.setLong(1, guildId);
                ps.setString(2, rank.key());
                ps.setInt(3, GuildPerm.mask(perms));
                ps.executeUpdate();
            }
            return Result.of(Status.OK, load(conn, guildId, false));
        });
    }

    /** 存入公會資金（玩家的錢已由呼叫端扣掉），同時加貢獻點。 */
    public CompletableFuture<Result> deposit(long guildId, UUID actor, long cents, long contribution) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            if (g.get().member(actor).isEmpty()) {
                return Result.of(Status.NOT_MEMBER, g);
            }
            long after = Math.addExact(g.get().fundsCents(), cents);
            setFunds(conn, guildId, after);
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE foila_guild_member SET contribution = contribution + ? WHERE guild_id = ? AND uuid = ?")) {
                ps.setLong(1, contribution);
                ps.setLong(2, guildId);
                ps.setObject(3, actor);
                ps.executeUpdate();
            }
            ledger(conn, guildId, actor, "deposit", cents, after, "");
            return new Result(Status.OK, load(conn, guildId, false), cents);
        });
    }

    /**
     * 提領公會資金（成功後由呼叫端把錢加到玩家錢包）。
     *
     * @param dailyLeft 依今天已提的金額算出還能提多少（會長不受限）
     */
    public CompletableFuture<Result> withdraw(long guildId, UUID actor, long cents,
                                              java.util.function.LongUnaryOperator dailyLeft) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            if (g.get().fundsCents() < cents) {
                return Result.of(Status.INSUFFICIENT_FUNDS, g);
            }
            long today;
            try (PreparedStatement ps = conn.prepareStatement("SELECT COALESCE(SUM(-amount_cents), 0) FROM foila_guild_ledger"
                    + " WHERE guild_id = ? AND actor = ? AND kind = 'withdraw' AND created_at >= date_trunc('day', now())")) {
                ps.setLong(1, guildId);
                ps.setObject(2, actor);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    today = rs.getLong(1);
                }
            }
            if (dailyLeft.applyAsLong(today) < cents) {
                return Result.of(Status.DAILY_LIMIT, g);
            }
            long after = g.get().fundsCents() - cents;
            setFunds(conn, guildId, after);
            ledger(conn, guildId, actor, "withdraw", -cents, after, "");
            return new Result(Status.OK, load(conn, guildId, false), cents);
        });
    }

    /** 把錢退回公會（提領成功但玩家錢包入帳失敗時）。 */
    public CompletableFuture<Result> refund(long guildId, UUID actor, long cents, String note) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            long after = Math.addExact(g.get().fundsCents(), cents);
            setFunds(conn, guildId, after);
            ledger(conn, guildId, actor, "refund", cents, after, note);
            return new Result(Status.OK, load(conn, guildId, false), cents);
        });
    }

    /** 升級：花公會資金，成員貢獻總和要達標（不消耗）。expectedLevel 防止兩人同時按升級。 */
    public CompletableFuture<Result> upgrade(long guildId, UUID actor, int expectedLevel, long cost, long contributionNeeded) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            if (g.get().level() != expectedLevel) {
                return Result.of(Status.LEVEL_CHANGED, g);
            }
            if (g.get().fundsCents() < cost) {
                return Result.of(Status.INSUFFICIENT_FUNDS, g);
            }
            if (g.get().totalContribution() < contributionNeeded) {
                return Result.of(Status.NOT_ENOUGH_CONTRIBUTION, g);
            }
            long after = g.get().fundsCents() - cost;
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE foila_guild SET level = ?, funds_cents = ?, updated_at = now() WHERE id = ?")) {
                ps.setInt(1, expectedLevel + 1);
                ps.setLong(2, after);
                ps.setLong(3, guildId);
                ps.executeUpdate();
            }
            ledger(conn, guildId, actor, "upgrade", -cost, after, "Lv" + (expectedLevel + 1));
            return new Result(Status.OK, load(conn, guildId, false), cost);
        });
    }

    /** 解散：流水帳記下剩餘資金（由呼叫端退給會長）後刪除公會（成員與權限一併刪除，流水帳保留）。 */
    public CompletableFuture<Result> disband(long guildId, UUID actor) {
        return tx(conn -> {
            Optional<Guild> g = load(conn, guildId, true);
            if (g.isEmpty()) {
                return Result.of(Status.NOT_FOUND, g);
            }
            long funds = g.get().fundsCents();
            ledger(conn, guildId, actor, "disband", -funds, 0, g.get().name());
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM foila_guild WHERE id = ?")) {
                ps.setLong(1, guildId);
                ps.executeUpdate();
            }
            return new Result(Status.OK, g, funds);
        });
    }

    public CompletableFuture<List<LedgerRow>> ledger(long guildId, int limit) {
        return db.run(conn -> {
            List<LedgerRow> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT id, actor, kind, amount_cents, balance_after_cents,"
                    + " note, created_at FROM foila_guild_ledger WHERE guild_id = ? ORDER BY id DESC LIMIT ?")) {
                ps.setLong(1, guildId);
                ps.setInt(2, Math.max(1, Math.min(200, limit)));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new LedgerRow(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getLong(4),
                                rs.getLong(5), rs.getString(6), rs.getTimestamp(7)));
                    }
                }
            }
            return out;
        });
    }

    // ---- 共用 ----

    private <T> CompletableFuture<T> tx(Database.Work<T> work) {
        return db.run(conn -> {
            boolean auto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T r = work.apply(conn);
                conn.commit();
                return r;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(auto);
            }
        });
    }

    private static Optional<Long> memberGuild(Connection conn, UUID uuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT guild_id FROM foila_guild_member WHERE uuid = ?")) {
            ps.setObject(1, uuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        }
    }

    private static void insertMember(Connection conn, long guildId, UUID uuid, String name, GuildRank rank)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO foila_guild_member (uuid, guild_id, name, rank) VALUES (?, ?, ?, ?)")) {
            ps.setObject(1, uuid);
            ps.setLong(2, guildId);
            ps.setString(3, name.length() > 16 ? name.substring(0, 16) : name);
            ps.setString(4, rank.key());
            ps.executeUpdate();
        }
    }

    private static void setFunds(Connection conn, long guildId, long cents) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE foila_guild SET funds_cents = ?, updated_at = now() WHERE id = ?")) {
            ps.setLong(1, cents);
            ps.setLong(2, guildId);
            ps.executeUpdate();
        }
    }

    private static void ledger(Connection conn, long guildId, UUID actor, String kind, long amount, long after,
                               String note) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO foila_guild_ledger"
                + " (guild_id, actor, kind, amount_cents, balance_after_cents, note) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, guildId);
            ps.setObject(2, actor);
            ps.setString(3, kind);
            ps.setLong(4, amount);
            ps.setLong(5, after);
            ps.setString(6, note == null ? "" : note.length() > 128 ? note.substring(0, 128) : note);
            ps.executeUpdate();
        }
    }
}
