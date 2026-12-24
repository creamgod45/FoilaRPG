package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

/**
 * config.yml v1 → v2。v2 是第一個有 config-version 的版本（b9a9594）；沒有這個鍵的檔案視為 v1。
 * repo 裡沒有 v1 的紀錄，無法得知差異，所以只標記版本；缺少的鍵由讀取端（Settings）的預設值處理。
 */
public final class ConfigV2Baseline extends ConfigMigration {

    @Override
    public int version() {
        return 2;
    }

    @Override
    public String description() {
        return "標記版本（沒有 config-version 的舊檔，內容不變）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        changes.note("沒有已知的 v1 → v2 差異，只標記版本；缺少的鍵由讀取端預設值處理");
    }
}
