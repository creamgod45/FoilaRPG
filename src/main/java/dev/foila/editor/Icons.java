package dev.foila.editor;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/** 選單圖示（名稱與說明都不是斜體，隱藏原版屬性說明）。 */
public final class Icons {

    private Icons() {
    }

    public static ItemStack of(Material material, String name, String... lore) {
        return of(material, name, Theme.NAME, List.of(lore));
    }

    public static ItemStack of(Material material, String name, TextColor color, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Theme.plain(name, color));
        List<Component> lines = new ArrayList<>();
        for (String l : lore) {
            lines.add(Theme.plain(l, Theme.TEXT));
        }
        meta.lore(lines);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    public static ItemStack filler() {
        return of(Material.GRAY_STAINED_GLASS_PANE, " ");
    }

    public static ItemStack back() {
        return of(Material.ARROW, "返回", "回到上一層");
    }

    public static ItemStack close() {
        return of(Material.BARRIER, "關閉");
    }

    public static ItemStack prev() {
        return of(Material.SPECTRAL_ARROW, "上一頁");
    }

    public static ItemStack next() {
        return of(Material.SPECTRAL_ARROW, "下一頁");
    }
}
