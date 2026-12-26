package dev.foila.rpg.accessory;

import dev.foila.editor.Editors;
import dev.foila.editor.Icons;
import dev.foila.editor.Menu;
import dev.foila.editor.Theme;
import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.gear.GearItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * 飾品欄（/foilaacc）：上面兩列是飾品欄位，點戴著的飾品就卸下；點自己背包裡的飾品就戴上
 * （同類的欄位有空就放空的，都滿了就跟第一格交換）。中間上方是目前生效的加成總表。
 */
public final class AccessoryMenu {

    private static final int[] SLOT_POS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25};

    private final Editors editors;
    private final AccessoryService service;
    private volatile Function<Player, Menu> parent = p -> null;

    public AccessoryMenu(Editors editors, AccessoryService service) {
        this.editors = editors;
        this.service = service;
    }

    public void setParent(Function<Player, Menu> parent) {
        this.parent = parent == null ? p -> null : parent;
    }

    public void open(Player p) {
        if (!service.settings().enabled()) {
            Theme.error(p, "飾品系統沒有啟用");
            return;
        }
        if (!service.usable(p)) {
            Theme.error(p, "飾品欄只在 RPG 世界能用");
            return;
        }
        if (service.snapshot(p).isEmpty()) {
            Theme.error(p, "飾品資料載入中，請稍後再試");
            service.tick(p);
            return;
        }
        editors.open(p, menu(p));
    }

    private Menu menu(Player p) {
        Map<String, ItemStack> worn = service.snapshot(p).orElse(Map.of());
        List<AccessorySettings.Slot> slots = service.settings().slots();
        Menu.Builder b = Menu.builder("飾品欄", 5).parent(parent.apply(p));
        b.button(4, () -> summary(p, worn), c -> { });
        for (int i = 0; i < slots.size() && i < SLOT_POS.length; i++) {
            AccessorySettings.Slot s = slots.get(i);
            ItemStack it = worn.get(s.id());
            b.button(SLOT_POS[i], () -> it == null ? empty(s) : wornIcon(p, s, it), c -> {
                if (it != null) {
                    service.unequip(c.player(), s.id(), () -> editors.open(c.player(), menu(c.player())));
                }
            });
        }
        b.button(40, Icons.of(Material.BOOK, "怎麼用", Theme.NAME, List.of(
                "點下面背包裡的飾品：戴上",
                "點上面戴著的飾品：卸下回背包",
                "同類的欄位都滿了會跟第一格交換",
                "只在 RPG 世界生效，死亡不會掉",
                "需求等級沒到可以先戴，到等級才生效")), c -> { });
        b.onInventoryClick((c, slot) -> service.equip(c.player(), slot, () -> editors.open(c.player(), menu(c.player()))));
        return b.build();
    }

    private ItemStack empty(AccessorySettings.Slot s) {
        Material m = Optional.ofNullable(Material.matchMaterial(s.icon())).orElse(Material.GRAY_STAINED_GLASS_PANE);
        return Icons.of(m, s.name() + "（空）", Theme.TEXT, List.of("點背包裡的" + typeName(s.type()) + "戴上"));
    }

    private String typeName(String type) {
        return service.settings().types().getOrDefault(type, type);
    }

    private ItemStack wornIcon(Player p, AccessorySettings.Slot s, ItemStack it) {
        ItemStack icon = it.clone();
        ItemMeta meta = icon.getItemMeta();
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
        }
        Optional<AccessorySettings.Def> d = service.items().read(it);
        lore.add(Component.empty());
        if (d.isEmpty()) {
            lore.add(AccessoryItems.line("這件飾品已經從設定拿掉，沒有效果", NamedTextColor.RED));
        } else if (!service.levelOk(p, d.get())) {
            lore.add(AccessoryItems.line("等級不足：" + d.get().level() + " 級才生效", NamedTextColor.RED));
        } else {
            lore.add(AccessoryItems.line("生效中", NamedTextColor.GREEN));
        }
        lore.add(AccessoryItems.line(s.name() + "・點一下卸下", NamedTextColor.YELLOW));
        meta.lore(lore);
        icon.setItemMeta(meta);
        return icon;
    }

    private ItemStack summary(Player p, Map<String, ItemStack> worn) {
        Map<String, double[]> add = new LinkedHashMap<>();
        Map<String, Integer> effects = new LinkedHashMap<>();
        int count = 0;
        for (ItemStack it : worn.values()) {
            Optional<AccessorySettings.Def> d = service.items().read(it);
            if (d.isEmpty() || !service.levelOk(p, d.get())) {
                continue;
            }
            count++;
            for (StatModifier m : d.get().stats()) {
                String k = m.stat().toLowerCase(java.util.Locale.ROOT) + "|" + m.operation();
                add.computeIfAbsent(k, x -> new double[1])[0] += m.amount();
            }
            for (AccessorySettings.Effect e : d.get().effects()) {
                effects.merge(e.type(), e.amplifier(), Math::max);
            }
        }
        List<String> lore = new ArrayList<>();
        lore.add("生效中的飾品：" + count + " / " + worn.size());
        for (Map.Entry<String, double[]> e : add.entrySet()) {
            String[] parts = e.getKey().split("\\|");
            lore.add(GearItems.describe(new StatModifier(parts[0], StatModifier.Operation.valueOf(parts[1]),
                    e.getValue()[0]), 1.0));
        }
        for (Map.Entry<String, Integer> e : effects.entrySet()) {
            lore.add("✦ " + AccessoryItems.effectName(e.getKey()) + " " + AccessoryItems.roman(e.getValue() + 1));
        }
        if (add.isEmpty() && effects.isEmpty()) {
            lore.add("目前沒有加成");
        }
        return Icons.of(Material.NETHER_STAR, "飾品加成", Theme.NAME, lore);
    }
}
