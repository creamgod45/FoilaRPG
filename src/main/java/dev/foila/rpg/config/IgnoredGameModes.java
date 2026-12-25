package dev.foila.rpg.config;

import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * 「這些遊戲模式不處理 F 鍵」的清單（{@code ignore-gamemodes}）。只認 SURVIVAL、CREATIVE、ADVENTURE、SPECTATOR，不分大小寫。
 * 預設 CREATIVE 與 SPECTATOR：創造模式蓋東西時 F 照原版交換主副手；觀察者沒有副手可換。
 */
public final class IgnoredGameModes {

    public static final Set<String> ALL = Set.of("SURVIVAL", "CREATIVE", "ADVENTURE", "SPECTATOR");
    public static final Set<String> DEFAULTS = Set.of("CREATIVE", "SPECTATOR");

    private IgnoredGameModes() {
    }

    /** 讀 {@code section.ignore-gamemodes}；沒寫用預設，寫空清單 = 每個遊戲模式都處理。 */
    public static Set<String> read(ConfigurationSection section, String path, List<String> problems) {
        if (section == null || !section.isList("ignore-gamemodes")) {
            return DEFAULTS;
        }
        Set<String> out = new TreeSet<>();
        for (String raw : section.getStringList("ignore-gamemodes")) {
            String m = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
            if (ALL.contains(m)) {
                out.add(m);
            } else {
                problems.add(path + ".ignore-gamemodes：未知的遊戲模式 " + raw + "（survival creative adventure spectator）");
            }
        }
        return Set.copyOf(out);
    }
}
