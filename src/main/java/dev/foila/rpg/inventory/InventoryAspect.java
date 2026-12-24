package dev.foila.rpg.inventory;

import java.util.Locale;
import java.util.Optional;

/**
 * 可以依世界群組分開保存的玩家狀態。列在 {@code world-inventories.separate} 的項目每個群組各一份；
 * 沒列的項目所有群組共用（切換世界時完全不碰）。
 */
public enum InventoryAspect {
    /** 主背包、快捷列、盔甲、副手（PlayerInventory 的全部 41 格）。 */
    INVENTORY("inventory"),
    /** 終界箱。 */
    ENDER_CHEST("ender-chest"),
    /** 經驗等級、經驗條、總經驗。 */
    EXPERIENCE("experience"),
    /** 血量（上限仍由 FoilaRPG 屬性決定，切換時會夾在上限內）。 */
    HEALTH("health"),
    /** 飢餓、飽和度、消耗度。 */
    FOOD("food"),
    /** 藥水效果。 */
    POTION_EFFECTS("potion-effects");

    private final String key;

    InventoryAspect(String key) {
        this.key = key;
    }

    /** config 中使用的名稱。 */
    public String key() {
        return key;
    }

    public static Optional<InventoryAspect> fromKey(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String k = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (InventoryAspect a : values()) {
            if (a.key.equals(k)) {
                return Optional.of(a);
            }
        }
        return Optional.empty();
    }
}
