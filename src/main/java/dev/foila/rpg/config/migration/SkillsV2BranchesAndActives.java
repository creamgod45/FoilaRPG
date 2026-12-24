package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * skills.yml v1 → v2：技能樹改成「職業 × 3 條分支 × 層級」，加入主動與終極技能、四個職業與進階職業的技能。
 * <ul>
 *   <li>新增 tier-points（各層門檻）與 max-ultimates（終極技能上限），已有就保留。</li>
 *   <li>v1 的六個原型技能（iron_skin、berserk、bloodlust、eagle_eye、light_step、piercing）：
 *       內容沒改過（仍是 b9a9594 的預設）就換成 v2 的定義（放進對應分支）；改過就保留使用者的數值，只補 type、branch、tier。</li>
 *   <li>v2 新增的技能 id 不存在時整段加入；已存在同名技能時不覆蓋。</li>
 * </ul>
 * 新增的內容來自 resources/migration/skills-v2-defaults.yml（固定）。
 */
public final class SkillsV2BranchesAndActives extends ConfigMigration {

    /** v1（b9a9594）六個原型技能的預設內容：cost、requires、modifiers（stat op amount）。 */
    private static final Map<String, String> V1_DEFAULTS = Map.of(
            "iron_skin", "1|[]|[def add 3.0]",
            "berserk", "1|[iron_skin]|[str add 3.0]",
            "bloodlust", "2|[berserk]|[atk scalar 0.1]",
            "eagle_eye", "1|[]|[dex add 3.0]",
            "light_step", "1|[]|[move_speed scalar 0.1]",
            "piercing", "2|[eagle_eye]|[ranged_bonus add 0.15]");

    @Override
    public int version() {
        return 2;
    }

    @Override
    public String description() {
        return "技能樹分支與層級、主動與終極技能、法師與祭司及進階職業的技能";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        YamlConfiguration add = FrozenDefaults.load("skills-v2-defaults.yml");
        addIfMissing(cfg, "tier-points", FrozenDefaults.toMap(add.getConfigurationSection("tier-points")),
                List.of("分支裡第 N 層的技能，要先在同一分支投入這麼多技能點才能學"), changes);
        addIfMissing(cfg, "max-ultimates", add.getInt("max-ultimates"),
                List.of("一個角色最多學幾個終極技能（每條分支最後一個是終極技能）"), changes);
        ConfigurationSection defs = add.getConfigurationSection("skills");
        for (String id : defs.getKeys(false)) {
            ConfigurationSection def = defs.getConfigurationSection(id);
            String path = "skills." + id;
            ConfigurationSection cur = cfg.getConfigurationSection(path);
            if (cur == null) {
                cfg.set(path, FrozenDefaults.toMap(def));
                changes.added(path, def.getString("name", id));
                continue;
            }
            String v1 = V1_DEFAULTS.get(id);
            if (v1 != null && v1.equals(signature(cur))) {
                cfg.set(path, FrozenDefaults.toMap(def));
                changes.note("技能 " + id + " 仍是 v1 預設，換成 v2 定義（分支 " + def.getString("branch") + "）");
                continue;
            }
            for (String key : List.of("type", "branch", "tier", "description")) {
                if (!cur.contains(key, true)) {
                    cur.set(key, def.get(key));
                    changes.added(path + "." + key, def.get(key));
                }
            }
        }
    }

    /** 比對用：cost|requires|modifiers。 */
    static String signature(ConfigurationSection s) {
        Set<String> mods = new TreeSet<>();
        for (Map<?, ?> m : s.getMapList("modifiers")) {
            Object amount = m.get("amount");
            double a = amount instanceof Number n ? n.doubleValue() : Double.parseDouble(String.valueOf(amount));
            mods.add(m.get("stat") + " " + m.get("op") + " " + a);
        }
        return s.getInt("cost", 1) + "|" + new TreeSet<>(s.getStringList("requires")) + "|" + mods;
    }
}
