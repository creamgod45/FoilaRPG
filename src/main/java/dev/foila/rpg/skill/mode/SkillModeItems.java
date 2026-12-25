package dev.foila.rpg.skill.mode;

import dev.foila.rpg.config.SkillIconSettings;
import dev.foila.rpg.core.SkillTree;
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
import java.util.Locale;

/**
 * 技能模式放在快捷欄的物品：1～8 格的技能圖示、空格、第 9 格的技能模式物品。
 * 每一件都帶 {@code foilarpg:skill_mode} 標記（PDC），只在技能模式中存在；在任何其他地方看到都直接移除（不能拿出去用）。
 */
public final class SkillModeItems {

    public static final String MODE = "mode";
    public static final String ICON = "icon";
    public static final String EMPTY = "empty";

    private final NamespacedKey key;
    private final SkillIconSettings icons;
    private final Material material;

    public SkillModeItems(Plugin plugin, SkillIconSettings icons) {
        this.key = new NamespacedKey(plugin, "skill_mode");
        this.icons = icons;
        Material m = Material.matchMaterial(icons.material());
        this.material = m == null || !m.isItem() ? Material.KNOWLEDGE_BOOK : m;
    }

    public SkillIconSettings icons() {
        return icons;
    }

    /** 這件物品是不是技能模式的物品。 */
    public boolean isMarker(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.STRING);
    }

    /** 第 9 格：技能模式物品。 */
    public ItemStack modeItem() {
        return build(icons.modeItem(), MODE, 1, "技能模式", NamedTextColor.GOLD, List.of(
                "按快捷欄 1～8 施放技能",
                "再按 F 回到一般模式（背包會還原）",
                "模式中不能撿東西、丟東西、交易、開介面或用指令"), false);
    }

    /** 技能列第 slot 格（0 起算）的技能圖示；{@code cooldownLeft} 秒 > 0 時數量顯示剩餘秒數。 */
    public ItemStack skillIcon(int slot, SkillTree.Skill skill, double cooldownLeft) {
        List<String> lore = new ArrayList<>();
        lore.add(skill.type() == SkillTree.Type.ULTIMATE ? "終極技能" : "主動技能");
        if (skill.active() != null) {
            lore.add(String.format(Locale.ROOT, "消耗 %.0f　冷卻 %.0f 秒", skill.active().cost(),
                    skill.active().cooldownSeconds()));
        }
        if (!skill.description().isEmpty()) {
            lore.add(skill.description());
        }
        boolean ready = cooldownLeft <= 0;
        lore.add(ready ? "按 " + (slot + 1) + " 施放" : String.format(Locale.ROOT, "冷卻中，還有 %.1f 秒", cooldownLeft));
        int amount = ready ? 1 : (int) Math.min(99, Math.max(1, Math.ceil(cooldownLeft)));
        return build(icons.modelOf(skill.id()), ICON, amount, (slot + 1) + "　" + skill.name(),
                ready ? NamedTextColor.GREEN : NamedTextColor.GRAY, lore, ready);
    }

    /** 技能列空格。 */
    public ItemStack emptyIcon(int slot) {
        return build(icons.emptySlot(), EMPTY, 1, (slot + 1) + "　（空）", NamedTextColor.DARK_GRAY,
                List.of("用 /foila bind " + (slot + 1) + " <技能> 或技能樹選單放技能", "（離開技能模式後才能設定）"),
                false);
    }

    /** 圖示顯示的數量（冷卻秒數），供比較是否需要更新。 */
    public static int amountFor(double cooldownLeft) {
        return cooldownLeft <= 0 ? 1 : (int) Math.min(99, Math.max(1, Math.ceil(cooldownLeft)));
    }

    private ItemStack build(int model, String kind, int amount, String name, TextColor color, List<String> lore,
                            boolean glint) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        List<Component> lines = new ArrayList<>();
        for (String l : lore) {
            lines.add(Component.text(l, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        }
        meta.lore(lines);
        if (model > 0) {
            meta.setCustomModelData(model);
        }
        meta.setMaxStackSize(99);
        meta.setEnchantmentGlintOverride(glint);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, kind);
        item.setItemMeta(meta);
        item.setAmount(Math.max(1, amount));
        return item;
    }
}
