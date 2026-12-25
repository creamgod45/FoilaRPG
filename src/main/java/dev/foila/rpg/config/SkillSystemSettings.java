package dev.foila.rpg.config;

import dev.foila.rpg.core.ResourceRules;
import dev.foila.rpg.economy.Money;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;

/**
 * config.yml 的 skill-system 區段：技能模式、技能資源、技能樹重置費用。
 *
 * @param enabled           是否啟用主動技能（技能模式與施放）
 * @param actionBar         技能模式中以動作列顯示資源與冷卻
 * @param globalCooldownMs  任兩個技能之間的最短間隔（毫秒）
 * @param resources         技能資源規則
 * @param resetBaseCents    第一次重置技能樹的費用（分）
 * @param resetGrowth       每多重置一次，費用乘上這個倍數
 * @param resetMaxCents     重置費用上限（分）
 * @param resetCurrency     重置扣哪一種貨幣
 * @param allowedGroups     可以使用技能模式的背包群組（world-groups.inventories；預設只有冷兵器 RPG 世界 rpg）
 * @param ignoreGameModes   這些遊戲模式（Bukkit GameMode 名稱）不用技能：F 照原版交換主副手，已在技能模式的人回到一般模式
 */
public record SkillSystemSettings(
        boolean enabled,
        boolean actionBar,
        long globalCooldownMs,
        ResourceRules resources,
        long resetBaseCents,
        double resetGrowth,
        long resetMaxCents,
        String resetCurrency,
        java.util.Set<String> allowedGroups,
        java.util.Set<String> ignoreGameModes
) {

    public SkillSystemSettings {
        allowedGroups = java.util.Set.copyOf(allowedGroups);
        ignoreGameModes = ignoreGameModes == null ? IgnoredGameModes.DEFAULTS : java.util.Set.copyOf(ignoreGameModes);
    }

    public static final SkillSystemSettings DEFAULTS = new SkillSystemSettings(true, true, 400,
            ResourceRules.DEFAULTS, 50_000, 1.5, 5_000_000, "rpg",
            java.util.Set.of("rpg"), IgnoredGameModes.DEFAULTS);

    /** 這個遊戲模式（{@code GameMode.name()}）用不用技能。 */
    public boolean gameModeAllowed(String gameMode) {
        return !ignoreGameModes.contains(gameMode);
    }

    /** 第 n 次重置（n 從 0 起算，即目前已重置的次數）的費用（分）。 */
    public long resetCostCents(int resetsSoFar) {
        double cost = resetBaseCents * Math.pow(resetGrowth, Math.max(0, resetsSoFar));
        if (!Double.isFinite(cost) || cost >= resetMaxCents) {
            return resetMaxCents;
        }
        return Math.max(0, Math.round(cost));
    }

    public static SkillSystemSettings load(FileConfiguration cfg, java.util.Set<String> currencies,
                                           List<String> problems) {
        ConfigurationSection s = cfg.getConfigurationSection("skill-system");
        if (s == null) {
            return DEFAULTS;
        }
        SkillSystemSettings d = DEFAULTS;
        ResourceRules r = d.resources();
        ResourceRules rules = r;
        try {
            rules = new ResourceRules(
                    s.getDouble("resources.rage.max", r.rageMax()),
                    s.getDouble("resources.rage.per-hit", r.ragePerHitDealt()),
                    s.getDouble("resources.rage.per-damage-taken", r.ragePerDamageTaken()),
                    s.getDouble("resources.rage.decay-per-second", r.rageDecayPerSecond()),
                    s.getDouble("resources.rage.combat-seconds", r.combatSeconds()),
                    s.getDouble("resources.energy.max", r.energyMax()),
                    s.getDouble("resources.energy.regen-per-second", r.energyRegenPerSecond()),
                    s.getDouble("resources.mana.regen-percent", r.manaRegenPercent()));
        } catch (IllegalArgumentException ex) {
            problems.add("skill-system." + ex.getMessage());
        }
        long gcd = s.getLong("global-cooldown-ms", d.globalCooldownMs());
        if (gcd < 0 || gcd > 10_000) {
            problems.add("skill-system.global-cooldown-ms 必須介於 0 與 10000");
        }
        long base = d.resetBaseCents();
        long max = d.resetMaxCents();
        try {
            base = Money.fromDecimal(s.getDouble("reset.base-cost", Money.toDecimal(d.resetBaseCents())));
            max = Money.fromDecimal(s.getDouble("reset.max-cost", Money.toDecimal(d.resetMaxCents())));
        } catch (IllegalArgumentException ex) {
            problems.add("skill-system.reset 的金額無效：" + ex.getMessage());
        }
        double growth = s.getDouble("reset.growth", d.resetGrowth());
        if (!(growth >= 1.0) || growth > 10) {
            problems.add("skill-system.reset.growth 必須介於 1 與 10");
        }
        if (base < 0 || max < base) {
            problems.add("skill-system.reset 的 base-cost 不可為負數，max-cost 不可小於 base-cost");
        }
        String currency = s.getString("reset.currency", d.resetCurrency());
        if (!currencies.isEmpty() && !currencies.contains(currency)) {
            problems.add("skill-system.reset.currency 的 " + currency + " 不在 economy.currencies 裡");
        }
        return new SkillSystemSettings(s.getBoolean("enabled", d.enabled()), s.getBoolean("action-bar", d.actionBar()),
                gcd, rules, base, growth, max, currency,
                s.isList("allowed-groups") ? new java.util.HashSet<>(s.getStringList("allowed-groups"))
                        : d.allowedGroups(),
                IgnoredGameModes.read(s, "skill-system", problems));
    }
}
