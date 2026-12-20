package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v2 → v3（c6b8fb4）：HikariCP 連線池與資料庫工作執行緒設定。 */
public final class ConfigV3DatabasePool extends ConfigMigration {

    @Override
    public int version() {
        return 3;
    }

    @Override
    public String description() {
        return "新增 database.pool（連線池與工作執行緒數）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "database.pool.maximum-pool-size", 8,
                List.of("HikariCP 連線池。預設值適合 100 人以內的單台伺服器。"), changes);
        addIfMissing(cfg, "database.pool.minimum-idle", 2, List.of(), changes);
        addIfMissing(cfg, "database.pool.connection-timeout-ms", 5000, List.of(), changes);
        addIfMissing(cfg, "database.pool.idle-timeout-ms", 600000, List.of(), changes);
        addIfMissing(cfg, "database.pool.max-lifetime-ms", 1800000, List.of(), changes);
        addIfMissing(cfg, "database.pool.worker-threads", 4,
                List.of("執行資料庫工作的獨立執行緒數（不使用區域 tick 執行緒）"), changes);
    }
}
