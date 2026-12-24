package dev.foila.rpg.core.guild;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

class GuildRulesTest {

    private static final GuildRules RULES = new GuildRules(10, 20, 5, 100_000,
            Collections.nCopies(9, 500_000L), Collections.nCopies(9, 2000L), 1.0,
            Map.of(GuildRank.VICE, 2_000_000L, GuildRank.OFFICER, 500_000L), 120);

    @Test
    void membersAndUpgrade() {
        Assertions.assertEquals(20, RULES.maxMembers(1));
        Assertions.assertEquals(65, RULES.maxMembers(10));
        Assertions.assertEquals(500_000L, RULES.upgradeCost(9));
        Assertions.assertEquals(-1L, RULES.upgradeCost(10));
        Assertions.assertEquals(12, RULES.contributionFor(1250), "12.5 元 → 12 點");
    }

    @Test
    void upgradeReadyNeedsBothThresholds() {
        Assertions.assertTrue(RULES.upgradeReady(1, 10_010_000, 100_100), "資金和貢獻都超過門檻");
        Assertions.assertTrue(RULES.upgradeReady(1, 500_000, 2000), "剛好等於門檻");
        Assertions.assertFalse(RULES.upgradeReady(1, 499_999, 5000), "資金差 1 分");
        Assertions.assertFalse(RULES.upgradeReady(1, 900_000, 1999), "貢獻差 1 點");
        Assertions.assertFalse(RULES.upgradeReady(10, Long.MAX_VALUE, Long.MAX_VALUE), "已滿級");
    }

    @Test
    void dailyWithdrawLimit() {
        Assertions.assertEquals(Long.MAX_VALUE, RULES.withdrawLeft(GuildRank.LEADER, 99_999_999));
        Assertions.assertEquals(300_000L, RULES.withdrawLeft(GuildRank.OFFICER, 200_000));
        Assertions.assertEquals(0L, RULES.withdrawLeft(GuildRank.OFFICER, 900_000));
        Assertions.assertEquals(0L, RULES.withdrawLeft(GuildRank.MEMBER, 0), "沒列的階級不能提");
    }

    @Test
    void namesAndTags() {
        Assertions.assertTrue(GuildRules.validName("荒野之心"));
        Assertions.assertTrue(GuildRules.validName("Wild_01"));
        Assertions.assertFalse(GuildRules.validName("a"));
        Assertions.assertFalse(GuildRules.validName("有 空格"));
        Assertions.assertTrue(GuildRules.validTag("WILD"));
        Assertions.assertFalse(GuildRules.validTag("荒野"));
        Assertions.assertFalse(GuildRules.validTag("TOOLONGTAG"));
    }

    @Test
    void permsMaskAndRanks() {
        Set<GuildPerm> p = EnumSet.of(GuildPerm.INVITE, GuildPerm.WITHDRAW);
        Assertions.assertEquals(p, GuildPerm.fromMask(GuildPerm.mask(p)));
        Assertions.assertEquals(0b101, GuildPerm.mask(p));
        Assertions.assertTrue(GuildRank.LEADER.above(GuildRank.VICE));
        Assertions.assertFalse(GuildRank.MEMBER.above(GuildRank.MEMBER));
        UUID leader = UUID.randomUUID();
        UUID officer = UUID.randomUUID();
        Guild g = new Guild(1, "荒野", "WILD", leader, 1, "rpg", 0, Map.of(
                leader, new Guild.Member(leader, "a", GuildRank.LEADER, 10),
                officer, new Guild.Member(officer, "b", GuildRank.OFFICER, 5)),
                Map.of(GuildRank.LEADER, Set.of(), GuildRank.OFFICER, Set.of(GuildPerm.INVITE)));
        Assertions.assertTrue(g.can(leader, GuildPerm.DECLARE_WAR), "會長固定全部權限");
        Assertions.assertTrue(g.can(officer, GuildPerm.INVITE));
        Assertions.assertFalse(g.can(officer, GuildPerm.WITHDRAW), "會長調整過的權限覆蓋預設");
        Assertions.assertEquals(15, g.totalContribution());
        Assertions.assertEquals(List.of(), List.copyOf(g.withoutMember(officer).withoutMember(leader).members().values()));
    }

    @Test
    void upgradeListsMustMatchLevels() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new GuildRules(10, 20, 5, 0,
                Collections.nCopies(8, 1L), Collections.nCopies(9, 1L), 1.0, Map.of(), 120));
    }
}
