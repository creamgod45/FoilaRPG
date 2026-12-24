package dev.foila.rpg.gear;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.plugin.Plugin;

/** 換手持物品、關背包、交換主副手後的下一個 tick 重新檢查穿戴（其餘情況由每秒檢查補上）。 */
public final class GearListener implements Listener {

    private final Plugin plugin;
    private final EquipmentService equipment;

    public GearListener(Plugin plugin, EquipmentService equipment) {
        this.plugin = plugin;
        this.equipment = equipment;
    }

    private void later(Player p) {
        p.getScheduler().run(plugin, t -> equipment.check(p), null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        later(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        later(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player p) {
            later(p);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        equipment.forget(event.getPlayer().getUniqueId());
    }
}
