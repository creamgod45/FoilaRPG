package dev.foila.rpg.inventory;

import dev.foila.rpg.world.WorldGroups;
import dev.foila.rpg.world.WorldGroupsConfig;
import dev.foila.rpg.world.WorldGroupsRef;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 讀取並驗證 config.yml 的 {@code world-inventories} 區段（分組在 {@code world-groups}）。錯誤一次列出後拋出 IllegalArgumentException。 */
public final class WorldInventoryConfig {

    private WorldInventoryConfig() {
    }

    /** 分組另外讀一份（測試與舊呼叫端用）。 */
    public static WorldInventorySettings load(ConfigurationSection root) {
        List<String> problems = new ArrayList<>();
        WorldGroups groups = WorldGroupsConfig.load(root, null, problems);
        WorldInventorySettings s = load(root, groups == null ? null : WorldGroupsRef.of(groups), problems);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return s;
    }

    /** 分組用插件共用的一份（{@code world-groups}，與貨幣相同）。 */
    public static WorldInventorySettings load(ConfigurationSection root, WorldGroupsRef groups) {
        List<String> problems = new ArrayList<>();
        WorldInventorySettings s = load(root, groups, problems);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return s;
    }

    private static WorldInventorySettings load(ConfigurationSection root, WorldGroupsRef groups, List<String> problems) {
        ConfigurationSection c = root.getConfigurationSection("world-inventories");
        if (c == null) {
            return groups == null ? WorldInventorySettings.DISABLED
                    : new WorldInventorySettings(false, groups, EnumSet.allOf(InventoryAspect.class), true, 5);
        }
        boolean enabled = c.getBoolean("enabled", false);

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

        boolean saveFile = c.getBoolean("save-player-file-after-switch", true);
        int safety = c.getInt("safety-check-seconds", 5);
        if (safety != 0 && (safety < 1 || safety > 300)) {
            problems.add("world-inventories.safety-check-seconds 必須是 0（關閉）或 1 到 300");
        }
        if (groups == null) {
            return null;
        }
        return new WorldInventorySettings(enabled, groups, separate, saveFile, safety);
    }
}
