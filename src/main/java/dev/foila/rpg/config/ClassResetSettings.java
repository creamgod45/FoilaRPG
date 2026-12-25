package dev.foila.rpg.config;

import dev.foila.rpg.economy.Money;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;
import java.util.Set;

/**
 * 玩家自己重設職業（config.yml 的 {@code class-reset}，v19 起）：等級與經驗保留，職業清空可以重選，
 * 已學技能忘掉並退回技能點，技能列清空。
 *
 * @param enabled          玩家能不能用 /foila class reset
 * @param costCents        費用（分），0 = 免費
 * @param currency         從哪一種貨幣扣
 * @param cooldownSeconds  兩次重設之間至少隔幾秒（0 = 不限制）
 * @param refundAttributes 已分配的屬性點是否一起退回
 * @param confirmSeconds   第一次輸入後，幾秒內輸入 confirm 才算數
 */
public record ClassResetSettings(boolean enabled, long costCents, String currency, long cooldownSeconds,
                                 boolean refundAttributes, int confirmSeconds) {

    public static final ClassResetSettings DEFAULTS = new ClassResetSettings(true, 0, "rpg", 24 * 3600L, true, 30);

    public static ClassResetSettings load(FileConfiguration cfg, Set<String> currencies, List<String> problems) {
        ConfigurationSection s = cfg.getConfigurationSection("class-reset");
        if (s == null) {
            return DEFAULTS;
        }
        ClassResetSettings d = DEFAULTS;
        long cost = d.costCents();
        try {
            cost = Money.fromDecimal(s.getDouble("cost", Money.toDecimal(d.costCents())));
        } catch (IllegalArgumentException ex) {
            problems.add("class-reset.cost 無效：" + ex.getMessage());
        }
        if (cost < 0) {
            problems.add("class-reset.cost 不可為負數");
            cost = 0;
        }
        String currency = s.getString("currency", d.currency());
        if (!currencies.isEmpty() && !currencies.contains(currency)) {
            problems.add("class-reset.currency 的 " + currency + " 不在 economy.currencies 裡");
        }
        double hours = s.getDouble("cooldown-hours", d.cooldownSeconds() / 3600.0);
        if (!(hours >= 0) || hours > 24 * 365) {
            problems.add("class-reset.cooldown-hours 必須介於 0 與 8760");
            hours = 0;
        }
        int confirm = s.getInt("confirm-seconds", d.confirmSeconds());
        if (confirm < 5 || confirm > 600) {
            problems.add("class-reset.confirm-seconds 必須介於 5 與 600");
            confirm = d.confirmSeconds();
        }
        return new ClassResetSettings(s.getBoolean("enabled", d.enabled()), cost, currency, Math.round(hours * 3600),
                s.getBoolean("refund-attributes", d.refundAttributes()), confirm);
    }
}
