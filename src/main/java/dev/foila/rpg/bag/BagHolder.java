package dev.foila.rpg.bag;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.UUID;

/** 提袋介面的持有者，用來辨認「這是哪個提袋的介面」。 */
public final class BagHolder implements InventoryHolder {

    private final UUID bagId;
    private final UUID viewer;
    private Inventory inventory;

    public BagHolder(UUID bagId, UUID viewer) {
        this.bagId = bagId;
        this.viewer = viewer;
    }

    public UUID bagId() {
        return bagId;
    }

    public UUID viewer() {
        return viewer;
    }

    void bind(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
