package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * skills.yml v2 → v3：主動與終極技能加上 tags（技能標籤），給 EliteMobs 的 Boss 腳本判斷怕火、免疫嘲諷之類的反應。
 * 只補在預設技能 id 存在、是主動或終極技能、而且還沒有 tags 的地方；使用者自己寫的 tags 不動。
 */
public final class SkillsV3Tags extends ConfigMigration {

    /** v3 預設技能的標籤（固定，之後的預設改動不影響這一步）。 */
    static final Map<String, List<String>> TAGS = frozen(
            "fireball", "fire", "flame_wave", "fire", "meteor", "fire", "explosive_trap", "fire,trap",
            "holy_fire", "fire,holy", "frost_bolt", "frost", "frost_nova", "frost", "ice_barrier", "frost",
            "blizzard", "frost", "chain_lightning", "lightning", "smite", "holy", "judgement", "holy",
            "venom_shot", "poison", "arcane_missiles", "arcane", "stasis", "arcane", "time_warp", "arcane",
            "hex", "arcane,curse", "taunt_roar", "taunt", "snare_trap", "trap", "bear_trap", "trap");

    private static Map<String, List<String>> frozen(String... pairs) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put(pairs[i], List.copyOf(Arrays.asList(pairs[i + 1].split(","))));
        }
        return Map.copyOf(m);
    }

    @Override
    public int version() {
        return 3;
    }

    @Override
    public String description() {
        return "主動與終極技能加上技能標籤 tags（fire、frost、holy…），給 Boss 腳本判斷反應";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        for (Map.Entry<String, List<String>> e : TAGS.entrySet()) {
            String path = "skills." + e.getKey();
            ConfigurationSection cur = cfg.getConfigurationSection(path);
            if (cur == null && cfg.get(path) instanceof Map<?, ?> raw) {
                // 同一次遷移裡前一步用 Map 寫入的技能還不是 section
                cur = cfg.createSection(path, raw);
            }
            if (cur == null) {
                continue;
            }
            String type = cur.getString("type", "passive");
            if (!"active".equalsIgnoreCase(type) && !"ultimate".equalsIgnoreCase(type)) {
                continue;
            }
            if (cur.contains("tags")) {
                changes.kept(path + ".tags", cur.get("tags"));
                continue;
            }
            cur.set("tags", e.getValue());
            changes.added(path + ".tags", e.getValue());
        }
    }
}
