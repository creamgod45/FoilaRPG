package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml v14 → v15：
 * <ul>
 *   <li>{@code world-modes.progression}：進度群組 → [背包群組]。等級、經驗、屬性點、職業、技能在每個進度群組各存一份
 *       （資料庫 v9）。依 world-modes.groups 寫出：rpg 模式的背包群組歸 rpg、city 模式的歸 city。</li>
 *   <li>{@code class-advance}：進階轉職的費用與物品（預設免費、不收物品）。</li>
 * </ul>
 * 已經有的區段不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV15ProgressionAndAdvance extends ConfigMigration {

    @Override
    public int version() {
        return 15;
    }

    @Override
    public String description() {
        return "等級與屬性依進度群組分開（world-modes.progression）；進階轉職費用 class-advance";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        if (cfg.contains("world-modes.progression", true)) {
            changes.kept("world-modes.progression", "（已有）");
        } else if (cfg.isConfigurationSection("world-modes")) {
            Map<String, Object> progression = new LinkedHashMap<>();
            ConfigurationSection groups = cfg.getConfigurationSection("world-modes.groups");
            String def = cfg.getString("world-modes.default", "rpg");
            Map<String, List<String>> byMode = new LinkedHashMap<>();
            byMode.put("rpg", new ArrayList<>());
            byMode.put("city", new ArrayList<>());
            if (groups != null) {
                for (String g : groups.getKeys(false)) {
                    String mode = groups.getString(g, def);
                    byMode.computeIfAbsent("city".equals(mode) ? "city" : "rpg", k -> new ArrayList<>()).add(g);
                }
            }
            byMode.forEach((k, v) -> progression.put(k, v));
            cfg.createSection("world-modes.progression", progression);
            cfg.setComments("world-modes.progression", List.of(
                    "進度群組（v15 新增）：等級、經驗、屬性點、職業、技能在每個進度群組各存一份，做法跟背包分開一樣。",
                    "寫法：進度群組: [背包群組, ...]。沒列的背包群組用它的模式名稱（rpg 或 city）。",
                    "預設 RPG 世界一份、末日城市一份：在城市練的等級不影響 RPG 世界，反過來也一樣。"));
            changes.added("world-modes.progression", progression.toString());
        }
        if (cfg.contains("class-advance", true)) {
            changes.kept("class-advance", "（已有）");
        } else {
            Map<String, Object> adv = new LinkedHashMap<>();
            adv.put("cost", 0);
            adv.put("currency", "rpg");
            adv.put("items", List.of());
            adv.put("per-class", new LinkedHashMap<>());
            cfg.createSection("class-advance", adv);
            cfg.setComments("class-advance", List.of(
                    "進階轉職（v15 新增）：除了 classes 的 parent 與 advance-level，還可以收費用與物品。",
                    "cost 從 currency 的錢包扣（0 = 免費）；items 是轉職時收走的物品，寫成 材質:數量（例如 DIAMOND:5）。",
                    "per-class 可以替個別進階職業覆寫，例如 sniper: {cost: 500, items: [\"ARROW:64\"]}。"));
            changes.added("class-advance", "cost 0（免費）");
        }
    }
}
