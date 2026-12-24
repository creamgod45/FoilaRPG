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
 */
public record BagType(String id, String name, String material, int rows, Set<String> groups, String model) {

    public BagType {
        groups = Set.copyOf(groups);
        model = model == null ? "" : model;
    }

    public BagType(String id, String name, String material, int rows, Set<String> groups) {
        this(id, name, material, rows, groups, "");
    }

    public int size() {
        return rows * 9;
    }

    public boolean allowedIn(String group) {
        return groups.isEmpty() || groups.contains(group);
    }
}
