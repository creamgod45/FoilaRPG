package dev.foila.rpg.config;

import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** 驗證 jar 內建的預設設定可以通過驗證，且資料庫連線池的預設值有效。 */
class ConfigDefaultsTest {

    private static YamlConfiguration resource(String name) throws Exception {
        try (var in = ConfigDefaultsTest.class.getClassLoader().getResourceAsStream(name)) {
            Assertions.assertNotNull(in, "找不到資源 " + name);
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void defaultConfigLoadsAndPoolDefaultsAreSane() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        Settings.DbSettings db = s.db();
        Assertions.assertEquals(8, db.maxPoolSize());
        Assertions.assertEquals(2, db.minIdle());
        Assertions.assertEquals(5000L, db.connectionTimeoutMs());
        Assertions.assertEquals(4, db.workerThreads());
        Assertions.assertEquals(10000L, db.statementTimeoutMs());
        Assertions.assertEquals(0.4, s.formulas().combat().maxEvadeChance(), 1e-9);
        Assertions.assertEquals(60, s.levelCap());
        Assertions.assertEquals(Settings.CONFIG_VERSION,
                resource("config.yml").getInt("config-version"));
    }

    @Test
    void everyDerivedStatHasAFormulaAndTwoClassesLoad() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        for (DerivedStat d : DerivedStat.values()) {
            Assertions.assertNotNull(s.formulas().get(d), "缺少公式 " + d);
        }
        RpgClass.Registry reg = new RpgClass.Registry(s.classes());
        Assertions.assertEquals(Set.of("warrior", "ranger"),
                reg.all().stream().map(RpgClass::id).collect(Collectors.toSet()));
    }

    @Test
    void defaultSkillTreeValidatesAgainstDefaultClasses() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        SkillTree tree = Settings.loadSkills(resource("skills.yml"), Set.of("warrior", "ranger"));
        Assertions.assertEquals(6, tree.all().size());
        Assertions.assertNotNull(s);
    }

    @Test
    void missingPasswordIsRejected() throws Exception {
        var ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> Settings.load(resource("config.yml"), Map.of()));
        Assertions.assertTrue(ex.getMessage().contains("資料庫密碼未設定"), ex.getMessage());
    }

    @Test
    void economyDefaultsReplaceOtherEconomyPluginsWithSeparateCurrencies() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        Assertions.assertEquals(0L, s.economy().startingBalanceCents());
        Assertions.assertTrue(s.economy().registerVault());
        Assertions.assertEquals(org.bukkit.plugin.ServicePriority.Highest, s.economy().vaultPriority());
        Assertions.assertEquals("金幣", s.economy().currencySingular());
        Assertions.assertEquals(List.of("rpg", "city"),
                s.economy().currencies().stream().map(dev.foila.rpg.economy.CurrencyDef::id).toList());
        Assertions.assertEquals("rpg", s.economy().defaultCurrency());
        Assertions.assertEquals("城市幣", s.economy().currencies().get(1).singular());
        Assertions.assertEquals(1L, s.economy().payMinCents());
        Assertions.assertEquals("player_uuid", s.economy().cmiImport().uuidColumn());
        Assertions.assertEquals("rpg", s.economy().cmiImport().targetCurrency());
    }

    @Test
    void badVaultPriorityAndNegativeStartingBalanceAreRejected() throws Exception {
        YamlConfiguration cfg = resource("config.yml");
        cfg.set("economy.vault-priority", "BOGUS");
        cfg.set("economy.currencies.city.starting-balance", -1);
        cfg.set("world-groups.default-wallet", "gold");
        cfg.set("economy.cmi-import.table", "users; DROP");
        var ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> Settings.load(cfg, Map.of("FOILA_DB_PASSWORD", "test-only")));
        Assertions.assertTrue(ex.getMessage().contains("economy.vault-priority"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("economy.currencies.city.starting-balance"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("world-groups.default-wallet"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("economy.cmi-import.table"), ex.getMessage());
    }

    @Test
    void badPoolSettingsAreRejected() throws Exception {
        YamlConfiguration cfg = resource("config.yml");
        cfg.set("database.pool.maximum-pool-size", 0);
        cfg.set("database.pool.minimum-idle", 9);
        var ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> Settings.load(cfg, Map.of("FOILA_DB_PASSWORD", "test-only")));
        Assertions.assertTrue(ex.getMessage().contains("maximum-pool-size"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("minimum-idle"), ex.getMessage());
    }

    @Test
    void eliteMobsDefaultsAreNeutralAndBadValuesAreRejected() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        Assertions.assertEquals(Settings.EliteMobsSettings.DEFAULTS, s.elitemobs());
        Assertions.assertEquals(Settings.MythicMobsSettings.DEFAULTS, s.mythicmobs());

        YamlConfiguration badMythic = resource("config.yml");
        badMythic.set("mythicmobs.damage-to-mob-multiplier", -0.5);
        var mex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> Settings.load(badMythic, Map.of("FOILA_DB_PASSWORD", "test-only")));
        Assertions.assertTrue(mex.getMessage().contains("mythicmobs.damage-to-mob-multiplier"), mex.getMessage());

        YamlConfiguration missing = resource("config.yml");
        missing.set("elitemobs", null);
        Assertions.assertEquals(Settings.EliteMobsSettings.DEFAULTS,
                Settings.load(missing, Map.of("FOILA_DB_PASSWORD", "test-only")).elitemobs());

        YamlConfiguration cfg = resource("config.yml");
        cfg.set("elitemobs.elite-to-player-base", "bogus");
        cfg.set("elitemobs.damage-to-player-multiplier", -1);
        cfg.set("elitemobs.blocking-reduction", 2);
        var ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> Settings.load(cfg, Map.of("FOILA_DB_PASSWORD", "test-only")));
        Assertions.assertTrue(ex.getMessage().contains("elite-to-player-base"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("damage-to-player-multiplier"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("blocking-reduction"), ex.getMessage());

        YamlConfiguration em = resource("config.yml");
        em.set("elitemobs.elite-to-player-base", "EliteMobs");
        Assertions.assertEquals(Settings.EliteDamageBase.ELITEMOBS,
                Settings.load(em, Map.of("FOILA_DB_PASSWORD", "test-only")).elitemobs().eliteToPlayerBase());
    }

    @Test
    void badStatementTimeoutAndEvadeCapAreRejected() throws Exception {
        YamlConfiguration cfg = resource("config.yml");
        cfg.set("database.pool.statement-timeout-ms", 50);
        cfg.set("combat.max-evade-chance", 1.5);
        var ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> Settings.load(cfg, Map.of("FOILA_DB_PASSWORD", "test-only")));
        Assertions.assertTrue(ex.getMessage().contains("statement-timeout-ms"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("max-evade-chance"), ex.getMessage());

        YamlConfiguration off = resource("config.yml");
        off.set("database.pool.statement-timeout-ms", 0);
        Assertions.assertEquals(0L, Settings.load(off, Map.of("FOILA_DB_PASSWORD", "test-only")).db().statementTimeoutMs());
    }
}
