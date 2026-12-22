package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v6 → v7：EliteMobs 傷害整合（方案 C，數值歸核心）。 */
public final class ConfigV7EliteMobsBridge extends ConfigMigration {

    @Override
    public int version() {
        return 7;
    }

    @Override
    public String description() {
        return "新增 elitemobs 區段（EliteMobs 傷害由核心結算）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "elitemobs.enabled", true,
                List.of("EliteMobs 傷害整合（方案 C）：玩家與精英怪之間的傷害由 FoilaRPG 結算。",
                        "沒有安裝 EliteMobs 時這個區段不會有作用。"), changes);
        addIfMissing(cfg, "elitemobs.elite-to-player-base", "vanilla",
                List.of("精英怪打玩家的基礎傷害來源：",
                        "vanilla = 怪物原版攻擊力（怪物等級不影響傷害，方案 C 預設）",
                        "elitemobs = 沿用 EliteMobs 自己算出的傷害（含等級差），再套用核心的迴避、暴擊、減傷與護甲"),
                changes);
        addIfMissing(cfg, "elitemobs.damage-to-elite-multiplier", 1.0,
                List.of("玩家打精英怪的最終倍率（平衡用）"), changes);
        addIfMissing(cfg, "elitemobs.damage-to-player-multiplier", 1.0,
                List.of("精英怪打玩家的最終倍率（平衡用）"), changes);
        addIfMissing(cfg, "elitemobs.blocking-reduction", 0.8,
                List.of("玩家舉盾時精英怪近戰傷害的減免比例（0 到 1，EliteMobs 預設 0.8）"), changes);
    }
}
