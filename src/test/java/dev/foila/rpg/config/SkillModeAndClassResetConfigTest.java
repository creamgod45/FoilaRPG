package dev.foila.rpg.config;

import dev.foila.rpg.config.migration.ConfigMigration;
import dev.foila.rpg.config.migration.ConfigV19ClassResetAndSkillMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** v19：重設職業、技能模式指令白名單、技能圖示對照表。 */
class SkillModeAndClassResetConfigTest {

    private static YamlConfiguration resource(String name) throws Exception {
        try (InputStream in = SkillModeAndClassResetConfigTest.class.getResourceAsStream("/" + name)) {
            Assertions.assertNotNull(in, name);
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void defaultsLoad() throws Exception {
        YamlConfiguration cfg = resource("config.yml");
        List<String> problems = new ArrayList<>();
        ClassResetSettings r = ClassResetSettings.load(cfg, Set.of("rpg", "city"), problems);
        SkillModeSettings m = SkillModeSettings.load(cfg, problems);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertEquals(ClassResetSettings.DEFAULTS, r);
        Assertions.assertEquals(24 * 3600L, r.cooldownSeconds());
        Assertions.assertTrue(r.refundAttributes());
        Assertions.assertEquals(Set.of(), m.allowedCommands());
    }

    @Test
    void badValuesAreReported() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("class-reset.cost", -5);
        cfg.set("class-reset.currency", "gold");
        cfg.set("class-reset.cooldown-hours", -1);
        cfg.set("class-reset.confirm-seconds", 1);
        List<String> problems = new ArrayList<>();
        ClassResetSettings.load(cfg, Set.of("rpg"), problems);
        Assertions.assertEquals(4, problems.size(), problems.toString());
    }

    @Test
    void commandWhitelist() {
        SkillModeSettings s = new SkillModeSettings(Set.of("/msg", "Party Chat"));
        Assertions.assertTrue(s.allows("/foila skillmode"), "離開技能模式一律可以");
        Assertions.assertTrue(s.allows("/FOILA   sm"));
        Assertions.assertTrue(s.allows("/foila mode"));
        Assertions.assertTrue(s.allows("/foilarpg:foila skillmode"));
        Assertions.assertTrue(s.allows("/msg Laifu hi"));
        Assertions.assertTrue(s.allows("/party chat hello"));
        Assertions.assertFalse(s.allows("/party invite x"));
        Assertions.assertFalse(s.allows("/foila class reset"));
        Assertions.assertFalse(s.allows("/cm"));
        Assertions.assertFalse(s.allows("/"));
    }

    @Test
    void skillIconsCoverEverySkillWithUniqueNumbers() throws Exception {
        YamlConfiguration skills = resource("skills.yml");
        Set<String> ids = new HashSet<>(skills.getConfigurationSection("skills").getKeys(false));
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        SkillIconSettings icons = SkillIconSettings.load(resource("skill-icons.yml"), ids, m -> true, problems, warnings);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertEquals(List.of(), warnings, "每個技能都有編號");
        Assertions.assertEquals(ids.size(), icons.skills().size());
        Assertions.assertEquals("KNOWLEDGE_BOOK", icons.material());
        Assertions.assertEquals(31000, icons.modeItem());
        Assertions.assertEquals(ids.size() + 2, new HashSet<>(icons.skills().values()).size() + 2);
        Assertions.assertEquals(0, icons.modelOf("nope"));
    }

    @Test
    void everySkillHasAnIconPicture() throws Exception {
        java.nio.file.Path dir = java.nio.file.Path.of("tools", "skill-icons", "textures");
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isDirectory(dir), "從 repo 根目錄執行才檢查");
        YamlConfiguration skills = resource("skills.yml");
        List<String> missing = new ArrayList<>();
        for (String id : skills.getConfigurationSection("skills").getKeys(false)) {
            if (!java.nio.file.Files.exists(dir.resolve(id + ".png"))) {
                missing.add(id);
            }
        }
        for (String extra : List.of("mode_item", "empty_slot")) {
            if (!java.nio.file.Files.exists(dir.resolve(extra + ".png"))) {
                missing.add(extra);
            }
        }
        Assertions.assertEquals(List.of(), missing, "技能圖示缺圖（tools/skill-icons/make_icons.py）");
    }

    @Test
    void skillIconProblems() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("material", "NOT_A_THING");
        cfg.set("mode-item", 5);
        cfg.set("empty-slot", 5);
        cfg.set("skills.a", 0);
        cfg.set("skills.b", "x");
        cfg.set("skills.zzz", 7);
        List<String> problems = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        SkillIconSettings.load(cfg, Set.of("a", "b", "c"), m -> false, problems, warnings);
        Assertions.assertEquals(4, problems.size(), problems.toString());
        Assertions.assertEquals(4, warnings.size(), warnings.toString());
    }

    @Test
    void v19MigrationAddsSectionsAndKeepsUserValues() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("skill-system.enabled", true);
        new ConfigV19ClassResetAndSkillMode().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(24, cfg.getInt("class-reset.cooldown-hours"));
        Assertions.assertTrue(cfg.isList("skill-system.mode.allowed-commands"));
        YamlConfiguration mine = new YamlConfiguration();
        mine.set("skill-system.mode.allowed-commands", List.of("msg"));
        mine.set("class-reset.cost", 300);
        new ConfigV19ClassResetAndSkillMode().apply(mine, new ConfigMigration.Changes());
        Assertions.assertEquals(List.of("msg"), mine.getStringList("skill-system.mode.allowed-commands"));
        Assertions.assertEquals(300, mine.getInt("class-reset.cost"));
        Assertions.assertFalse(mine.contains("class-reset.cooldown-hours"), "已有區段不補");
    }
}
