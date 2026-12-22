package dev.foila.rpg.bag;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** 管理員唯讀查看提袋內容的介面（不上鎖，所有點擊與拖曳都會被取消）。 */
public final class BagViewOnlyHolder implements InventoryHolder {

    private Inventory inventory;

    void bind(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
