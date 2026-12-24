package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;
import dev.foila.rpg.core.ModeProfile;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 世界模式規則（config.yml 的 {@code world-modes}，讀取見 {@link WorldModeConfig}）。不可變。
 *
 * <p>模式跟著背包群組走（{@code world-groups.inventories}）：同一個背包群組的世界一定是同一種模式，
 * 所以背包、錢包、模式三者不會混在一起。沒列在 {@code groups} 的背包群組用 {@code default}。
 */
public final class WorldModeRules {

    public static final WorldModeRules DEFAULTS = new WorldModeRules(WorldMode.RPG,
            Map.of("rpg", WorldMode.RPG, "city", WorldMode.CITY),
            Map.of(WorldMode.RPG, ModeProfile.FULL, WorldMode.CITY, ModeProfile.CITY_DEFAULT));

    private final WorldMode defaultMode;
    private final Map<String, WorldMode> groupModes;
    private final Map<WorldMode, ModeProfile> profiles;
    private final MenuKey menuKey;

    public WorldModeRules(WorldMode defaultMode, Map<String, WorldMode> groupModes, Map<WorldMode, ModeProfile> profiles) {
        this(defaultMode, groupModes, profiles, MenuKey.DEFAULTS);
    }

    public WorldModeRules(WorldMode defaultMode, Map<String, WorldMode> groupModes, Map<WorldMode, ModeProfile> profiles,
                          MenuKey menuKey) {
        this.menuKey = menuKey == null ? MenuKey.DEFAULTS : menuKey;
        this.defaultMode = defaultMode == null ? WorldMode.RPG : defaultMode;
        this.groupModes = Collections.unmodifiableMap(new LinkedHashMap<>(groupModes));
        EnumMap<WorldMode, ModeProfile> p = new EnumMap<>(WorldMode.class);
        p.put(WorldMode.RPG, ModeProfile.FULL);
        p.put(WorldMode.CITY, ModeProfile.CITY_DEFAULT);
        p.putAll(profiles);
        this.profiles = Collections.unmodifiableMap(p);
    }

    /** Shift+F 開選單的設定。 */
    public MenuKey menuKey() {
        return menuKey;
    }

    public WorldMode defaultMode() {
        return defaultMode;
    }

    /** 背包群組 → 模式（設定檔寫的；沒寫的群組用預設）。 */
    public Map<String, WorldMode> groupModes() {
        return groupModes;
    }

    public WorldMode modeOfGroup(String inventoryGroup) {
        return inventoryGroup == null ? defaultMode : groupModes.getOrDefault(inventoryGroup, defaultMode);
    }

    public ModeProfile profile(WorldMode mode) {
        return profiles.get(mode == null ? defaultMode : mode);
    }
}
