package dev.foila.rpg.notify;

import org.bukkit.configuration.ConfigurationSection;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * config.yml：
 * <pre>
 * notifications:
 *   level-up: true
 *   points: true
 *   ...
 * xp-boost:
 *   max-multiplier: 5.0
 * </pre>
 */
public record NotifyConfig(Set<NotifyType> off, double maxXpMultiplier) {

    public static final double DEFAULT_MAX_MULTIPLIER = 5.0;

    public static NotifyConfig load(ConfigurationSection root, List<String> problems) {
        Set<NotifyType> off = EnumSet.noneOf(NotifyType.class);
        ConfigurationSection n = root.getConfigurationSection("notifications");
        if (n != null) {
            for (String k : n.getKeys(false)) {
                var t = NotifyType.parse(k);
                if (t.isEmpty()) {
                    problems.add("notifications." + k + "：不認得的通知種類（可用：" + ids() + "）");
                    continue;
                }
                if (!n.getBoolean(k, true)) {
                    off.add(t.get());
                }
            }
        }
        double cap = root.getDouble("xp-boost.max-multiplier", DEFAULT_MAX_MULTIPLIER);
        if (!(cap >= 1) || cap > 100) {
            problems.add("xp-boost.max-multiplier 要介於 1 與 100，改用 " + DEFAULT_MAX_MULTIPLIER);
            cap = DEFAULT_MAX_MULTIPLIER;
        }
        return new NotifyConfig(off, cap);
    }

    static String ids() {
        return String.join("、", java.util.Arrays.stream(NotifyType.values()).map(NotifyType::id).toList());
    }
}
