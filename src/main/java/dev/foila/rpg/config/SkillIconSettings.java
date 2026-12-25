package dev.foila.rpg.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 技能圖示（skill-icons.yml）：技能模式的快捷欄放的物品用哪個材質、哪個 custom_model_data，
 * 材質包（tools/SkillIconPack.java 產生的 overlay）照這張表把編號對到圖片。
 *
 * @param material  圖示物品的材質（預設 KNOWLEDGE_BOOK）
 * @param modeItem  第 9 格「技能模式」物品的編號
 * @param emptySlot 技能列空格的編號
 * @param skills    技能 id → 編號；沒有列出的技能用材質原本的樣子（編號 0）
 */
public record SkillIconSettings(String material, int modeItem, int emptySlot, Map<String, Integer> skills) {

    public static final int MAX_CMD = 16_777_216;

    public static final SkillIconSettings DEFAULTS = new SkillIconSettings("KNOWLEDGE_BOOK", 31000, 31001, Map.of());

    public SkillIconSettings {
        material = material.toUpperCase(Locale.ROOT);
        skills = Map.copyOf(skills);
    }

    /** 技能的編號；沒有設定時 0（不設 custom_model_data）。 */
    public int modelOf(String skillId) {
        return skills.getOrDefault(skillId, 0);
    }

    public static SkillIconSettings load(FileConfiguration cfg, Set<String> skillIds, Predicate<String> knownMaterial,
                                         List<String> problems, List<String> warnings) {
        SkillIconSettings d = DEFAULTS;
        String material = cfg.getString("material", d.material());
        if (!knownMaterial.test(material)) {
            problems.add("skill-icons.yml 的 material " + material + " 不是物品");
            material = d.material();
        }
        int mode = cfg.getInt("mode-item", d.modeItem());
        int empty = cfg.getInt("empty-slot", d.emptySlot());
        Map<Integer, String> used = new HashMap<>();
        check(mode, "mode-item", used, problems);
        check(empty, "empty-slot", used, problems);
        Map<String, Integer> skills = new LinkedHashMap<>();
        ConfigurationSection s = cfg.getConfigurationSection("skills");
        if (s != null) {
            for (String id : s.getKeys(false)) {
                if (!s.isInt(id)) {
                    problems.add("skill-icons.yml 的 skills." + id + " 必須是整數");
                    continue;
                }
                int n = s.getInt(id);
                if (!skillIds.contains(id)) {
                    warnings.add("skill-icons.yml 的 skills." + id + " 不是 skills.yml 裡的技能，略過");
                    continue;
                }
                if (check(n, "skills." + id, used, problems)) {
                    skills.put(id, n);
                }
            }
        }
        for (String id : skillIds) {
            if (!skills.containsKey(id)) {
                warnings.add("技能 " + id + " 在 skill-icons.yml 沒有編號，圖示用材質原本的樣子");
            }
        }
        return new SkillIconSettings(material, mode, empty, skills);
    }

    private static boolean check(int n, String key, Map<Integer, String> used, List<String> problems) {
        if (n < 1 || n > MAX_CMD) {
            problems.add("skill-icons.yml 的 " + key + " 必須介於 1 與 " + MAX_CMD);
            return false;
        }
        String prev = used.putIfAbsent(n, key);
        if (prev != null) {
            problems.add("skill-icons.yml 的 " + key + " 和 " + prev + " 用了同一個編號 " + n);
            return false;
        }
        return true;
    }
}
