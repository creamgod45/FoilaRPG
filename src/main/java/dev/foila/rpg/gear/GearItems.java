package dev.foila.rpg.gear;

import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.core.gear.AffixDef;
import dev.foila.rpg.core.gear.GearData;
import dev.foila.rpg.core.gear.GearRarity;
import dev.foila.rpg.core.gear.GearRules;
import dev.foila.rpg.core.gear.GearTemplate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 裝備物品：資料存在物品的 PersistentDataContainer，名稱與說明（lore）每次改資料時重畫。
 * 物品本身不帶原版屬性修飾，屬性一律由 FoilaRPG 依資料計算。
 */
public final class GearItems {

    private final NamespacedKey template;
    private final NamespacedKey rarity;
    private final NamespacedKey affixes;
    private final NamespacedKey enhance;
    private final NamespacedKey serial;

    public GearItems(Plugin plugin) {
        this.template = new NamespacedKey(plugin, "gear_template");
        this.rarity = new NamespacedKey(plugin, "gear_rarity");
        this.affixes = new NamespacedKey(plugin, "gear_affixes");
        this.enhance = new NamespacedKey(plugin, "gear_enhance");
        this.serial = new NamespacedKey(plugin, "gear_serial");
    }

    /** 讀取裝備資料；不是 FoilaRPG 裝備時回傳 empty。 */
    public Optional<GearData> read(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        String t = pdc.get(template, PersistentDataType.STRING);
        if (t == null) {
            return Optional.empty();
        }
        UUID id;
        try {
            id = UUID.fromString(pdc.getOrDefault(serial, PersistentDataType.STRING, new UUID(0, 0).toString()));
        } catch (IllegalArgumentException ex) {
            id = new UUID(0, 0);
        }
        return Optional.of(new GearData(t, pdc.getOrDefault(rarity, PersistentDataType.STRING, ""),
                GearData.decodeAffixes(pdc.get(affixes, PersistentDataType.STRING)),
                Math.max(0, pdc.getOrDefault(enhance, PersistentDataType.INTEGER, 0)), id));
    }

    /** 比對用的簽章（樣板、稀有度、詞綴、強化）；不是裝備時是空字串。 */
    public String signature(ItemStack item) {
        return read(item).map(d -> d.template() + "|" + d.rarity() + "|" + d.encodeAffixes() + "|" + d.enhance())
                .orElse("");
    }

    /** 建立新的裝備物品。 */
    public ItemStack create(GearTemplate t, GearData data, GearRules rules) {
        Material mat = Material.matchMaterial(t.material());
        ItemStack item = new ItemStack(mat == null ? Material.STONE : mat);
        write(item, t, data, rules);
        return item;
    }

    /** 寫入資料並重畫名稱與說明。 */
    public void write(ItemStack item, GearTemplate t, GearData data, GearRules rules) {
        ItemMeta meta = item.getItemMeta();
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(template, PersistentDataType.STRING, data.template());
        pdc.set(rarity, PersistentDataType.STRING, data.rarity());
        pdc.set(affixes, PersistentDataType.STRING, data.encodeAffixes());
        pdc.set(enhance, PersistentDataType.INTEGER, data.enhance());
        pdc.set(serial, PersistentDataType.STRING, data.serial().toString());

        GearRarity r = rules.rarity(data.rarity()).orElse(rules.rarities().get(0));
        TextColor color = NamedTextColor.NAMES.value(r.color().toLowerCase(Locale.ROOT));
        if (color == null) {
            color = NamedTextColor.WHITE;
        }
        meta.displayName(Component.text(t.name() + (data.enhance() > 0 ? " +" + data.enhance() : ""), color)
                .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        lore.add(line(r.name() + "・" + t.slot().displayName() + "　需求等級 " + t.level(), color));
        double scale = 1.0 + rules.bonusPerLevel() * data.enhance();
        for (StatModifier m : t.base()) {
            lore.add(line(describe(m, scale), NamedTextColor.WHITE));
        }
        for (GearData.Affix a : data.affixes()) {
            AffixDef def = rules.affixes().get(a.id());
            String name = def == null ? a.id() : def.name();
            lore.add(line("◆ " + name + "　" + describe(new StatModifier(a.stat(), a.op(), a.amount()), scale),
                    NamedTextColor.AQUA));
        }
        lore.add(line("強化 +" + data.enhance() + " / " + rules.maxEnhance()
                + (data.enhance() > 0 ? "（屬性 +" + Math.round((scale - 1) * 100) + "%）" : ""), NamedTextColor.GRAY));
        meta.lore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        if (t.modelData() > 0) {
            meta.setCustomModelData(t.modelData());
        }
        item.setItemMeta(meta);
    }

    private static Component line(String text, TextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    /** 例如「+3 物理防禦」、「+10% 近戰攻擊」。 */
    public static String describe(StatModifier m, double scale) {
        double v = m.amount() * scale;
        String name = m.primary().map(PrimaryAttribute::displayName)
                .or(() -> m.derived().map(DerivedStat::displayName)).orElse(m.stat());
        boolean percent = m.operation() == StatModifier.Operation.SCALAR || isRatio(m.stat());
        String num = percent ? fmt(v * 100) + "%" : fmt(v);
        return (v >= 0 ? "+" : "") + num + " " + name;
    }

    /** 以比例表示的衍生數值（暴擊率、增傷、減傷…），加法時也顯示成百分比。 */
    private static boolean isRatio(String stat) {
        return switch (stat.toLowerCase(Locale.ROOT)) {
            case "crit_rate", "damage_bonus", "damage_reduction", "ranged_bonus", "cooldown_reduction", "drop_rate" -> true;
            default -> false;
        };
    }

    private static String fmt(double v) {
        return Math.abs(v - Math.rint(v)) < 1e-6 ? String.valueOf((long) Math.rint(v))
                : String.format(Locale.ROOT, "%.1f", v);
    }
}
