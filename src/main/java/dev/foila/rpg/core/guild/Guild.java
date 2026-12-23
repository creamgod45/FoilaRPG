package dev.foila.rpg.core.guild;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 公會的不可變快照。修改一律經由公會服務的單一寫入路徑（先寫資料庫，成功後換上新快照），
 * 各區域執行緒只讀快照（設計文件「公會」的 Folia 注意事項）。
 */
public record Guild(
        long id,
        String name,
        String tag,
        UUID leader,
        int level,
        String currency,
        long fundsCents,
        Map<UUID, Member> members,
        Map<GuildRank, Set<GuildPerm>> rankPerms
) {

    /** 成員。 */
    public record Member(UUID uuid, String name, GuildRank rank, long contribution) {
    }

    public Guild {
        members = Map.copyOf(members);
        EnumMap<GuildRank, Set<GuildPerm>> perms = new EnumMap<>(GuildRank.class);
        for (GuildRank r : GuildRank.values()) {
            Set<GuildPerm> p = rankPerms == null ? null : rankPerms.get(r);
            perms.put(r, Set.copyOf(r == GuildRank.LEADER ? GuildPerm.defaults(r) : p == null ? GuildPerm.defaults(r) : p));
        }
        rankPerms = Map.copyOf(perms);
    }

    public Optional<Member> member(UUID uuid) {
        return Optional.ofNullable(members.get(uuid));
    }

    public boolean can(UUID uuid, GuildPerm perm) {
        Member m = members.get(uuid);
        return m != null && rankPerms.get(m.rank()).contains(perm);
    }

    public long totalContribution() {
        return members.values().stream().mapToLong(Member::contribution).sum();
    }

    public Guild withFunds(long cents) {
        return new Guild(id, name, tag, leader, level, currency, cents, members, rankPerms);
    }

    public Guild withLevel(int newLevel, long cents) {
        return new Guild(id, name, tag, leader, newLevel, currency, cents, members, rankPerms);
    }

    public Guild withMember(Member m) {
        var map = new java.util.HashMap<>(members);
        map.put(m.uuid(), m);
        return new Guild(id, name, tag, leader, level, currency, fundsCents, map, rankPerms);
    }

    public Guild withoutMember(UUID uuid) {
        var map = new java.util.HashMap<>(members);
        map.remove(uuid);
        return new Guild(id, name, tag, leader, level, currency, fundsCents, map, rankPerms);
    }

    public Guild withLeader(UUID newLeader) {
        return new Guild(id, name, tag, newLeader, level, currency, fundsCents, members, rankPerms);
    }

    public Guild withRankPerms(GuildRank rank, Set<GuildPerm> perms) {
        var map = new EnumMap<GuildRank, Set<GuildPerm>>(GuildRank.class);
        map.putAll(rankPerms);
        map.put(rank, perms);
        return new Guild(id, name, tag, leader, level, currency, fundsCents, members, map);
    }
}
