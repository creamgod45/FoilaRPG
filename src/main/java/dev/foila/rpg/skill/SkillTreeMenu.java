package dev.foila.rpg.skill;

import dev.foila.editor.Click;
import dev.foila.editor.Editors;
import dev.foila.editor.Icons;
import dev.foila.editor.Menu;
import dev.foila.editor.Theme;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.service.ProfileService;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 技能樹 GUI（/foila menu），共用編輯器函式庫的第一個使用者。
 * 第一層列出職業線上的每條分支；進入分支後，左鍵學技能、右鍵把主動技能放進技能列（再選 1 到 8 格）。
 */
public final class SkillTreeMenu {

    private final Editors editors;
    private final ProfileService profiles;

    public SkillTreeMenu(Editors editors, ProfileService profiles) {
        this.editors = editors;
        this.profiles = profiles;
    }

    /** 上一層（角色主選單）；技能樹第一層的「返回」回到這裡。 */
    private volatile java.util.function.Function<Player, Menu> parent = p -> null;

    public void setParent(java.util.function.Function<Player, Menu> parent) {
        this.parent = parent == null ? p -> null : parent;
    }

    public void open(Player p) {
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty() || opt.get().classId() == null) {
            Theme.error(p, "請先選擇職業：/foila class <職業>");
            return;
        }
        editors.open(p, branches(p));
    }

    private Menu branches(Player p) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).orElseThrow().snapshot();
        SkillTree tree = profiles.skills();
        Map<String, List<SkillTree.Skill>> byBranch = new LinkedHashMap<>();
        for (SkillTree.Skill k : tree.forLineage(profiles.lineage(p.getUniqueId()))) {
            byBranch.computeIfAbsent(k.classId() + ":" + k.branch(), x -> new ArrayList<>()).add(k);
        }
        Menu.Builder b = Menu.builder("技能樹（技能點 " + s.skillPoints() + "）", 3).parent(parent.apply(p));
        int slot = 10;
        for (Map.Entry<String, List<SkillTree.Skill>> e : byBranch.entrySet()) {
            if (slot > 16) {
                break;
            }
            SkillTree.Skill first = e.getValue().get(0);
            String cls = profiles.classes().find(first.classId()).map(RpgClass::name).orElse(first.classId());
            int invested = tree.pointsInBranch(first.classId(), first.branch(), s.unlocked());
            long learned = e.getValue().stream().filter(k -> s.unlocked().contains(k.id())).count();
            List<SkillTree.Skill> skills = e.getValue();
            b.button(slot++, Icons.of(Material.ENCHANTED_BOOK, cls + "・" + first.branch(), Theme.NAME,
                    List.of("已學 " + learned + " / " + skills.size() + "，投入 " + invested + " 點", "點一下查看")),
                    c -> c.editors().open(c.player(), branch(c.player(), skills, cls + "・" + first.branch())));
        }
        b.button(22, Icons.of(Material.BLAZE_POWDER, "技能列", Theme.NAME, loadoutLore(s)), c -> { });
        return b.build();
    }

    private List<String> loadoutLore(PlayerProfile.Snapshot s) {
        List<String> lore = new ArrayList<>();
        for (int i = 0; i < s.loadout().size(); i++) {
            String id = s.loadout().get(i);
            lore.add((i + 1) + "：" + (id.isEmpty() ? "－" : profiles.skills().find(id).map(SkillTree.Skill::name).orElse(id)));
        }
        lore.add("按 F 進入技能模式，快捷欄 1～8 施放");
        return lore;
    }

    private Menu branch(Player p, List<SkillTree.Skill> skills, String title) {
        Menu parent = branches(p);
        Menu.Builder b = Menu.builder(title, 6).parent(parent);
        // 每一層一列：第 1 層在第 1 列，依此類推
        Map<Integer, Integer> nextInRow = new LinkedHashMap<>();
        for (SkillTree.Skill k : skills) {
            int row = Math.min(4, k.tier() - 1);
            int col = nextInRow.merge(row, 1, Integer::sum) - 1;
            int slot = row * 9 + 2 + col * 2;
            if (slot >= 45) {
                continue;
            }
            b.button(slot, () -> icon(p, k), c -> clicked(c, k, skills, title));
        }
        return b.build();
    }

    private org.bukkit.inventory.ItemStack icon(Player p, SkillTree.Skill k) {
        PlayerProfile.Snapshot s = profiles.get(p.getUniqueId()).orElseThrow().snapshot();
        boolean learned = s.unlocked().contains(k.id());
        SkillTree.UnlockResult r = learned ? SkillTree.UnlockResult.ALREADY_UNLOCKED
                : profiles.skills().check(k, profiles.lineage(p.getUniqueId()), s.level(), s.unlocked(), s.skillPoints());
        Material m = learned ? (k.type().castable() ? Material.LIME_DYE : Material.EMERALD)
                : r == SkillTree.UnlockResult.OK ? Material.YELLOW_DYE : Material.GRAY_DYE;
        List<String> lore = new ArrayList<>();
        lore.add(switch (k.type()) {
            case PASSIVE -> "被動";
            case ACTIVE -> "主動";
            case ULTIMATE -> "終極（只能學一個）";
        } + "　第 " + k.tier() + " 層　消耗 " + k.cost() + " 點" + (k.minLevel() > 1 ? "　" + k.minLevel() + " 級" : ""));
        if (!k.description().isEmpty()) {
            lore.add(k.description());
        }
        if (k.active() != null) {
            lore.add(String.format(Locale.ROOT, "資源 %.0f　冷卻 %.0f 秒", k.active().cost(), k.active().cooldownSeconds()));
        }
        if (!k.requires().isEmpty()) {
            lore.add("前置：" + String.join("、", k.requires().stream()
                    .map(id -> profiles.skills().find(id).map(SkillTree.Skill::name).orElse(id)).toList()));
        }
        lore.add(learned ? (k.type().castable() ? "已學會：右鍵放進技能列" : "已學會")
                : r == SkillTree.UnlockResult.OK ? "左鍵學習" : "還不能學：" + reason(r));
        return Icons.of(m, k.name(), learned ? NamedTextColor.GREEN : Theme.NAME, lore);
    }

    private void clicked(Click c, SkillTree.Skill k, List<SkillTree.Skill> skills, String title) {
        Player p = c.player();
        PlayerProfile profile = profiles.get(p.getUniqueId()).orElse(null);
        if (profile == null) {
            return;
        }
        if (!profiles.modeProfile(p.getUniqueId()).skills()) {
            Theme.error(p, "這個世界不能學或設定技能，請回到 RPG 世界");
            return;
        }
        if (profile.unlocked().contains(k.id())) {
            if (!k.type().castable()) {
                return;
            }
            editors.choose(p, "把「" + k.name() + "」放到第幾格", List.of("1", "2", "3", "4", "5", "6", "7", "8"), pick -> {
                profile.bind(Integer.parseInt(pick) - 1, k.id());
                Theme.ok(p, "技能列第 " + pick + " 格：" + k.name());
                editors.open(p, branch(p, skills, title));
            });
            return;
        }
        SkillTree.UnlockResult r = profiles.unlock(p, k.id());
        if (r == SkillTree.UnlockResult.OK) {
            Theme.ok(p, "學會「" + k.name() + "」" + (k.type().castable() ? "，右鍵可以放進技能列" : ""));
        } else {
            Theme.error(p, reason(r));
        }
        editors.open(p, branch(p, skills, title));
    }

    private static String reason(SkillTree.UnlockResult r) {
        return switch (r) {
            case OK -> "可以學";
            case UNKNOWN_SKILL -> "技能不存在";
            case WRONG_CLASS -> "不是你的職業線";
            case ALREADY_UNLOCKED -> "已經學會";
            case MISSING_PREREQUISITE -> "先學前置技能";
            case NOT_ENOUGH_POINTS -> "技能點不足";
            case LEVEL_TOO_LOW -> "等級不夠";
            case TIER_LOCKED -> "同一分支投入的點數不夠開這一層";
            case ULTIMATE_LIMIT -> "已經學了終極技能";
        };
    }
}
