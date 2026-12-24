package dev.foila.rpg.inventory;

import dev.foila.rpg.world.WorldGroups;
import dev.foila.rpg.world.WorldGroupsRef;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 依世界分割背包的設定（config.yml 的 {@code world-inventories}，讀取見 {@link WorldInventoryConfig}）。
 *
 * <p>哪個世界屬於哪個背包群組由 {@code world-groups} 決定（見 {@link WorldGroups}），與貨幣共用同一份，
 * 重新載入（/foilagroups reload）後立即生效。同群組的世界共用一份背包，不同群組各自獨立。
 *
 * @param enabled                   是否啟用
 * @param groups                    目前生效的世界分組
 * @param separate                  每個群組各自一份的項目；其餘項目共用
 * @param savePlayerFileAfterSwitch 切換後立即寫入玩家存檔（讓切換結果先落地，再寫資料庫）
 * @param safetyCheckSeconds        每隔幾秒檢查一次線上玩家所在群組（補漏掉的事件，也讓重新載入的分組生效）；0 = 關閉
 */
public record WorldInventorySettings(
        boolean enabled,
        Supplier<WorldGroups> groups,
        Set<InventoryAspect> separate,
        boolean savePlayerFileAfterSwitch,
        int safetyCheckSeconds
) {

    /** 群組名稱：小寫英數、底線、連字號，1 到 32 字（也用在資料庫與玩家資料的鍵）。 */
    public static final Pattern GROUP_ID = WorldGroups.GROUP_ID;

    public static final WorldInventorySettings DISABLED = new WorldInventorySettings(false, "default", Map.of(),
            true, EnumSet.allOf(InventoryAspect.class), true, 5);

    public WorldInventorySettings {
        separate = separate.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(separate));
    }

    /** 只用完整世界名稱的分組（舊寫法，測試用）。 */
    public WorldInventorySettings(boolean enabled, String defaultGroup, Map<String, String> worldToGroup,
                                  boolean includeDimensions, Set<InventoryAspect> separate,
                                  boolean savePlayerFileAfterSwitch, int safetyCheckSeconds) {
        this(enabled, WorldGroupsRef.of(WorldGroups.exact(defaultGroup, worldToGroup, includeDimensions)), separate,
                savePlayerFileAfterSwitch, safetyCheckSeconds);
    }

    /** 世界所屬的背包群組。 */
    public String groupOf(String worldName) {
        return groups.get().inventoryGroupOf(worldName);
    }

    /** 沒有歸類的世界所屬的背包群組。 */
    public String defaultGroup() {
        return groups.get().defaultInventory();
    }
}
