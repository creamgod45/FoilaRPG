package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;
import dev.foila.rpg.config.Settings;
import dev.foila.rpg.config.migration.ConfigV14WorldModes;
import dev.foila.rpg.config.migration.ConfigMigration;
import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.ModeProfile;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.core.StatModifier;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 世界模式：城市不帶職業與技能、只有體能類屬性生效；設定讀取與 v14 遷移。 */
class WorldModeTest {

    private static YamlConfiguration resource(String name) throws Exception {
        try (var in = WorldModeTest.class.getClassLoader().getResourceAsStream(name)) {
            Assertions.assertNotNull(in, "找不到資源 " + name);
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void cityIgnoresClassSkillsAndMagicAttributes() throws Exception {
        Settings s = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        RpgClass.Registry reg = new RpgClass.Registry(s.classes());
        RpgClass mage = reg.find("mage").orElseThrow();
        // 一個有屬性加成的被動技能（任何職業都可以，只要有修飾）
        SkillTree tree = new SkillTree(List.of(new SkillTree.Skill("test_passive", "mage", "測試被動", 1, List.of(),
                List.of(new StatModifier("str", StatModifier.Operation.ADD, 7),
                        new StatModifier("mp", StatModifier.Operation.ADD, 100)))),
                reg.all().stream().map(RpgClass::id).collect(Collectors.toSet()));
        PlayerProfile.Snapshot snap = new PlayerProfile.Snapshot(UUID.randomUUID(), "a", "mage", 10, 0L, 0, 0,
                Map.of(PrimaryAttribute.STR, 3, PrimaryAttribute.AGI, 2, PrimaryAttribute.INT, 5,
                        PrimaryAttribute.LUK, 4), Set.of("test_passive"));
        List<StatModifier> extra = List.of(new StatModifier("int", StatModifier.Operation.ADD, 10),
                new StatModifier("agi", StatModifier.Operation.ADD, 1),
                new StatModifier("matk", StatModifier.Operation.ADD, 50));

        StatCalculator.Result rpg = StatCalculator.compute(snap, mage, tree, s.formulas(), extra, ModeProfile.FULL);
        StatCalculator.Result city = StatCalculator.compute(snap, mage, tree, s.formulas(), extra,
                ModeProfile.CITY_DEFAULT);

        // RPG：職業起始值、被動技能、裝備都算
        Assertions.assertTrue(rpg.primary(PrimaryAttribute.INT) > 15, "法師的智力含職業起始值");
        Assertions.assertTrue(rpg.primary(PrimaryAttribute.STR) > 10, "職業起始 + 分配 + 被動 +7");
        Assertions.assertTrue(rpg.derived(DerivedStat.MP) > 100);

        // 城市：沒有職業與技能，只有分配的體能類屬性（含裝備對它們的加成）
        Assertions.assertEquals(3.0, city.primary(PrimaryAttribute.STR), 1e-9, "不帶職業起始值與被動");
        Assertions.assertEquals(3.0, city.primary(PrimaryAttribute.AGI), 1e-9, "分配 2 + 裝備 1");
        Assertions.assertEquals(0.0, city.primary(PrimaryAttribute.VIT), 1e-9);
        Assertions.assertEquals(0.0, city.primary(PrimaryAttribute.INT), 1e-9, "智力在城市不生效");
        Assertions.assertEquals(0.0, city.primary(PrimaryAttribute.LUK), 1e-9);
        Assertions.assertEquals(0.0, city.primary(PrimaryAttribute.DEX), 1e-9);
        Assertions.assertEquals(0.0, city.derived(DerivedStat.MP), 1e-9, "城市的魔力上限是 0");
        Assertions.assertEquals(0.0, city.derived(DerivedStat.MATK), 1e-9, "魔攻與裝備的魔攻加成都不算");
        Assertions.assertEquals(0.0, city.derived(DerivedStat.COOLDOWN_REDUCTION), 1e-9);
        Assertions.assertEquals(100.0, city.derived(DerivedStat.HP), 1e-9, "城市起始最大生命 100（體力 0）");
        Assertions.assertEquals(20.0, StatCalculator.compute(snap, mage, tree, s.formulas(), extra,
                new ModeProfile(false, false, ModeProfile.CITY_DEFAULT.attributes(), ModeProfile.CITY_DEFAULT.zeroDerived()))
                .derived(DerivedStat.HP), 1e-9, "沒設 base-health 時照公式（20 + 體力）");
        Assertions.assertTrue(city.derived(DerivedStat.MOVE_SPEED) > 0.1, "敏捷照樣加移動速度");
    }

    @Test
    void defaultConfigMapsGroupsToModes() throws Exception {
        YamlConfiguration cfg = resource("config.yml");
        WorldGroups groups = WorldGroupsConfig.load(cfg, null);
        WorldModeRules r = WorldModeConfig.load(cfg, groups.inventoryGroups());
        Assertions.assertEquals(WorldMode.RPG, r.modeOfGroup(groups.inventoryGroupOf("world")));
        Assertions.assertEquals(WorldMode.CITY, r.modeOfGroup(groups.inventoryGroupOf("city")));
        Assertions.assertEquals(WorldMode.CITY, r.modeOfGroup(groups.inventoryGroupOf("city_pvp")));
        Assertions.assertEquals(ModeProfile.CITY_DEFAULT, r.profile(WorldMode.CITY));
        Assertions.assertEquals(ModeProfile.FULL, r.profile(WorldMode.RPG));
    }

    @Test
    void missingSectionGuessesCityGroupsAndBadValuesAreRejected() {
        YamlConfiguration cfg = new YamlConfiguration();
        WorldModeRules guessed = WorldModeConfig.load(cfg, Set.of("rpg", "city", "city-pvp", "dungeon"));
        Assertions.assertEquals(WorldMode.CITY, guessed.modeOfGroup("city-pvp"));
        Assertions.assertEquals(WorldMode.RPG, guessed.modeOfGroup("dungeon"));

        cfg.set("world-modes.default", "space");
        cfg.set("world-modes.modes.city.attributes", List.of("str", "charm"));
        cfg.set("world-modes.modes.city.zero-derived", List.of("hp"));
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> WorldModeConfig.load(cfg, Set.of("rpg")));
        Assertions.assertTrue(ex.getMessage().contains("world-modes.default"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("charm"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("hp"), ex.getMessage());
    }

    @Test
    void customCityProfileIsRead() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-modes.groups.city", "city");
        cfg.set("world-modes.modes.city.attributes", List.of("str", "vit", "agi", "dex"));
        WorldModeRules r = WorldModeConfig.load(cfg, Set.of("rpg", "city"));
        ModeProfile city = r.profile(WorldMode.CITY);
        Assertions.assertFalse(city.classes(), "沒寫的鍵用城市預設");
        Assertions.assertTrue(city.active(PrimaryAttribute.DEX));
        Assertions.assertFalse(city.active(PrimaryAttribute.INT));
        Assertions.assertTrue(city.zeroDerived().contains(DerivedStat.MP));
        Assertions.assertEquals(WorldMode.RPG, r.modeOfGroup("rpg"), "沒列的群組用 default");
    }

    @Test
    void v14MigrationWritesEveryInventoryGroup() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-groups.default-inventory", "rpg");
        cfg.set("world-groups.inventories.city", List.of("city", "city_*"));
        cfg.set("world-groups.inventories.city-pvp", List.of("city_pvp*"));
        cfg.set("world-groups.inventories.arena", List.of("arena"));
        ConfigMigration.Changes changes = new ConfigMigration.Changes();
        new ConfigV14WorldModes().apply(cfg, changes);
        Assertions.assertEquals("rpg", cfg.getString("world-modes.groups.rpg"));
        Assertions.assertEquals("city", cfg.getString("world-modes.groups.city"));
        Assertions.assertEquals("city", cfg.getString("world-modes.groups.city-pvp"));
        Assertions.assertEquals("rpg", cfg.getString("world-modes.groups.arena"));
        WorldModeRules r = WorldModeConfig.load(cfg, Set.of("rpg", "city", "city-pvp", "arena"));
        Assertions.assertEquals(ModeProfile.CITY_DEFAULT, r.profile(WorldMode.CITY));

        cfg.set("world-modes.groups.arena", "city");
        new ConfigV14WorldModes().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals("city", cfg.getString("world-modes.groups.arena"), "已有 world-modes 不動");
    }

    @Test
    void menuKeyDefaultsAndParsing() throws Exception {
        WorldModeRules d = WorldModeConfig.load(resource("config.yml"), Set.of("rpg", "city"));
        MenuKey key = d.menuKey();
        Assertions.assertTrue(key.enabled());
        MenuKey.Command city = key.commandFor(WorldMode.CITY).orElseThrow();
        Assertions.assertFalse(city.console());
        Assertions.assertEquals("cm", city.command());
        MenuKey.Command rpg = key.commandFor(WorldMode.RPG).orElseThrow();
        Assertions.assertTrue(rpg.console());
        Assertions.assertEquals("zm open player_main Steve", rpg.forPlayer("Steve"));

        Assertions.assertEquals("cm", MenuKey.Command.parse("/cm").command(), "開頭的 / 拿掉");
        Assertions.assertFalse(MenuKey.Command.parse("cm").console(), "沒寫前綴當作 player");
        Assertions.assertEquals("warp: spawn", MenuKey.Command.parse("warp: spawn").command(), "不認得的前綴是指令的一部分");

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-modes.menu-key.enabled", false);
        cfg.set("world-modes.menu-key.commands.city", "");
        MenuKey off = WorldModeConfig.load(cfg, Set.of("rpg", "city")).menuKey();
        Assertions.assertFalse(off.enabled());
        Assertions.assertTrue(off.commandFor(WorldMode.CITY).isEmpty(), "空字串 = 這個模式不處理");
        Assertions.assertTrue(off.commandFor(WorldMode.RPG).isPresent(), "沒寫的模式用預設");
    }

    @Test
    void v14MigrationAddsMenuKey() {
        YamlConfiguration cfg = new YamlConfiguration();
        new ConfigV14WorldModes().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertTrue(cfg.getBoolean("world-modes.menu-key.enabled"));
        Assertions.assertEquals("player: cm", cfg.getString("world-modes.menu-key.commands.city"));
        Assertions.assertEquals("console: zm open player_main %player%", cfg.getString("world-modes.menu-key.commands.rpg"));
    }

    @Test
    void progressionGroupsDefaultToModeAndCanBeConfigured() throws Exception {
        WorldModeRules d = WorldModeConfig.load(resource("config.yml"), Set.of("rpg", "city"));
        Assertions.assertEquals("rpg", d.progressionOfGroup("rpg"));
        Assertions.assertEquals("city", d.progressionOfGroup("city"));

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-modes.groups.rpg", "rpg");
        cfg.set("world-modes.groups.city", "city");
        cfg.set("world-modes.groups.city-pvp", "city");
        cfg.set("world-modes.groups.arena", "rpg");
        WorldModeRules byMode = WorldModeConfig.load(cfg, Set.of("rpg", "city", "city-pvp", "arena"));
        Assertions.assertEquals("city", byMode.progressionOfGroup("city-pvp"), "沒寫 progression：跟著模式");
        Assertions.assertEquals("rpg", byMode.progressionOfGroup("arena"));
        Assertions.assertEquals("rpg", byMode.progressionOfGroup("unknown"), "沒列的群組用預設模式");

        cfg.set("world-modes.progression.duel", List.of("arena"));
        WorldModeRules custom = WorldModeConfig.load(cfg, Set.of("rpg", "city", "city-pvp", "arena"));
        Assertions.assertEquals("duel", custom.progressionOfGroup("arena"));
        Assertions.assertEquals("rpg", custom.progressionOfGroup("rpg"));

        cfg.set("world-modes.progression.other", List.of("arena"));
        cfg.set("world-modes.progression.Bad Name", List.of("city"));
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> WorldModeConfig.load(cfg, Set.of("rpg", "city", "city-pvp", "arena")));
        Assertions.assertTrue(ex.getMessage().contains("同時列在"), ex.getMessage());
    }

