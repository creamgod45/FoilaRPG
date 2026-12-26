package dev.foila.rpg.accessory;

import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.gear.GearItems;
import dev.foila.rpg.mythic.MythicItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 飾品物品：FoilaRPG 發的飾品在物品上記 {@code foilarpg:accessory}（飾品代號），名稱與說明由設定產生；
 * accessories.yml 寫了 mythic 的飾品，同名的 MythicMobs 物品也算這個飾品（物品長怎樣由 MythicMobs 決定）。
 * 屬性一律由 FoilaRPG 依設定計算，物品本身不帶原版屬性。
 */
public final class AccessoryItems {

    private static final Map<String, String> EFFECT_NAMES = Map.ofEntries(
            Map.entry("speed", "速度"), Map.entry("haste", "挖掘加速"), Map.entry("strength", "力量"),
            Map.entry("jump_boost", "跳躍提升"), Map.entry("regeneration", "回復"), Map.entry("resistance", "抗性"),
            Map.entry("fire_resistance", "抗火"), Map.entry("water_breathing", "水下呼吸"),
            Map.entry("night_vision", "夜視"), Map.entry("health_boost", "生命提升"), Map.entry("absorption", "吸收"),
            Map.entry("saturation", "飽和"), Map.entry("luck", "幸運"), Map.entry("slow_falling", "緩降"),
            Map.entry("conduit_power", "海靈之力"), Map.entry("dolphins_grace", "海豚的恩惠"),
            Map.entry("invisibility", "隱形"), Map.entry("hero_of_the_village", "村莊英雄"));

    private final NamespacedKey idKey;
    private final MythicItems mythic;
    private volatile AccessorySettings settings;

    public AccessoryItems(Plugin plugin, AccessorySettings settings, MythicItems mythic) {
        this.idKey = new NamespacedKey(plugin, "accessory");
        this.settings = settings;
        this.mythic = mythic;
    }

    public AccessorySettings settings() {
        return settings;
    }

    public void reload(AccessorySettings next) {
        this.settings = next;
    }

    /** 物品是哪一種飾品；不是飾品時 empty。 */
    public Optional<AccessorySettings.Def> read(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        AccessorySettings s = settings;
        String id = item.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
        if (id != null) {
            return Optional.ofNullable(s.defs().get(id));
        }
        boolean anyMythic = s.defs().values().stream().anyMatch(d -> !d.mythic().isBlank());
        if (!anyMythic) {
            return Optional.empty();
        }
        Optional<String> type = mythic.typeOf(item);
        if (type.isEmpty()) {
            return Optional.empty();
        }
        return s.defs().values().stream().filter(d -> d.mythic().equals(type.get())).findFirst();
    }

    /** 產生飾品物品：設定了 mythic 的由 MythicMobs 產生，沒有就用 FoilaRPG 自己的樣子。 */
    public Optional<ItemStack> create(AccessorySettings.Def d) {
        if (!d.mythic().isBlank()) {
            return mythic.create(d.mythic(), 1);
        }
        Material m = Material.matchMaterial(d.material());
        ItemStack item = new ItemStack(m == null ? Material.GOLD_NUGGET : m);
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, d.id());
        meta.displayName(Component.text(d.name(), NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.ITALIC, false));
        meta.lore(describe(d));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        meta.setMaxStackSize(1);
        if (d.modelData() > 0) {
            meta.setCustomModelData(d.modelData());
        }
        item.setItemMeta(meta);
        return Optional.of(item);
    }

    /** 飾品的說明（類別、需求等級、屬性、藥水效果、自訂說明）。 */
    public List<Component> describe(AccessorySettings.Def d) {
        List<Component> lore = new ArrayList<>();
        String type = settings.types().getOrDefault(d.type(), d.type());
        lore.add(line("飾品・" + type + (d.level() > 0 ? "　需求等級 " + d.level() : ""), NamedTextColor.LIGHT_PURPLE));
        for (StatModifier m : d.stats()) {
            lore.add(line(GearItems.describe(m, 1.0), NamedTextColor.WHITE));
        }
        for (AccessorySettings.Effect e : d.effects()) {
            lore.add(line("✦ " + effectName(e.type()) + " " + roman(e.amplifier() + 1), NamedTextColor.AQUA));
        }
        for (String l : d.lore()) {
            lore.add(line(l, NamedTextColor.GRAY));
        }
        if (d.unique()) {
            lore.add(line("同時只能戴一個", NamedTextColor.GRAY));
        }
        lore.add(line("只在 RPG 世界生效・在飾品欄（/foilaacc）戴上", NamedTextColor.DARK_GRAY));
        return lore;
    }

    public static String effectName(String type) {
        return EFFECT_NAMES.getOrDefault(type, type);
    }

    static String roman(int n) {
        return switch (n) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            default -> String.valueOf(n);
        };
    }

    static Component line(String text, TextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
