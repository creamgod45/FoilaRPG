package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/**
 * config.yml v16 → v17：末日城市模式加上 {@code mob-damage-multiplier: 5}（怪物打玩家的傷害倍率）。
 * 城市的最大生命是 100，原版怪的傷害照 20 血設計，放大 5 倍保持原本的難度。
 * 只在有 world-modes.modes.city 區段時補，已有的鍵不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV17CityMobDamage extends ConfigMigration {

    @Override
    public int version() {
        return 17;
    }

    @Override
    public String description() {
        return "末日城市怪物打玩家的傷害 ×5（mob-damage-multiplier）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        String city = "world-modes.modes.city";
        if (!cfg.isConfigurationSection(city)) {
            changes.kept(city, "（沒有城市模式，略過）");
            return;
        }
        String key = city + ".mob-damage-multiplier";
        if (cfg.contains(key, true)) {
            changes.kept(key, cfg.get(key));
            return;
        }
        cfg.set(key, 5);
        cfg.setComments(key, List.of(
                "怪物打玩家的傷害倍率（v17 新增）：最大生命 100，原版怪照 20 血設計，所以 ×5。玩家打玩家、EliteMobs 精英怪、"
                        + "CityGen 拿槍 NPC（CityGen 自己用 survival.health-scale 放大）不算。沒寫 = 1"));
        changes.added(key, 5);
    }
}
