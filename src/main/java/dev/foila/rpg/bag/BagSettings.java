package dev.foila.rpg.bag;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 提袋系統設定（config.yml 的 {@code bags}，讀取見 {@link BagConfig}）。
 *
 * @param enabled       是否啟用
 * @param saveTicks     打開期間，變動後多久寫一次玩家存檔與資料庫（tick）
 * @param types         提袋種類
 * @param denyMaterials 不可放進提袋的物品材質（大寫 Material 名稱）；提袋放提袋見 {@link BagType#holds()}
 */
public record BagSettings(boolean enabled, int saveTicks, Map<String, BagType> types, Set<String> denyMaterials) {

    public static final BagSettings DISABLED = new BagSettings(false, 20, Map.of(), Set.of());

    public BagSettings {
        types = Map.copyOf(types);
        denyMaterials = Set.copyOf(denyMaterials);
    }

    public Optional<BagType> type(String id) {
        return Optional.ofNullable(id == null ? null : types.get(id));
    }
}
