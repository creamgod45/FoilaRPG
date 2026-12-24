package dev.foila.rpg.core.guild;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 公會規則（純邏輯，guild.yml）。
 *
 * @param maxLevel             公會等級上限（設計文件：1 到 10）
 * @param baseMembers          1 級的人數上限（20）
 * @param membersPerLevel      每升一級多幾人（5）
 * @param createCostCents      建立公會的費用（分，貨幣回收）
 * @param upgradeCostCents     升到第 N+1 級要花的公會資金（索引 N-1）
 * @param upgradeContribution  升到第 N+1 級需要的成員貢獻總和（索引 N-1，不消耗）
 * @param contributionPerCoin  存入 1 元公會資金得到的貢獻點
 * @param dailyWithdrawCents   各階級每日提款上限（分）；會長不受限
 * @param inviteSeconds        邀請有效秒數
 */
public record GuildRules(
        int maxLevel,
        int baseMembers,
        int membersPerLevel,
        long createCostCents,
        List<Long> upgradeCostCents,
        List<Long> upgradeContribution,
        double contributionPerCoin,
        Map<GuildRank, Long> dailyWithdrawCents,
        int inviteSeconds
) {
    /** 公會名稱：2 到 16 個字，中英文、數字、底線。 */
    public static final Pattern NAME = Pattern.compile("[\\p{IsHan}\\p{L}\\p{N}_]{2,16}");
    /** 公會簡稱：2 到 6 個英數字。 */
    public static final Pattern TAG = Pattern.compile("[A-Za-z0-9]{2,6}");

    public GuildRules {
        upgradeCostCents = List.copyOf(upgradeCostCents);
        upgradeContribution = List.copyOf(upgradeContribution);
        dailyWithdrawCents = Map.copyOf(dailyWithdrawCents);
        if (maxLevel < 1 || upgradeCostCents.size() != maxLevel - 1 || upgradeContribution.size() != maxLevel - 1) {
            throw new IllegalArgumentException("guild.yml 的 upgrade.costs 與 upgrade.contribution 都要剛好 "
                    + (maxLevel - 1) + " 個（升到 2 到 " + maxLevel + " 級）");
        }
        if (baseMembers < 1 || membersPerLevel < 0 || createCostCents < 0 || contributionPerCoin < 0 || inviteSeconds < 10) {
            throw new IllegalArgumentException("guild.yml 的人數、費用與邀請時間設定不合理");
        }
    }

    public int maxMembers(int level) {
        return baseMembers + membersPerLevel * (Math.max(1, level) - 1);
    }

    /** 從目前等級升一級的費用；已滿級回傳 -1。 */
    public long upgradeCost(int level) {
        return level >= maxLevel ? -1 : upgradeCostCents.get(level - 1);
    }

    public long upgradeContributionNeeded(int level) {
        return level >= maxLevel ? -1 : upgradeContribution.get(level - 1);
    }

    /** 公會資金與貢獻總和都達到升下一級的門檻（已滿級回傳 false）。升級仍要有人下 /fg upgrade，因為會花掉公會資金。 */
    public boolean upgradeReady(int level, long fundsCents, long totalContribution) {
        long cost = upgradeCost(level);
        return cost >= 0 && fundsCents >= cost && totalContribution >= upgradeContributionNeeded(level);
    }

    /** 存入 cents 得到的貢獻點（以元計，無條件捨去）。 */
    public long contributionFor(long cents) {
        return (long) Math.floor(cents / 100.0 * contributionPerCoin);
    }

    /** 某階級今天還能提多少；會長或沒有設定上限的階級回傳 Long.MAX_VALUE。 */
    public long withdrawLeft(GuildRank rank, long withdrawnTodayCents) {
        if (rank == GuildRank.LEADER) {
            return Long.MAX_VALUE;
        }
        Long limit = dailyWithdrawCents.get(rank);
        if (limit == null) {
            return 0;
        }
        return Math.max(0, limit - withdrawnTodayCents);
    }

    public static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    public static boolean validTag(String tag) {
        return tag != null && TAG.matcher(tag).matches();
    }
}
