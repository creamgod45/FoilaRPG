package dev.foila.rpg.bag;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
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
 * <p>提袋介面開著時，任何牽涉「開著的這個提袋」的操作都會被取消（點擊、數字鍵交換、副手交換、拖曳、丟出；
 * 用編號比對，所以複製出來的同編號物品也一樣），開著的提袋不會被移動、丟出或放進自己。
 * 其他提袋只有在開著的提袋種類收這種提袋時（{@code holds-bags}，預設大背包收小背包）才能放進去，
 * 拿出來一律可以。設定保證只有一層（被收的種類不能再收提袋）。禁止的材質不能放進提袋。
 *
 * <p>放進去的提袋只是一個帶編號的物品，它的內容仍在資料庫、用自己的鎖，所以不會因為被放進另一個提袋而被複製；
 * 提袋只能拿在主手打開，放在別的提袋裡時打不開。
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
        if (touchesOpenBag(event, player, holder)) {
            event.setCancelled(true);
            return;
        }
        ItemStack incoming = bagGoingIn(event, top, player);
        if (incoming != null && !canNest(holder, incoming)) {
            event.setCancelled(true);
            player.sendMessage(Component.text(nestRefusal(holder, incoming), NamedTextColor.YELLOW));
            return;
        }
        if (putsDeniedIntoBag(event, top, player)) {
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
        if (!(top.getHolder(false) instanceof BagHolder holder)) {
            return;
        }
        ItemStack dragged = event.getOldCursor();
        boolean touchesTop = event.getRawSlots().stream().anyMatch(s -> s < top.getSize());
        if (isOpenBag(dragged, holder) || (touchesTop && denied(dragged))) {
            event.setCancelled(true);
            return;
        }
        if (touchesTop && items.isBag(dragged) && !canNest(holder, dragged)) {
            event.setCancelled(true);
            event.getWhoClicked().sendMessage(Component.text(nestRefusal(holder, dragged), NamedTextColor.YELLOW));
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

    /** 物品是不是開著的這個提袋（同編號的複製品也算）。 */
    private boolean isOpenBag(ItemStack it, BagHolder holder) {
        return items.read(it).map(h -> h.bagId().equals(holder.bagId())).orElse(false);
    }

    /** 這次點擊會不會動到開著的提袋本身（點到、拿在游標上、數字鍵或副手交換到它）。 */
    private boolean touchesOpenBag(InventoryClickEvent e, Player player, BagHolder holder) {
        if (isOpenBag(e.getCurrentItem(), holder) || isOpenBag(e.getCursor(), holder)) {
            return true;
        }
        if (e.getClick() == ClickType.NUMBER_KEY && e.getHotbarButton() >= 0
                && isOpenBag(player.getInventory().getItem(e.getHotbarButton()), holder)) {
            return true;
        }
        if (e.getClick() == ClickType.SWAP_OFFHAND && isOpenBag(player.getInventory().getItemInOffHand(), holder)) {
            return true;
        }
        // 雙擊收集到游標：提袋不能疊，不需要這個操作，一律擋掉比較單純
        return e.getAction() == InventoryAction.COLLECT_TO_CURSOR && items.isBag(e.getCursor());
    }

    /** 這次點擊會放進提袋介面的提袋物品；沒有就回傳 null。 */
    private ItemStack bagGoingIn(InventoryClickEvent e, Inventory top, Player player) {
        boolean clickedTop = e.getRawSlot() >= 0 && e.getRawSlot() < top.getSize();
        if (clickedTop) {
            if (items.isBag(e.getCursor())) {
                return e.getCursor();
            }
            if (e.getClick() == ClickType.NUMBER_KEY && e.getHotbarButton() >= 0) {
                ItemStack hot = player.getInventory().getItem(e.getHotbarButton());
                return items.isBag(hot) ? hot : null;
            }
            if (e.getClick() == ClickType.SWAP_OFFHAND) {
                ItemStack off = player.getInventory().getItemInOffHand();
                return items.isBag(off) ? off : null;
            }
            return null;
        }
        if (e.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY && items.isBag(e.getCurrentItem())) {
            return e.getCurrentItem();
        }
        return null;
    }

    /** 開著的提袋收不收這個提袋（只看種類；同編號已在前面擋掉）。 */
    private boolean canNest(BagHolder holder, ItemStack bag) {
        return items.read(bag).map(h -> !h.bagId().equals(holder.bagId()) && holder.type().canHold(h.type()))
                .orElse(false);
    }

    private String nestRefusal(BagHolder holder, ItemStack bag) {
        String inner = items.read(bag).flatMap(h -> service.settings().type(h.type())).map(BagType::name)
                .orElse("這個提袋");
        if (holder.type().holds().isEmpty()) {
            return holder.type().name() + "不能放提袋";
        }
        return inner + "不能放進" + holder.type().name();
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
