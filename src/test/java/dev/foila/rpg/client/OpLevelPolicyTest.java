package dev.foila.rpg.client;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

class OpLevelPolicyTest {

    @Test
    void nonOpWithPermissionGetsLevelTwoEveryTime() {
        for (boolean before : new boolean[]{false, true}) {
            OpLevelPolicy.Decision d = OpLevelPolicy.decide(true, false, true, before);
            Assertions.assertEquals(OptionalInt.of(2), d.levelToSend());
            Assertions.assertTrue(d.grantedAfter());
        }
    }

    @Test
    void removedPermissionSendsRealLevelBackOnce() {
        OpLevelPolicy.Decision d = OpLevelPolicy.decide(true, false, false, true);
        Assertions.assertEquals(OptionalInt.of(0), d.levelToSend());
        Assertions.assertFalse(d.grantedAfter());
        OpLevelPolicy.Decision again = OpLevelPolicy.decide(true, false, false, d.grantedAfter());
        Assertions.assertTrue(again.levelToSend().isEmpty(), "沒送過假等級的玩家不送任何封包");
    }

    @Test
    void realOpsAreNeverTouched() {
        for (boolean perm : new boolean[]{false, true}) {
            for (boolean before : new boolean[]{false, true}) {
                OpLevelPolicy.Decision d = OpLevelPolicy.decide(true, true, perm, before);
                Assertions.assertTrue(d.levelToSend().isEmpty());
                Assertions.assertFalse(d.grantedAfter());
            }
        }
    }

    @Test
    void disabledFeatureOnlyRevertsWhatItGranted() {
        Assertions.assertTrue(OpLevelPolicy.decide(false, false, true, false).levelToSend().isEmpty());
        Assertions.assertEquals(OptionalInt.of(0), OpLevelPolicy.decide(false, false, true, true).levelToSend());
    }

    @Test
    void settingsDefaultOnAndValidated() {
        YamlConfiguration empty = new YamlConfiguration();
        Assertions.assertEquals(GameModeSwitcherSettings.DEFAULTS, GameModeSwitcherSettings.load(empty));
        Assertions.assertTrue(GameModeSwitcherSettings.DEFAULTS.enabled());

        YamlConfiguration off = new YamlConfiguration();
        off.set("client.gamemode-switcher.enabled", false);
        off.set("client.gamemode-switcher.resync-seconds", 0);
        GameModeSwitcherSettings s = GameModeSwitcherSettings.load(off);
        Assertions.assertFalse(s.enabled());
        Assertions.assertEquals(0, s.resyncSeconds());

        YamlConfiguration bad = new YamlConfiguration();
        bad.set("client.gamemode-switcher.resync-seconds", -5);
        Assertions.assertThrows(IllegalArgumentException.class, () -> GameModeSwitcherSettings.load(bad));
    }

    @Test
    void permissionNodeIsDeclaredInPluginYmlAndOffByDefault() throws Exception {
        try (var in = getClass().getClassLoader().getResourceAsStream("plugin.yml")) {
            Assertions.assertNotNull(in);
            YamlConfiguration y = new YamlConfiguration();
            y.options().pathSeparator('|');   // 權限節點名稱本身含點
            y.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            String node = "permissions|" + GameModeSwitcherSettings.PERMISSION;
            Assertions.assertTrue(y.isConfigurationSection(node), "plugin.yml 需要宣告 " + GameModeSwitcherSettings.PERMISSION);
            Assertions.assertEquals("false", String.valueOf(y.get(node + "|default")),
                    "預設不可給任何人（OP 本來就能用切換器）");
        }
    }

    @Test
    void defaultConfigHasSwitcherOn() throws Exception {
        try (var in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            GameModeSwitcherSettings s = GameModeSwitcherSettings.load(y);
            Assertions.assertTrue(s.enabled());
            Assertions.assertEquals(30, s.resyncSeconds());
        }
    }
}
