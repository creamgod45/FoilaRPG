package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

/** skills.yml 0 → 1：開始對技能樹檔案做版本管理。格式自 b9a9594 起沒有變過，只標記版本。 */
public final class SkillsV1Baseline extends ConfigMigration {

    @Override
    public int version() {
        return 1;
    }

    @Override
    public String description() {
        return "標記版本（開始對 skills.yml 做版本管理，內容不變）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        changes.note("技能樹格式沒有變更，只補記版本號");
    }
}
