package dev.foila.rpg.bag;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 提袋物品：物品上只有編號與種類（PDC），內容在資料庫。 */
public final class BagItems {

    private final NamespacedKey idKey;
    private final NamespacedKey typeKey;

    public BagItems(Plugin plugin) {
        this.idKey = new NamespacedKey(plugin, "bag_id");
        this.typeKey = new NamespacedKey(plugin, "bag_type");
    }

    public ItemStack create(BagType type, UUID bagId) {
        Material m = Material.matchMaterial(type.material());
        ItemStack item = new ItemStack(m == null ? Material.LEATHER : m);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(type.name(), NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                Component.text("右鍵打開，容量 " + type.size() + " 格", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("編號 " + bagId.toString().substring(0, 8), NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
        meta.setMaxStackSize(1);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(idKey, PersistentDataType.STRING, bagId.toString());
        pdc.set(typeKey, PersistentDataType.STRING, type.id());
        item.setItemMeta(meta);
        return item;
    }

    /** 物品是提袋時回傳編號與種類。 */
    public Optional<BagService.HeldBag> read(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        String id = pdc.get(idKey, PersistentDataType.STRING);
        if (id == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new BagService.HeldBag(UUID.fromString(id),
                    pdc.getOrDefault(typeKey, PersistentDataType.STRING, "")));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public boolean isBag(ItemStack item) {
        return read(item).isPresent();
    }
}
