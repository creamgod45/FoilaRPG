package dev.foila.rpg.resourcepack;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

class PackSettingsTest {

    static YamlConfiguration bundled() throws Exception {
        try (var in = PackSettingsTest.class.getClassLoader().getResourceAsStream("resourcepack.yml")) {
            Assertions.assertNotNull(in, "jar 裡要有 resourcepack.yml");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void bundledDefaultsAreOffAndValid() throws Exception {
        PackSettings s = PackSettings.load(bundled());
        Assertions.assertFalse(s.enabled(), "預設關閉：換上新 jar 不會動到玩家的材質包");
        Assertions.assertEquals(PackSource.AUTO, s.source());
        Assertions.assertEquals(PackPolicy.Reaction.KICK, s.onDecline());
        Assertions.assertEquals(PackPolicy.Reaction.WARN, s.onFail());
        Assertions.assertTrue(s.backupManifest().startsWith("https://"));
        Assertions.assertEquals("Cloudflare → AWS", String.join(" → ",
                s.source().order().stream().map(s::label).toList()));
    }

    @Test
    void sourceCanBeSwitched() throws Exception {
        YamlConfiguration y = bundled();
        y.set("source", "auto-backup");
        PackSettings s = PackSettings.load(y);
        Assertions.assertEquals(PackSource.AUTO_BACKUP, s.source());
        Assertions.assertEquals(PackSource.BACKUP, s.withSource(PackSource.BACKUP).source());
    }

    @Test
    void rejectsBadValues() throws Exception {
        YamlConfiguration y = bundled();
        y.set("source", "cloudflare-only");
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackSettings.load(y));

        YamlConfiguration z = bundled();
        z.set("enabled", true);
        z.set("manifest.backup", "");
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackSettings.load(z));

        YamlConfiguration w = bundled();
        w.set("manifest.primary", "http://not-https.example.com/m.json");
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackSettings.load(w));

        YamlConfiguration v = bundled();
        v.set("on-fail", "explode");
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackSettings.load(v));
    }

    @Test
    void emptyFileMeansDisabled() throws InvalidConfigurationException {
        Assertions.assertFalse(PackSettings.load(new YamlConfiguration()).enabled());
    }
}
