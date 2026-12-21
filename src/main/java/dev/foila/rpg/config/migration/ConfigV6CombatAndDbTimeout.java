package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v5 → v6：迴避上限與單一 SQL 逾時。 */
public final class ConfigV6CombatAndDbTimeout extends ConfigMigration {

    @Override
    public int version() {
        return 6;
    }

    @Override
    public String description() {
        return "新增 combat.max-evade-chance 與 database.pool.statement-timeout-ms";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "combat.max-evade-chance", 0.4,
                List.of("迴避（閃避）機率上限：不論迴避多高，最多閃掉這個比例的攻擊。",
                        "實際命中下限 = max(min-hit-chance, 1 - max-evade-chance)"), changes);
        addIfMissing(cfg, "database.pool.statement-timeout-ms", 10000,
                List.of("單一 SQL 的逾時（毫秒），超過就取消並回報失敗，避免資料庫卡住時工作執行緒被佔滿。",
                        "0 = 不限制。資料庫遷移、回退與備份不受此限制。"), changes);
    }
}
