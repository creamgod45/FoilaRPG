package dev.foila.rpg.notify;

import dev.foila.rpg.config.migration.ConfigMigration;
import dev.foila.rpg.config.migration.ConfigV20NotificationsAndXpBoost;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

class NotifyPrefsTest {

    private static final Logger LOG = Logger.getAnonymousLogger();

    @Test
    void systemAndPersonalBothNeedToBeOn(@TempDir Path dir) {
        Path sys = dir.resolve("data/notify-system.properties");
        Path pl = dir.resolve("data/notify-players.properties");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        NotifyPrefs p = new NotifyPrefs(sys, pl, Set.of(NotifyType.XP_GAIN), LOG);
        Assertions.assertFalse(p.enabled(a, NotifyType.XP_GAIN), "config 關掉");
        Assertions.assertTrue(p.enabled(a, NotifyType.LEVEL_UP));
        p.setPersonal(a, NotifyType.LEVEL_UP, false);
        Assertions.assertFalse(p.enabled(a, NotifyType.LEVEL_UP), "個人關掉");
        Assertions.assertTrue(p.enabled(b, NotifyType.LEVEL_UP), "別人不受影響");
        p.setSystem(NotifyType.XP_GAIN, true);
        Assertions.assertTrue(p.enabled(a, NotifyType.XP_GAIN), "指令蓋過 config");
        p.setSystem(NotifyType.CLASS, false);

        NotifyPrefs reloaded = new NotifyPrefs(sys, pl, Set.of(NotifyType.XP_GAIN), LOG);
        Assertions.assertFalse(reloaded.enabled(a, NotifyType.LEVEL_UP), "個人設定重開後還在");
        Assertions.assertTrue(reloaded.enabled(a, NotifyType.XP_GAIN));
        Assertions.assertFalse(reloaded.enabled(b, NotifyType.CLASS), "系統關閉對所有人");
        Assertions.assertTrue(reloaded.personalEnabled(b, NotifyType.CLASS));
        reloaded.clearSystemOverride(NotifyType.XP_GAIN);
        Assertions.assertFalse(reloaded.systemEnabled(NotifyType.XP_GAIN), "回到 config 的值");
        reloaded.setPersonal(a, NotifyType.LEVEL_UP, true);
        Assertions.assertTrue(new NotifyPrefs(sys, pl, Set.of(), LOG).enabled(a, NotifyType.LEVEL_UP));
    }

    @Test
    void parsesTypesAndOnOff() {
        Assertions.assertEquals(NotifyType.LEVEL_UP, NotifyType.parse("LEVEL_UP").orElseThrow());
        Assertions.assertEquals(NotifyType.XP_BOOST, NotifyType.parse("xp-boost").orElseThrow());
        Assertions.assertTrue(NotifyType.parse("nope").isEmpty());
        Assertions.assertEquals(NotifyType.values().length, NotifyCommands.types("all").orElseThrow().size());
        Assertions.assertEquals(true, NotifyCommands.onOff("開").orElseThrow());
        Assertions.assertEquals(false, NotifyCommands.onOff("off").orElseThrow());
        Assertions.assertTrue(NotifyCommands.onOff("maybe").isEmpty());
        Assertions.assertEquals("，技能點 +1，屬性點 +3", ProgressNotifier.pointsText(1, 3));
        Assertions.assertEquals("1.5", ProgressNotifier.fmt(1.5));
        Assertions.assertEquals("2", ProgressNotifier.fmt(2.0));
    }

    @Test
    void configLoadsOffSwitchesAndCap() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("notifications.xp-gain", false);
        c.set("notifications.level-up", true);
        c.set("notifications.bogus", false);
        c.set("xp-boost.max-multiplier", 3.0);
        List<String> problems = new ArrayList<>();
        NotifyConfig n = NotifyConfig.load(c, problems);
        Assertions.assertEquals(Set.of(NotifyType.XP_GAIN), n.off());
        Assertions.assertEquals(3.0, n.maxXpMultiplier());
        Assertions.assertEquals(1, problems.size(), "不認得的種類要報");
        c.set("notifications.bogus", null);
        c.set("xp-boost.max-multiplier", 0.5);
        problems.clear();
        Assertions.assertEquals(NotifyConfig.DEFAULT_MAX_MULTIPLIER, NotifyConfig.load(c, problems).maxXpMultiplier());
        Assertions.assertEquals(1, problems.size());
    }

    @Test
    void v20MigrationAddsSectionsAndKeepsUserValues() {
        YamlConfiguration cfg = new YamlConfiguration();
        new ConfigV20NotificationsAndXpBoost().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertTrue(cfg.getBoolean("notifications.level-up"));
        Assertions.assertTrue(cfg.getBoolean("notifications.admin"));
        Assertions.assertEquals(5.0, cfg.getDouble("xp-boost.max-multiplier"));
        NotifyConfig n = NotifyConfig.load(cfg, new ArrayList<>());
        Assertions.assertTrue(n.off().isEmpty());

        YamlConfiguration mine = new YamlConfiguration();
        mine.set("notifications.xp-gain", false);
        mine.set("xp-boost.max-multiplier", 2.0);
        new ConfigV20NotificationsAndXpBoost().apply(mine, new ConfigMigration.Changes());
        Assertions.assertFalse(mine.getBoolean("notifications.xp-gain"));
        Assertions.assertFalse(mine.contains("notifications.level-up"), "已有區段不動");
        Assertions.assertEquals(2.0, mine.getDouble("xp-boost.max-multiplier"));
    }
}
