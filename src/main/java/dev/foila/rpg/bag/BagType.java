package dev.foila.rpg.bag;

import java.util.Set;

/**
 * 一種提袋（config.yml 的 {@code bags.types.<id>}）。
 *
 * @param id       種類代號（也寫在物品上與資料庫裡）
 * @param name     顯示名稱
 * @param material 物品材質（Bukkit Material 名稱）
 * @param rows     容量列數（每列 9 格，1 到 6）
 * @param groups   可以打開的世界群組；空集合 = 任何群組都可以
 * @param model    物品模型（item_model，例如 {@code foila:bag_small}，對應材質包 assets/foila/items/bag_small.json）；
 *                 空字串 = 不設定，顯示原本的材質
 * @param holds    可以放進這種提袋的其他提袋種類（例如大背包可以放小背包）；空集合 = 不收任何提袋。
 *                 設定檢查保證只有一層：被收的種類自己不能再收提袋，也不能收自己
 */
public record BagType(String id, String name, String material, int rows, Set<String> groups, String model,
                      Set<String> holds) {

    public BagType {
        groups = Set.copyOf(groups);
        model = model == null ? "" : model;
        holds = holds == null ? Set.of() : Set.copyOf(holds);
    }

    public BagType(String id, String name, String material, int rows, Set<String> groups, String model) {
        this(id, name, material, rows, groups, model, Set.of());
    }

    public BagType(String id, String name, String material, int rows, Set<String> groups) {
        this(id, name, material, rows, groups, "", Set.of());
    }

    /** 這種提袋收不收 {@code innerType} 種類的提袋。 */
    public boolean canHold(String innerType) {
        return innerType != null && !innerType.equals(id) && holds.contains(innerType);
    }

    public int size() {
        return rows * 9;
    }

    public boolean allowedIn(String group) {
        return groups.isEmpty() || groups.contains(group);
    }
}
