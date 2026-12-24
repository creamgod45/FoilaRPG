package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/**
 * config.yml v12 → v13：主動技能與四個職業。
 * <ul>
 *   <li>戰士、遊俠補上技能資源（resource：怒氣 rage、能量 energy），已有值就保留。</li>
 *   <li>新增法師、祭司與八個 30 級進階職業（守護者、狂戰士、狙擊手、陷阱師、元素使、時空術士、聖職者、咒術師）；
 *       同名職業已存在時只補缺少的鍵。</li>
 *   <li>新增 skill-system 區段：技能模式、資源數值、技能樹重置費用。</li>
 * </ul>
 * 新增的內容來自 resources/migration/config-v13-classes.yml（固定，不隨日後的預設檔變動）。
 */
public final class ConfigV13ClassesAndSkillSystem extends ConfigMigration {

    @Override
    public int version() {
        return 13;
    }

    @Override
    public String description() {
        return "主動技能：職業技能資源、法師與祭司、八個 30 級進階職業、skill-system 區段";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        YamlConfiguration add = FrozenDefaults.load("config-v13-classes.yml");
        ConfigurationSection classes = add.getConfigurationSection("classes");
        for (String id : classes.getKeys(false)) {
            ConfigurationSection def = classes.getConfigurationSection(id);
            String path = "classes." + id;
            if (!cfg.contains(path, true)) {
                cfg.set(path, FrozenDefaults.toMap(def));
                changes.added(path, def.getString("name", id));
                continue;
            }
            for (String key : def.getKeys(false)) {
                Object v = def.get(key);
                addIfMissing(cfg, path + "." + key,
                        v instanceof ConfigurationSection s ? FrozenDefaults.toMap(s) : v,
                        key.equals("resource") ? List.of("技能資源：rage（怒氣）、energy（能量）、mana（法力）") : List.of(),
                        changes);
            }
        }
        if (!cfg.contains("skill-system", true)) {
            cfg.set("skill-system", FrozenDefaults.toMap(add.getConfigurationSection("skill-system")));
            cfg.setComments("skill-system", List.of(
                    "主動技能（v13 新增）：按 F 切換技能模式，快捷欄 1 到 4 施放技能列的技能（/foila bind 設定）。",
                    "allowed-groups：哪些背包群組（world-groups.inventories）可以用技能，預設只有冷兵器 RPG 世界。",
                    "reset：技能樹重置（/foila skills reset）的費用，第 n 次 = base-cost × growth^(n-1)，最多 max-cost。"));
            changes.added("skill-system", "（技能模式、資源、重置費用）");
        } else {
            changes.kept("skill-system", "（已有）");
        }
    }
}
