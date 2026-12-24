package dev.foila.rpg.bag;

import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 提袋的事件：右鍵打開、介面內的防複製檢查、關閉時寫回、登入補寫。
 *
 * <p>提袋介面開著時，任何牽涉提袋物品的操作都會被取消（點擊、數字鍵交換、副手交換、拖曳、丟出），
 * 所以開著的提袋不會被丟出、放進自己或其他提袋。禁止的材質不能放進提袋。
 */
public final class BagListener implements Listener {

    private final Plugin plugin;
    private final BagService service;
    private final BagItems items;

    public BagListener(Plugin plugin, BagService service, BagItems items) {
        this.plugin = plugin;
        this.service = service;
        this.items = items;
    }

    public PaperBagViewer wrap(Player p) {
        return new PaperBagViewer(plugin, p, items);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        service.onJoin(wrap(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !items.isBag(event.getItem())) {
            if (event.getHand() == EquipmentSlot.OFF_HAND && items.isBag(event.getItem())) {
                event.setCancelled(true); // 副手的提袋不做任何事（避免被當成一般物品使用）
            }
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            event.setCancelled(true);
            refreshModel(event.getPlayer());
            service.open(wrap(event.getPlayer()));
        } else if (event.getAction() == Action.LEFT_CLICK_BLOCK || event.getAction() == Action.LEFT_CLICK_AIR) {
            // 左鍵照常（挖掘、攻擊）
        } else {
            event.setCancelled(true);
        }
    }

    /** 手上的舊提袋（材質包加入背包圖之前發的）換上設定的模型。在玩家自己的執行緒上呼叫。 */
    private void refreshModel(Player player) {
        ItemStack hand = player.getInventory().getItemInMainHand();
        items.read(hand).flatMap(h -> service.settings().type(h.type())).ifPresent(type -> {
            if (items.refreshModel(hand, type)) {
                player.getInventory().setItemInMainHand(hand);
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (items.isBag(event.getItemInHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCraft(PrepareItemCraftEvent event) {
        for (ItemStack it : event.getInventory().getMatrix()) {
            if (items.isBag(it)) {
                event.getInventory().setResult(null); // 提袋不能拿去合成（會被吃掉）
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder(false) instanceof BagViewOnlyHolder) {
            event.setCancelled(true); // 管理員唯讀查看
            return;
        }
        if (!(top.getHolder(false) instanceof BagHolder holder)) {
            return;
        }
        HumanEntity who = event.getWhoClicked();
        if (!(who instanceof Player player) || !holder.viewer().equals(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (involvesBag(event, player) || putsDeniedIntoBag(event, top, player)) {
            event.setCancelled(true);
            return;
        }
        service.changed(wrap(player));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder(false) instanceof BagViewOnlyHolder) {
            event.setCancelled(true);
            return;
        }
        if (!(top.getHolder(false) instanceof BagHolder)) {
            return;
        }
        ItemStack dragged = event.getOldCursor();
        boolean touchesTop = event.getRawSlots().stream().anyMatch(s -> s < top.getSize());
        if (items.isBag(dragged) || (touchesTop && denied(dragged))) {
            event.setCancelled(true);
            return;
        }
        if (event.getWhoClicked() instanceof Player player) {
            service.changed(wrap(player));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        Inventory top = event.getInventory();
        if (!(top.getHolder(false) instanceof BagHolder holder) || !(event.getPlayer() instanceof Player player)) {
            return;
        }
        service.close(wrap(player), holder.bagId(), PaperBagViewer.serialize(top.getContents()));
    }

    private boolean involvesBag(InventoryClickEvent e, Player player) {
        if (items.isBag(e.getCurrentItem()) || items.isBag(e.getCursor())) {
            return true;
        }
        if (e.getClick() == ClickType.NUMBER_KEY && e.getHotbarButton() >= 0
                && items.isBag(player.getInventory().getItem(e.getHotbarButton()))) {
            return true;
        }
        if (e.getClick() == ClickType.SWAP_OFFHAND && items.isBag(player.getInventory().getItemInOffHand())) {
            return true;
        }
        return e.getAction() == InventoryAction.COLLECT_TO_CURSOR && items.isBag(e.getCursor());
    }

    /** 這次點擊會不會把禁止的物品放進提袋。 */
    private boolean putsDeniedIntoBag(InventoryClickEvent e, Inventory top, Player player) {
        if (service.settings().denyMaterials().isEmpty()) {
            return false;
        }
        boolean clickedTop = e.getRawSlot() >= 0 && e.getRawSlot() < top.getSize();
        if (clickedTop && denied(e.getCursor())) {
            return true;
        }
        if (clickedTop && e.getClick() == ClickType.NUMBER_KEY && e.getHotbarButton() >= 0
                && denied(player.getInventory().getItem(e.getHotbarButton()))) {
            return true;
        }
        if (clickedTop && e.getClick() == ClickType.SWAP_OFFHAND && denied(player.getInventory().getItemInOffHand())) {
            return true;
        }
        return !clickedTop && e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY && denied(e.getCurrentItem());
    }

    private boolean denied(ItemStack it) {
        return it != null && !it.getType().isAir()
                && service.settings().denyMaterials().contains(it.getType().name());
    }
}
