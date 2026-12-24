package dev.foila.rpg.bag;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.UUID;

/** 提袋介面的持有者，用來辨認「這是哪個提袋的介面」。 */
public final class BagHolder implements InventoryHolder {

    private final UUID bagId;
    private final UUID viewer;
    private final BagType type;
    private Inventory inventory;

    public BagHolder(UUID bagId, UUID viewer, BagType type) {
        this.bagId = bagId;
        this.viewer = viewer;
        this.type = type;
    }

    /** 開著的這個提袋的種類（決定能不能收其他提袋）。 */
    public BagType type() {
        return type;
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
