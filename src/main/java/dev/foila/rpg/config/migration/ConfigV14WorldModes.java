package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml v13 → v14：世界模式 {@code world-modes}（RPG 世界／末日城市）。
 * <ul>
 *   <li>每個已設定的背包群組（world-groups.inventories 與預設群組）都寫出它的模式：
 *       名稱是 {@code city} 或 {@code city} 開頭（city-pvp 等）的是 city，其餘是 rpg。</li>
 *   <li>modes.rpg 全部生效；modes.city 不帶職業與技能，只有力量、體力、敏捷生效，魔力、魔攻、冷卻縮減為 0。</li>
 * </ul>
 * 已經有 world-modes 區段時不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV14WorldModes extends ConfigMigration {

    @Override
    public int version() {
        return 14;
    }

    @Override
    public String description() {
        return "世界模式 world-modes：城市不帶職業與技能，只有體能類屬性生效；其他插件用 WorldModeService 查詢";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        if (cfg.contains("world-modes", true)) {
            changes.kept("world-modes", "（已有）");
            return;
        }
        Map<String, Object> groups = new LinkedHashMap<>();
        String def = cfg.getString("world-groups.default-inventory", "rpg");
        groups.put(def, modeOf(def));
        ConfigurationSection inv = cfg.getConfigurationSection("world-groups.inventories");
        if (inv != null) {
            for (String g : inv.getKeys(false)) {
                groups.putIfAbsent(g, modeOf(g));
            }
        }
        Map<String, Object> rpg = new LinkedHashMap<>();
        rpg.put("classes", true);
        rpg.put("skills", true);
        rpg.put("attributes", List.of("str", "vit", "agi", "dex", "int", "luk"));
        rpg.put("zero-derived", List.of());
        Map<String, Object> city = new LinkedHashMap<>();
        city.put("classes", false);
        city.put("skills", false);
        city.put("attributes", List.of("str", "vit", "agi"));
        city.put("zero-derived", List.of("mp", "matk", "cooldown_reduction"));
        Map<String, Object> modes = new LinkedHashMap<>();
        modes.put("rpg", rpg);
        modes.put("city", city);
        Map<String, Object> menuCommands = new LinkedHashMap<>();
        menuCommands.put("rpg", "console: zm open player_main %player%");
        menuCommands.put("city", "player: cm");
        Map<String, Object> menuKey = new LinkedHashMap<>();
        menuKey.put("enabled", true);
        menuKey.put("commands", menuCommands);
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("default", "rpg");
        section.put("groups", groups);
        section.put("modes", modes);
        section.put("menu-key", menuKey);
        cfg.createSection("world-modes", section);
        cfg.setComments("world-modes", List.of(
                "世界模式（v14 新增）：每個背包群組是 rpg（冷兵器 RPG 世界）或 city（末日城市）。",
                "city 不能選職業、學或放技能，也不帶 RPG 的職業與技能加成；屬性點保留，只有 attributes 列出的屬性生效。",
                "CityGen、EliteMobs 透過 FoilaRPG 的 WorldModeService 查詢模式。改完用 /foilagroups reload 立即生效。",
                "menu-key：Shift+F（蹲下按副手鍵）依模式開玩家選單；player: 以玩家身分執行，console: 由主控台執行，%player% 換成玩家名稱。"));
        changes.added("world-modes", "groups " + groups);
    }

    private static String modeOf(String group) {
        return group.equals("city") || group.startsWith("city") ? "city" : "rpg";
    }
}
