package dev.foila.rpg.inventory;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 依世界分割背包的設定（config.yml 的 {@code world-inventories}，讀取見 {@link WorldInventoryConfig}）。
 *
 * <p>每個世界都屬於一個群組：明確列在 {@code groups} 的世界歸該群組；
 * {@code include-dimensions} 開啟時，沒列出的 {@code X_nether}、{@code X_the_end} 跟著 {@code X}；
 * 其餘世界歸 {@code default-group}。同群組的世界共用一份，不同群組各自獨立。
 *
 * @param enabled                  是否啟用
 * @param defaultGroup             沒列出的世界所屬的群組
 * @param worldToGroup             世界名稱（小寫）→ 群組
 * @param includeDimensions        沒列出的 {@code X_nether}／{@code X_the_end} 是否跟著 {@code X}
 * @param separate                 每個群組各自一份的項目；其餘項目共用
 * @param savePlayerFileAfterSwitch 切換後立即寫入玩家存檔（讓切換結果先落地，再寫資料庫）
 * @param safetyCheckSeconds       每隔幾秒檢查一次線上玩家所在群組（補漏掉的事件）；0 = 關閉
 */
public record WorldInventorySettings(
        boolean enabled,
        String defaultGroup,
        Map<String, String> worldToGroup,
        boolean includeDimensions,
        Set<InventoryAspect> separate,
        boolean savePlayerFileAfterSwitch,
        int safetyCheckSeconds
) {

    /** 群組名稱：小寫英數、底線、連字號，1 到 32 字（也用在資料庫與玩家資料的鍵）。 */
    public static final Pattern GROUP_ID = Pattern.compile("[a-z0-9_-]{1,32}");

    public static final WorldInventorySettings DISABLED = new WorldInventorySettings(false, "default", Map.of(),
            true, EnumSet.allOf(InventoryAspect.class), true, 5);

    public WorldInventorySettings {
        Map<String, String> m = new LinkedHashMap<>();
        worldToGroup.forEach((w, g) -> m.put(w.toLowerCase(Locale.ROOT), g));
        worldToGroup = Collections.unmodifiableMap(m);
        separate = separate.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(separate));
    }

    /** 世界所屬的群組。 */
    public String groupOf(String worldName) {
        String w = worldName.toLowerCase(Locale.ROOT);
        String g = worldToGroup.get(w);
        if (g != null) {
            return g;
        }
        if (includeDimensions) {
            for (String suffix : new String[]{"_nether", "_the_end"}) {
                if (w.endsWith(suffix) && w.length() > suffix.length()) {
                    String parent = worldToGroup.get(w.substring(0, w.length() - suffix.length()));
                    if (parent != null) {
                        return parent;
                    }
                }
            }
        }
        return defaultGroup;
    }
}
