package dev.foila.rpg.guild;

import dev.foila.rpg.core.guild.GuildRank;
import dev.foila.rpg.core.guild.GuildRules;
import dev.foila.rpg.economy.Money;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** guild.yml：公會等級、人數、費用、每日提款上限。 */
public record GuildSettings(boolean enabled, String currency, GuildRules rules) {

    public static GuildSettings load(FileConfiguration cfg, Set<String> currencies, List<String> problems) {
        String currency = cfg.getString("currency", "rpg");
        if (!currencies.isEmpty() && !currencies.contains(currency)) {
            problems.add("guild.yml 的 currency " + currency + " 不在 economy.currencies 裡");
        }
        try {
            List<Long> costs = new ArrayList<>();
            for (double d : cfg.getDoubleList("upgrade.costs")) {
                costs.add(Money.fromDecimal(d));
            }
            List<Long> contribution = new ArrayList<>();
            for (long c : cfg.getLongList("upgrade.contribution")) {
                contribution.add(c);
            }
            Map<GuildRank, Long> daily = new EnumMap<>(GuildRank.class);
            ConfigurationSection d = cfg.getConfigurationSection("daily-withdraw-limit");
            if (d != null) {
                for (String k : d.getKeys(false)) {
                    GuildRank r = GuildRank.find(k).orElseThrow(() ->
                            new IllegalArgumentException("daily-withdraw-limit 的階級 " + k + " 不存在"));
                    daily.put(r, Money.fromDecimal(d.getDouble(k)));
                }
            }
            GuildRules rules = new GuildRules(cfg.getInt("max-level", 10), cfg.getInt("members.base", 20),
                    cfg.getInt("members.per-level", 5), Money.fromDecimal(cfg.getDouble("create-cost", 1000)),
                    costs, contribution, cfg.getDouble("contribution-per-coin", 1.0), daily,
                    cfg.getInt("invite-seconds", 120));
            return new GuildSettings(cfg.getBoolean("enabled", true), currency, rules);
        } catch (IllegalArgumentException ex) {
            problems.add("guild.yml：" + ex.getMessage());
            return null;
        }
    }
}
