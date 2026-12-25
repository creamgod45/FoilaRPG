package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml v15 → v16：末日城市模式（{@code world-modes.modes.city}）
 * <ul>
 *   <li>{@code base-health: 100}：起始最大生命（取代 hp 公式的 base 20，體力加成照算）。</li>
 *   <li>{@code kill-xp}：城市自己的殺怪經驗（喪屍、敵對巡邏隊、敵對避難者、MythicMobs、EliteMobs）。</li>
 * </ul>
 * 只在有 world-modes.modes.city 區段時補，已有的鍵不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV16CityHealthAndKillXp extends ConfigMigration {

    @Override
    public int version() {
        return 16;
    }

    @Override
    public String description() {
        return "末日城市起始最大生命 100（base-health）與城市自己的殺怪經驗（kill-xp）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        String city = "world-modes.modes.city";
        if (!cfg.isConfigurationSection(city)) {
            changes.kept(city, "（沒有城市模式，略過）");
            return;
        }
        if (cfg.contains(city + ".base-health", true)) {
            changes.kept(city + ".base-health", cfg.get(city + ".base-health"));
        } else {
            cfg.set(city + ".base-health", 100);
            cfg.setComments(city + ".base-health", List.of(
                    "起始最大生命（v16 新增）：取代 attributes.derived.hp 的 base，體力加成照算（最大生命 = base-health + 體力）"));
            changes.added(city + ".base-health", 100);
        }
        if (cfg.contains(city + ".kill-xp", true)) {
            changes.kept(city + ".kill-xp", "（已有）");
            return;
        }
        Map<String, Object> types = new LinkedHashMap<>();
        types.put("ZOMBIE", 6);
        types.put("HUSK", 6);
        types.put("DROWNED", 6);
        types.put("ZOMBIE_VILLAGER", 6);
        Map<String, Object> citygen = new LinkedHashMap<>();
        citygen.put("hostile-patrol", 20);
        citygen.put("hostile-survivor", 25);
        Map<String, Object> mythic = new LinkedHashMap<>();
        mythic.put("default", 15);
        mythic.put("names", new LinkedHashMap<>());
        Map<String, Object> elite = new LinkedHashMap<>();
        elite.put("per-level", 2);
        elite.put("min", 10);
        Map<String, Object> xp = new LinkedHashMap<>();
        xp.put("default", 3);
        xp.put("types", types);
        xp.put("citygen", citygen);
        xp.put("mythicmobs", mythic);
        xp.put("elitemobs", elite);
        cfg.createSection(city + ".kill-xp", xp);
        cfg.setComments(city + ".kill-xp", List.of(
                "城市的殺怪經驗（v16 新增），記到城市那份進度。一隻怪只看第一個符合的：",
                "citygen（hostile-patrol 敵對巡邏隊、hostile-survivor 敵對避難者守衛）→ mythicmobs（names 依內部名稱，其餘用 default）",
                "→ elitemobs（等級 × per-level，至少 min）→ types（原版類型）→ default。沒有 kill-xp 的模式用 progression.mob-xp。"));
        changes.added(city + ".kill-xp", "default 3、喪屍 6、巡邏隊 20、避難者守衛 25、MythicMobs 15、EliteMobs 等級×2");
    }
}
