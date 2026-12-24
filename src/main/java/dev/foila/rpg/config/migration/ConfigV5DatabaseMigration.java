package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v4 → v5：資料庫遷移模式與維護模式。 */
public final class ConfigV5DatabaseMigration extends ConfigMigration {

    @Override
    public int version() {
        return 5;
    }

    @Override
    public String description() {
        return "新增 database.migration（mode: manual/auto、maintenance）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "database.migration.mode", "manual",
                List.of("資料庫結構遷移模式：",
                        "  manual（預設）：啟動時不自動遷移；有待執行的步驟時插件進入維護模式（RPG 與經濟功能停用），",
                        "                  由管理員用 /foiladb status、/foiladb migrate 手動執行，完成後自動啟用。",
                        "  auto：啟動時自動升級到最新版本（執行前會先備份）。"), changes);
        addIfMissing(cfg, "database.migration.maintenance", false,
                List.of("true：啟動時一律進入維護模式（不自動遷移、不啟用 RPG 與經濟功能），",
                        "供回退（/foiladb rollback）等維護作業使用。作業完成後改回 false 並重啟。"), changes);
    }
}
