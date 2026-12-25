package dev.foila.rpg.config;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 技能模式的背包與互動限制（config.yml 的 {@code skill-system.mode}，v19 起）。
 *
 * @param allowedCommands 技能模式中仍可使用的指令（只比對第一個字，不分大小寫，不含斜線）；
 *                        /foila skillmode（離開技能模式）一律可以用
 */
public record SkillModeSettings(Set<String> allowedCommands) {

    /** 一律可以用的指令：離開技能模式。 */
    public static final Set<String> ALWAYS = Set.of("foila skillmode", "foila sm", "foila mode");

    public static final SkillModeSettings DEFAULTS = new SkillModeSettings(Set.of());

    public SkillModeSettings {
        allowedCommands = allowedCommands.stream().map(c -> normalize(c)).filter(c -> !c.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    static String normalize(String c) {
        String s = c == null ? "" : c.trim().toLowerCase(Locale.ROOT);
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        return s.replaceAll("\\s+", " ");
    }

    /**
     * 這行指令（含斜線或不含）在技能模式能不能用。白名單的項目可以是一個字（整個指令）或多個字（指令加子指令）。
     * 帶插件前綴的寫法（例如 foilarpg:foila）視同不帶前綴。
     */
    public boolean allows(String commandLine) {
        String line = normalize(commandLine);
        String[] words = line.split(" ");
        if (words.length == 0 || words[0].isEmpty()) {
            return false;
        }
        int colon = words[0].indexOf(':');
        if (colon >= 0) {
            words[0] = words[0].substring(colon + 1);
        }
        String first = words[0];
        String two = words.length > 1 ? first + " " + words[1] : first;
        return ALWAYS.contains(two) || allowedCommands.contains(first) || allowedCommands.contains(two);
    }

    public static SkillModeSettings load(FileConfiguration cfg, List<String> problems) {
        if (!cfg.isList("skill-system.mode.allowed-commands")) {
            return DEFAULTS;
        }
        List<String> raw = cfg.getStringList("skill-system.mode.allowed-commands");
        for (String r : raw) {
            if (normalize(r).isEmpty()) {
                problems.add("skill-system.mode.allowed-commands 有空白項目");
            }
        }
        return new SkillModeSettings(Set.copyOf(raw.stream().filter(r -> !normalize(r).isEmpty()).toList()));
    }
}
