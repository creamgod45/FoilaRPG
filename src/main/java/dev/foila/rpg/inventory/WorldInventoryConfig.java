package dev.foila.rpg.inventory;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 讀取並驗證 config.yml 的 {@code world-inventories} 區段。錯誤一次列出後拋出 IllegalArgumentException。 */
public final class WorldInventoryConfig {

    private WorldInventoryConfig() {
    }

    public static WorldInventorySettings load(ConfigurationSection root) {
        ConfigurationSection c = root.getConfigurationSection("world-inventories");
        if (c == null) {
            return WorldInventorySettings.DISABLED;
        }
        List<String> problems = new ArrayList<>();
        boolean enabled = c.getBoolean("enabled", false);

        String defaultGroup = String.valueOf(c.getString("default-group", "default")).trim();
        if (!WorldInventorySettings.GROUP_ID.matcher(defaultGroup).matches()) {
            problems.add("world-inventories.default-group 只能用小寫英數、底線、連字號（1 到 32 字）：" + defaultGroup);
        }

        Map<String, String> worldToGroup = new LinkedHashMap<>();
        ConfigurationSection groups = c.getConfigurationSection("groups");
        if (groups != null) {
            for (String group : groups.getKeys(false)) {
                if (!WorldInventorySettings.GROUP_ID.matcher(group).matches()) {
                    problems.add("world-inventories.groups 的群組名稱只能用小寫英數、底線、連字號（1 到 32 字）：" + group);
                    continue;
                }
                List<String> worlds = groups.getStringList(group);
                if (worlds.isEmpty() && !groups.isList(group)) {
                    problems.add("world-inventories.groups." + group + " 必須是世界名稱清單");
                }
                for (String w : worlds) {
                    String world = w.trim();
                    if (world.isEmpty()) {
                        continue;
                    }
                    String prev = worldToGroup.putIfAbsent(world.toLowerCase(Locale.ROOT), group);
                    if (prev != null && !prev.equals(group)) {
                        problems.add("世界 " + world + " 同時列在群組 " + prev + " 與 " + group);
                    }
                }
            }
        }

        Set<InventoryAspect> separate = EnumSet.noneOf(InventoryAspect.class);
        List<String> rawSeparate = c.isList("separate") ? c.getStringList("separate")
                : List.of("inventory", "ender-chest", "experience", "health", "food", "potion-effects");
        for (String raw : rawSeparate) {
            Optional<InventoryAspect> a = InventoryAspect.fromKey(raw);
            if (a.isEmpty()) {
                problems.add("world-inventories.separate 有不認得的項目 " + raw
                        + "（可用：inventory、ender-chest、experience、health、food、potion-effects）");
            } else {
                separate.add(a.get());
            }
        }
        if (enabled && separate.isEmpty()) {
            problems.add("world-inventories.separate 至少要有一項（全部共用就把 enabled 設為 false）");
        }

        boolean includeDimensions = c.getBoolean("include-dimensions", true);
        boolean saveFile = c.getBoolean("save-player-file-after-switch", true);
        int safety = c.getInt("safety-check-seconds", 5);
        if (safety != 0 && (safety < 1 || safety > 300)) {
            problems.add("world-inventories.safety-check-seconds 必須是 0（關閉）或 1 到 300");
        }

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return new WorldInventorySettings(enabled, defaultGroup, worldToGroup, includeDimensions, separate,
                saveFile, safety);
    }
}
