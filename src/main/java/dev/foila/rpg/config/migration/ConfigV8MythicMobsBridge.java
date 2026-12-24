package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v7 → v8：MythicMobs 傷害整合。 */
public final class ConfigV8MythicMobsBridge extends ConfigMigration {

    @Override
    public int version() {
        return 8;
    }

    @Override
    public String description() {
        return "新增 mythicmobs 區段（MythicMobs 怪的傷害由核心做最後結算）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "mythicmobs.enabled", true,
                List.of("MythicMobs 傷害整合：MythicMobs 算好基礎傷害（怪物攻擊力、技能），",
                        "FoilaRPG 再套用命中與迴避、暴擊、增傷、減傷。沒有安裝 MythicMobs 時不會有作用。"), changes);
        addIfMissing(cfg, "mythicmobs.damage-to-mob-multiplier", 1.0,
                List.of("玩家打 MythicMobs 怪的最終倍率（平衡用）"), changes);
        addIfMissing(cfg, "mythicmobs.damage-to-player-multiplier", 1.0,
                List.of("MythicMobs 怪打玩家的最終倍率（平衡用）"), changes);
    }
}