    @Test
    void v15MigrationAddsProgressionByModeAndFreeAdvance() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-modes.default", "rpg");
        cfg.set("world-modes.groups.rpg", "rpg");
        cfg.set("world-modes.groups.city", "city");
        cfg.set("world-modes.groups.city-pvp", "city");
        new dev.foila.rpg.config.migration.ConfigV15ProgressionAndAdvance().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(List.of("rpg"), cfg.getStringList("world-modes.progression.rpg"));
        Assertions.assertEquals(List.of("city", "city-pvp"), cfg.getStringList("world-modes.progression.city"));
        Assertions.assertEquals(0, cfg.getInt("class-advance.cost"));
        Assertions.assertEquals("rpg", cfg.getString("class-advance.currency"));
        WorldModeRules r = WorldModeConfig.load(cfg, Set.of("rpg", "city", "city-pvp"));
        Assertions.assertEquals("city", r.progressionOfGroup("city-pvp"));

        cfg.set("class-advance.cost", 300);
        new dev.foila.rpg.config.migration.ConfigV15ProgressionAndAdvance().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(300, cfg.getInt("class-advance.cost"), "已有的區段不動");
    }

    @Test
    void classAdvanceCostsLoadAndValidate() throws Exception {
        Set<String> classes = Set.of("warrior", "sniper", "ranger");
        Assertions.assertTrue(dev.foila.rpg.config.ClassAdvanceSettings.load(resource("config.yml"), Set.of("rpg", "city"),
                classes, m -> true, new java.util.ArrayList<>()).costOf("sniper").free(), "預設免費");
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("class-advance.cost", 250.5);
        cfg.set("class-advance.items", List.of("DIAMOND:5", "BOOK"));
        cfg.set("class-advance.per-class.sniper.cost", 1000);
        cfg.set("class-advance.per-class.sniper.items", List.of());
        java.util.List<String> problems = new java.util.ArrayList<>();
        var s = dev.foila.rpg.config.ClassAdvanceSettings.load(cfg, Set.of("rpg"), classes, m -> true, problems);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertEquals(25050, s.costOf("warrior").cents());
        Assertions.assertEquals(List.of(new dev.foila.rpg.config.ClassAdvanceSettings.ItemCost("DIAMOND", 5),
                new dev.foila.rpg.config.ClassAdvanceSettings.ItemCost("BOOK", 1)), s.costOf("warrior").items());
        Assertions.assertEquals(100000, s.costOf("sniper").cents());
        Assertions.assertTrue(s.costOf("sniper").items().isEmpty());

        cfg.set("class-advance.currency", "gems");
        cfg.set("class-advance.items", List.of("NOPE:2", "DIAMOND:x"));
        cfg.set("class-advance.per-class.ghost.cost", 1);
        problems.clear();
        dev.foila.rpg.config.ClassAdvanceSettings.load(cfg, Set.of("rpg"), classes, m -> !m.equals("NOPE"), problems);
        String all = String.join("；", problems);
        Assertions.assertTrue(all.contains("gems"), all);
        Assertions.assertTrue(all.contains("NOPE"), all);
        Assertions.assertTrue(all.contains("DIAMOND:x"), all);
        Assertions.assertTrue(all.contains("ghost"), all);
    }

    @Test
    void attributePointsAndAdvanceCheckDoNotOverspend() {
        PlayerProfile p = new PlayerProfile(new PlayerProfile.Snapshot(UUID.randomUUID(), "a", "ranger", 30, 0L, 0, 4,
                Map.of(), Set.of()));
        Assertions.assertEquals(4, p.spendAttributePoints(PrimaryAttribute.DEX, 5));
        Assertions.assertEquals(0, p.attributePoints());
        Assertions.assertEquals(0, p.spendAttributePoints(PrimaryAttribute.DEX, 1));
        Assertions.assertEquals(4, p.snapshot().allocated().get(PrimaryAttribute.DEX));
        RpgClass sniper = new RpgClass("sniper", "狙擊手", "", false, "ranger", 60, Map.of(), Map.of(),
                dev.foila.rpg.core.ResourceKind.ENERGY, 30);
        RpgClass guardian = new RpgClass("guardian", "守護者", "", false, "warrior", 60, Map.of(), Map.of(),
                dev.foila.rpg.core.ResourceKind.RAGE, 30);
        long rev = p.revision();
        Assertions.assertEquals(PlayerProfile.AdvanceResult.OK, p.checkAdvance(sniper));
        Assertions.assertEquals(PlayerProfile.AdvanceResult.WRONG_SOURCE_CLASS, p.checkAdvance(guardian));
        Assertions.assertEquals(rev, p.revision(), "檢查不改資料");
        Assertions.assertEquals("ranger", p.classId());
    }

    @Test
    void cityKillXpAndBaseHealthFromDefaultConfig() throws Exception {
        WorldModeRules r = WorldModeConfig.load(resource("config.yml"), Set.of("rpg", "city"));
        Assertions.assertEquals(100.0, r.profile(WorldMode.CITY).baseHealth());
        Assertions.assertNull(r.profile(WorldMode.RPG).baseHealth());
        Assertions.assertTrue(r.killXp(WorldMode.RPG).isEmpty(), "RPG 世界照 progression.mob-xp");
        KillXpTable t = r.killXp(WorldMode.CITY).orElseThrow();
        Assertions.assertEquals(6, t.ofType("ZOMBIE"));
        Assertions.assertEquals(3, t.ofType("SPIDER"));
        Assertions.assertEquals(20, t.citygen().get(KillXpTable.HOSTILE_PATROL));
        Assertions.assertEquals(25, t.citygen().get(KillXpTable.HOSTILE_SURVIVOR));
        Assertions.assertEquals(15, t.ofMythic("AnyMob"));
        Assertions.assertEquals(10, t.ofElite(3), "至少 min");
        Assertions.assertEquals(40, t.ofElite(20));
    }

    @Test
    void killXpValidationAndV16Migration() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-modes.groups.city", "city");
        cfg.set("world-modes.modes.city.classes", false);
        new dev.foila.rpg.config.migration.ConfigV16CityHealthAndKillXp().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(100, cfg.getInt("world-modes.modes.city.base-health"));
        Assertions.assertEquals(6, cfg.getInt("world-modes.modes.city.kill-xp.types.ZOMBIE"));
        WorldModeRules r = WorldModeConfig.load(cfg, Set.of("city"));
        Assertions.assertEquals(25, r.killXp(WorldMode.CITY).orElseThrow().citygen().get(KillXpTable.HOSTILE_SURVIVOR));

        cfg.set("world-modes.modes.city.base-health", 80);
        new dev.foila.rpg.config.migration.ConfigV16CityHealthAndKillXp().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(80, cfg.getInt("world-modes.modes.city.base-health"), "已有的值不動");

        cfg.set("world-modes.modes.city.base-health", 0);
        cfg.set("world-modes.modes.city.kill-xp.types.ZOMBIE", -1);
        cfg.set("world-modes.modes.city.kill-xp.citygen.friendly", 5);
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> WorldModeConfig.load(cfg, Set.of("city")));
        Assertions.assertTrue(ex.getMessage().contains("base-health"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("ZOMBIE"), ex.getMessage());
        Assertions.assertTrue(ex.getMessage().contains("friendly"), ex.getMessage());
    }
    @Test
    void cityMobDamageMultiplierAndV17Migration() throws Exception {
        WorldModeRules def = WorldModeConfig.load(resource("config.yml"), Set.of("rpg", "city"));
        Assertions.assertEquals(5.0, def.profile(WorldMode.CITY).mobDamage(), 1e-9, "城市怪物打玩家 ×5");
        Assertions.assertEquals(1.0, def.profile(WorldMode.RPG).mobDamage(), 1e-9, "RPG 世界不變");

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("world-modes.groups.city", "city");
        cfg.set("world-modes.modes.city.classes", false);
        new dev.foila.rpg.config.migration.ConfigV17CityMobDamage().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(5, cfg.getInt("world-modes.modes.city.mob-damage-multiplier"));
        cfg.set("world-modes.modes.city.mob-damage-multiplier", 3);
        new dev.foila.rpg.config.migration.ConfigV17CityMobDamage().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(3, cfg.getInt("world-modes.modes.city.mob-damage-multiplier"), "已有的值不動");
        Assertions.assertEquals(3.0, WorldModeConfig.load(cfg, Set.of("city")).profile(WorldMode.CITY).mobDamage(), 1e-9);

        YamlConfiguration noCity = new YamlConfiguration();
        new dev.foila.rpg.config.migration.ConfigV17CityMobDamage().apply(noCity, new ConfigMigration.Changes());
        Assertions.assertFalse(noCity.contains("world-modes.modes.city"), "沒有城市模式不補");

        cfg.set("world-modes.modes.city.mob-damage-multiplier", 0);
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> WorldModeConfig.load(cfg, Set.of("city")));
        Assertions.assertTrue(ex.getMessage().contains("mob-damage-multiplier"), ex.getMessage());

        Assertions.assertEquals(22.5, dev.foila.rpg.listener.ModeMobDamageListenerAccess.scaled(4.5, 5), 1e-9);
        Assertions.assertEquals(4.5, dev.foila.rpg.listener.ModeMobDamageListenerAccess.scaled(4.5, Double.NaN), 1e-9);
    }
    @Test
    void creativeAndSpectatorIgnoreFKeyAndV18Migration() throws Exception {
        YamlConfiguration def = resource("config.yml");
        MenuKey key = WorldModeConfig.load(def, Set.of("rpg", "city")).menuKey();
        Assertions.assertFalse(key.gameModeAllowed("CREATIVE"), "創造模式 Shift+F 照原版");
        Assertions.assertFalse(key.gameModeAllowed("SPECTATOR"));
        Assertions.assertTrue(key.gameModeAllowed("SURVIVAL"));
        List<String> problems = new java.util.ArrayList<>();
        dev.foila.rpg.config.SkillSystemSettings skills =
                dev.foila.rpg.config.SkillSystemSettings.load(def, Set.of("rpg", "city"), problems);
        Assertions.assertTrue(problems.isEmpty(), problems.toString());
        Assertions.assertFalse(skills.gameModeAllowed("CREATIVE"), "創造模式 F 不切換技能模式");
        Assertions.assertTrue(skills.gameModeAllowed("ADVENTURE"));
        Assertions.assertFalse(dev.foila.rpg.config.SkillSystemSettings.DEFAULTS.gameModeAllowed("CREATIVE"),
                "沒寫設定也預設略過創造模式");

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("skill-system.enabled", true);
        cfg.set("world-modes.menu-key.enabled", true);
        new dev.foila.rpg.config.migration.ConfigV18IgnoreGameModes().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertEquals(List.of("CREATIVE", "SPECTATOR"), cfg.getStringList("skill-system.ignore-gamemodes"));
        Assertions.assertEquals(List.of("CREATIVE", "SPECTATOR"), cfg.getStringList("world-modes.menu-key.ignore-gamemodes"));
        cfg.set("skill-system.ignore-gamemodes", List.of());
        new dev.foila.rpg.config.migration.ConfigV18IgnoreGameModes().apply(cfg, new ConfigMigration.Changes());
        Assertions.assertTrue(cfg.getStringList("skill-system.ignore-gamemodes").isEmpty(), "已有的值不動");
        problems.clear();
        Assertions.assertTrue(dev.foila.rpg.config.SkillSystemSettings.load(cfg, Set.of(), problems)
                .gameModeAllowed("CREATIVE"), "[] = 每個模式都偵測");

        cfg.set("world-modes.menu-key.ignore-gamemodes", List.of("creative", "god"));
        IllegalArgumentException ex = Assertions.assertThrows(IllegalArgumentException.class,
                () -> WorldModeConfig.load(cfg, Set.of("rpg")));
        Assertions.assertTrue(ex.getMessage().contains("god"), ex.getMessage());
    }
}
