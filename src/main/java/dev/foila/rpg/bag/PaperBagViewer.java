package dev.foila.rpg.bag;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** {@link BagService.Viewer} 的 Paper／Folia 實作；提袋記錄放在玩家 PDC（與背包同一個玩家存檔）。 */
public final class PaperBagViewer implements BagService.Viewer {

    private static final byte[] EMPTY = new byte[0];

    private final Plugin plugin;
    private final Player player;
    private final BagItems items;
    private final NamespacedKey journalKey;

    public PaperBagViewer(Plugin plugin, Player player, BagItems items) {
        this.plugin = plugin;
        this.player = player;
        this.items = items;
        this.journalKey = new NamespacedKey(plugin, "bag_journal");
    }

    @Override
    public UUID uuid() {
        return player.getUniqueId();
    }

    @Override
    public String name() {
        return player.getName();
    }

    @Override
    public void runOnPlayerThread(Runnable task, Runnable retired) {
        if (player.getScheduler().run(plugin, t -> task.run(), retired) == null) {
            retired.run();
        }
    }

    @Override
    public void runLater(long ticks, Runnable task, Runnable retired) {
        if (player.getScheduler().runDelayed(plugin, t -> task.run(), retired, Math.max(1, ticks)) == null) {
            retired.run();
        }
    }

    @Override
    public Optional<BagService.HeldBag> heldBag() {
        return items.read(player.getInventory().getItemInMainHand());
    }

    @Override
    public String worldName() {
        return player.getWorld().getName();
    }

    @Override
    public Map<UUID, byte[]> journal() {
        Map<UUID, byte[]> out = new HashMap<>();
        PersistentDataContainer box = player.getPersistentDataContainer().get(journalKey, PersistentDataType.TAG_CONTAINER);
        if (box != null) {
            for (NamespacedKey k : box.getKeys()) {
                byte[] data = box.get(k, PersistentDataType.BYTE_ARRAY);
                if (data == null) {
                    continue;
                }
                try {
                    out.put(UUID.fromString(k.getKey()), data);
                } catch (IllegalArgumentException ignored) {
                    // 不是提袋編號的鍵：略過
                }
            }
        }
        return out;
    }

    @Override
    public void putJournal(UUID bagId, byte[] data) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        PersistentDataContainer box = pdc.get(journalKey, PersistentDataType.TAG_CONTAINER);
        if (box == null) {
            box = pdc.getAdapterContext().newPersistentDataContainer();
        }
        box.set(new NamespacedKey(plugin, bagId.toString()), PersistentDataType.BYTE_ARRAY, data);
        pdc.set(journalKey, PersistentDataType.TAG_CONTAINER, box);
    }

    @Override
    public void removeJournal(UUID bagId) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        PersistentDataContainer box = pdc.get(journalKey, PersistentDataType.TAG_CONTAINER);
        if (box == null) {
            return;
        }
        box.remove(new NamespacedKey(plugin, bagId.toString()));
        if (box.isEmpty()) {
            pdc.remove(journalKey);
        } else {
            pdc.set(journalKey, PersistentDataType.TAG_CONTAINER, box);
        }
    }

    @Override
    public void saveFile() {
        player.saveData();
    }

    @Override
    public boolean openView(UUID bagId, BagType type, List<byte[]> contents) {
        BagHolder holder = new BagHolder(bagId, player.getUniqueId(), type);
        Inventory inv = Bukkit.createInventory(holder, type.size(), Component.text(type.name(), NamedTextColor.DARK_GRAY));
        holder.bind(inv);
        ItemStack[] stacks = new ItemStack[type.size()];
        for (int i = 0; i < stacks.length && i < contents.size(); i++) {
            byte[] b = contents.get(i);
            stacks[i] = b.length == 0 ? null : ItemStack.deserializeBytes(b);
        }
        inv.setContents(stacks);
        return player.openInventory(inv) != null;
    }

    @Override
    public List<byte[]> viewContents(UUID bagId) {
        Inventory top = player.getOpenInventory().getTopInventory();
        if (!(top.getHolder(false) instanceof BagHolder h) || !h.bagId().equals(bagId)) {
            return null;
        }
        return serialize(top.getContents());
    }

    @Override
    public void message(String text) {
        player.sendMessage(Component.text(text, NamedTextColor.YELLOW));
    }

    @Override
    public String describe(List<byte[]> contents) {
        return describeItems(contents);
    }

    /** 內容的文字摘要：「格號:材質 x數量（名稱）」，空提袋為「（空）」。 */
    public static String describeItems(List<byte[]> contents) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < contents.size(); i++) {
            byte[] b = contents.get(i);
            if (b == null || b.length == 0) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(i).append(':');
            try {
                ItemStack it = ItemStack.deserializeBytes(b);
                sb.append(it.getType().name()).append(" x").append(it.getAmount());
                if (it.hasItemMeta() && it.getItemMeta().hasDisplayName()) {
                    sb.append("（").append(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                            .plainText().serialize(it.getItemMeta().displayName())).append("）");
                }
            } catch (RuntimeException ex) {
                sb.append("無法讀取的物品");
            }
        }
        return sb.isEmpty() ? "（空）" : sb.toString();
    }

    static List<byte[]> serialize(ItemStack[] contents) {
        List<byte[]> out = new ArrayList<>(contents.length);
        for (ItemStack it : contents) {
            out.add(it == null || it.getType().isAir() || it.getAmount() <= 0 ? EMPTY : it.serializeAsBytes());
        }
        return out;
    }
}
