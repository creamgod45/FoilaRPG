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
        Assertions.assertEquals(Set.of("warrior", "ranger", "mage", "priest", "guardian", "berserker", "sniper",
                        "trapper", "elementalist", "chronomancer", "cleric", "hexer"),
                reg.all().stream().map(RpgClass::id).collect(Collectors.toSet()));
        Assertions.assertEquals(Set.of("warrior", "ranger", "mage", "priest"),
                reg.all().stream().filter(RpgClass::defaultClass).map(RpgClass::id).collect(Collectors.toSet()));
        Assertions.assertEquals(dev.foila.rpg.core.ResourceKind.RAGE, reg.find("warrior").orElseThrow().resource());
        Assertions.assertEquals(dev.foila.rpg.core.ResourceKind.ENERGY, reg.find("ranger").orElseThrow().resource());
        Assertions.assertEquals(dev.foila.rpg.core.ResourceKind.MANA, reg.find("cleric").orElseThrow().resource(),
                "進階職業沿用來源職業的資源");
        Assertions.assertEquals(30, reg.find("guardian").orElseThrow().advanceLevel());
        Assertions.assertEquals(Set.of("guardian", "warrior"), reg.lineage("guardian"));
    }

    @Test
    void defaultSkillTreeValidatesAgainstDefaultClasses() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        RpgClass.Registry reg = new RpgClass.Registry(s.classes());
        java.util.Map<String, String> parents = new java.util.HashMap<>();
        reg.all().stream().filter(RpgClass::advanced).forEach(c -> parents.put(c.id(), c.parentClass()));
        SkillTree tree = Settings.loadSkills(resource("skills.yml"),
                reg.all().stream().map(RpgClass::id).collect(Collectors.toSet()), parents);
        Assertions.assertEquals(88, tree.all().size());
        Assertions.assertEquals(1, tree.maxUltimates());
        Assertions.assertEquals(Set.of("fire"), tree.find("fireball").orElseThrow().active().tags(), "技能標籤");
        Assertions.assertEquals(Set.of("fire", "holy"), tree.find("holy_fire").orElseThrow().active().tags());
        Assertions.assertEquals(Set.of(), tree.find("heavy_strike").orElseThrow().active().tags(), "沒寫標籤就是空的");
        for (String cls : List.of("warrior", "ranger", "mage", "priest")) {
            List<SkillTree.Skill> own = tree.forClass(cls);
            Assertions.assertEquals(3, own.stream().map(SkillTree.Skill::branch).distinct().count(), cls + " 三條分支");
            Assertions.assertEquals(3, own.stream().filter(k -> k.type() == SkillTree.Type.ULTIMATE).count(),
                    cls + " 每條分支一個終極技能");
            Assertions.assertTrue(own.stream().filter(k -> k.type() == SkillTree.Type.ACTIVE).count() >= 6, cls);
        }
        dev.foila.rpg.config.SkillSystemSettings sys = dev.foila.rpg.config.SkillSystemSettings.load(
                resource("config.yml"), Set.of("rpg", "city"), new java.util.ArrayList<>());
        Assertions.assertEquals(Set.of("rpg"), sys.allowedGroups());
        Assertions.assertEquals(50_000L, sys.resetCostCents(0));
        Assertions.assertEquals(75_000L, sys.resetCostCents(1));
        Assertions.assertEquals(5_000_000L, sys.resetCostCents(50));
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

    @Test
    void defaultEquipmentLoads() throws Exception {
        java.util.List<String> problems = new java.util.ArrayList<>();
        dev.foila.rpg.gear.GearSettings g = dev.foila.rpg.gear.GearSettings.load(resource("equipment.yml"),
                Set.of("rpg", "city"), m -> true, problems);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertEquals(5, g.rules().rarities().size());
        Assertions.assertEquals("legendary", g.rules().rarities().get(4).id());
        Assertions.assertEquals(19, g.rules().templates().size());
        Assertions.assertEquals(10, g.rules().maxEnhance());
        Assertions.assertEquals(0.8, g.rules().successRate(5), 1e-9, "+6 起有失敗率");
        Assertions.assertEquals(1.0, g.rules().successRate(4), 1e-9);
        Assertions.assertTrue(g.rules().affixes().get("of_might").slots().contains(dev.foila.rpg.core.gear.GearSlot.BOOTS));
    }
}
