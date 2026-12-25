package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/**
 * config.yml v17 → v18：創造、觀察者模式不處理 F 鍵。
 * <ul>
 *   <li>{@code skill-system.ignore-gamemodes: [CREATIVE, SPECTATOR]}：這些模式按 F 不切換技能模式（照原版交換主副手）。</li>
 *   <li>{@code world-modes.menu-key.ignore-gamemodes: [CREATIVE, SPECTATOR]}：這些模式按 Shift+F 不開選單。</li>
 * </ul>
 * 只在區段存在時補，已有的鍵不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV18IgnoreGameModes extends ConfigMigration {

    @Override
    public int version() {
        return 18;
    }

    @Override
    public String description() {
        return "創造、觀察者模式不偵測 F（技能模式）與 Shift+F（選單）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        add(cfg, changes, "skill-system",
                "這些遊戲模式按 F 不切換技能模式，照原版交換主副手；已在技能模式的人換過去時回到一般模式（v18 新增）。"
                        + "可用 SURVIVAL CREATIVE ADVENTURE SPECTATOR，[] = 每個模式都偵測");
        add(cfg, changes, "world-modes.menu-key",
                "這些遊戲模式按 Shift+F 不開選單，照原版交換主副手（v18 新增）。[] = 每個模式都開");
    }

    private static void add(YamlConfiguration cfg, Changes changes, String section, String comment) {
        if (!cfg.isConfigurationSection(section)) {
            changes.kept(section, "（沒有這個區段，略過）");
            return;
        }
        String key = section + ".ignore-gamemodes";
        if (cfg.contains(key, true)) {
            changes.kept(key, cfg.get(key));
            return;
        }
        List<String> v = List.of("CREATIVE", "SPECTATOR");
        cfg.set(key, v);
        cfg.setComments(key, List.of(comment));
        changes.added(key, v);
    }
}
