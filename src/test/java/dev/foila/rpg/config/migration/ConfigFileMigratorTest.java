package dev.foila.rpg.config.migration;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.migration.BackupIndex;
import dev.foila.rpg.migration.FileMigrationLog;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/** 設定檔逐版遷移：用 git 歷史中真實的舊版 config.yml。 */
class ConfigFileMigratorTest {

    private static void copyResource(String name, Path target) throws Exception {
        try (InputStream in = ConfigFileMigratorTest.class.getClassLoader().getResourceAsStream(name)) {
            Assertions.assertNotNull(in, "找不到 " + name);
            Files.createDirectories(target.getParent());
            Files.copy(in, target);
        }
    }

    private static ConfigFileMigrator migrator(Path dir) {
        return new ConfigFileMigrator(dir, new FileMigrationLog(dir.resolve("logs").resolve("config-migration.log"), null));
    }

    private static String log(Path dir) throws Exception {
        return Files.readString(dir.resolve("logs").resolve("config-migration.log"), StandardCharsets.UTF_8);
    }

    @Test
    void v2FileUpgradesStepByStepKeepingUserValues(@TempDir Path dir) throws Exception {
        Path cfgFile = dir.resolve("config.yml");
        copyResource("history/config-v2-b9a9594.yml", cfgFile);
        // 使用者改過的值，以及使用者刻意刪掉的鍵
        YamlConfiguration user = YamlConfiguration.loadConfiguration(cfgFile.toFile());
        user.set("progression.level-cap", 80);
        user.set("database.username", "custom_user");
        user.set("database.pool.worker-threads", 9);       // v3 才會新增的鍵，使用者先手動加了
        user.set("progression.mob-xp.ZOMBIE", null);       // 刪掉預設怪物經驗
        user.save(cfgFile.toFile());
        byte[] before = Files.readAllBytes(cfgFile);

        ConfigFileMigrator.Result r = migrator(dir).migrate(ConfigFileSpec.CONFIG, "test");

        Assertions.assertEquals(2, r.from());
        Assertions.assertEquals(Settings.CONFIG_VERSION, r.to());
        Assertions.assertEquals(List.of("v3 ConfigV3DatabasePool", "v4 ConfigV4Economy", "v5 ConfigV5DatabaseMigration",
                "v6 ConfigV6CombatAndDbTimeout", "v7 ConfigV7EliteMobsBridge", "v8 ConfigV8MythicMobsBridge", "v9 ConfigV9WorldInventoriesAndBags", "v10 ConfigV10ClientGameModeSwitcher", "v11 ConfigV11SplitCurrencies", "v12 ConfigV12WorldGroups", "v13 ConfigV13ClassesAndSkillSystem", "v14 ConfigV14WorldModes", "v15 ConfigV15ProgressionAndAdvance", "v16 ConfigV16CityHealthAndKillXp", "v17 ConfigV17CityMobDamage", "v18 ConfigV18IgnoreGameModes", "v19 ConfigV19ClassResetAndSkillMode", "v20 ConfigV20NotificationsAndXpBoost"), r.steps());
        YamlConfiguration after = YamlConfiguration.loadConfiguration(cfgFile.toFile());
        Assertions.assertEquals(20, after.getInt("config-version"));
        Assertions.assertEquals(80, after.getInt("progression.level-cap"), "使用者的值要保留");
        Assertions.assertEquals("custom_user", after.getString("database.username"));
        Assertions.assertEquals(9, after.getInt("database.pool.worker-threads"), "已存在的鍵不可被預設值覆蓋");
        Assertions.assertEquals(8, after.getInt("database.pool.maximum-pool-size"), "v3 新增的鍵");
        Assertions.assertEquals("HIGHEST", after.getString("economy.vault-priority"), "v4 新增 LOWEST，v11 把舊預設改成 HIGHEST");
        Assertions.assertEquals("金幣", after.getString("economy.currencies.rpg.singular"), "v11 從舊鍵搬過來");
        Assertions.assertFalse(after.contains("economy.currency-singular"), "v11 搬完刪掉舊鍵");
        Assertions.assertEquals("城市幣", after.getString("economy.currencies.city.singular"), "v11 新增的鍵");
        Assertions.assertEquals("manual", after.getString("database.migration.mode"), "v5 新增的鍵");
        Assertions.assertEquals(0.4, after.getDouble("combat.max-evade-chance"), 1e-9, "v6 新增的鍵");
        Assertions.assertEquals(10000, after.getLong("database.pool.statement-timeout-ms"), "v6 新增的鍵");
        Assertions.assertEquals("vanilla", after.getString("elitemobs.elite-to-player-base"), "v7 新增的鍵");
        Assertions.assertTrue(after.getBoolean("mythicmobs.enabled"), "v8 新增的鍵");
        Assertions.assertFalse(after.getBoolean("world-inventories.enabled", true), "v9 新增的鍵（預設關閉）");
        Assertions.assertEquals(List.of("city", "city_*"), after.getStringList("world-groups.inventories.city"),
                "v9 的 city 群組由 v12 搬到 world-groups，並加上 city_*");
        Assertions.assertFalse(after.contains("world-inventories.groups"), "v12 搬完刪掉舊鍵");
        Assertions.assertEquals(List.of("city"), after.getStringList("world-groups.wallets.city"));
        Assertions.assertEquals(List.of("rpg"), after.getStringList("world-groups.wallets.rpg"));
        Assertions.assertEquals(2, after.getInt("bags.types.small.rows"), "v9 新增的鍵");
        Assertions.assertTrue(after.getBoolean("client.gamemode-switcher.enabled"), "v10 新增的鍵（預設開啟）");
        Assertions.assertEquals(30, after.getInt("client.gamemode-switcher.resync-seconds"), "v10 新增的鍵");
        dev.foila.rpg.client.GameModeSwitcherSettings.load(after);
        dev.foila.rpg.inventory.WorldInventoryConfig.load(after);
        dev.foila.rpg.bag.BagConfig.load(after);
        Assertions.assertFalse(after.contains("progression.mob-xp.ZOMBIE"), "使用者刪掉的鍵不可被補回來");
        Assertions.assertTrue(after.getComments("database.migration.mode").stream().anyMatch(c -> c.contains("v5 新增")));
        Settings.load(after, Map.of("FOILA_DB_PASSWORD", "x"));   // 升級後的檔案要能通過驗證

        // 備份與清單
        Assertions.assertNotNull(r.backup());
        Assertions.assertArrayEquals(before, Files.readAllBytes(r.backup()), "備份是升級前的原檔");
        List<String> index = Files.readAllLines(dir.resolve("backups/config/backup-index.tsv"), StandardCharsets.UTF_8);
        Assertions.assertEquals(String.join("\t", ConfigFileMigrator.INDEX_COLUMNS), index.get(0));
        Assertions.assertTrue(index.get(1).contains("config.yml\t2\t20\t"));
        Assertions.assertTrue(index.get(1).contains(BackupIndex.sha256(r.backup())));

        String log = log(dir);
        Assertions.assertTrue(log.contains("開始 config-migrate（test），參數：config.yml v2 → v20"));
        Assertions.assertTrue(log.contains("v3 ConfigV3DatabasePool：新增 database.pool"));
        Assertions.assertTrue(log.contains("保留 database.pool.worker-threads = 9"));
        Assertions.assertTrue(log.contains("備份紀錄："));
        Assertions.assertTrue(log.contains("結束：成功，config.yml v2 → v20"));

        // 再跑一次不會再改、不會再備份
        ConfigFileMigrator.Result again = migrator(dir).migrate(ConfigFileSpec.CONFIG, "test");
        Assertions.assertFalse(again.changed());
        try (Stream<Path> s = Files.list(dir.resolve("backups/config"))) {
            Assertions.assertEquals(2, s.count(), "一份備份 + 清單");
        }
    }

    @Test
    void v3AndV4FilesUpgrade(@TempDir Path dir) throws Exception {
        copyResource("history/config-v3-c6b8fb4.yml", dir.resolve("a/config.yml"));
        copyResource("history/config-v4-614e797.yml", dir.resolve("b/config.yml"));
        Assertions.assertEquals(List.of("v4 ConfigV4Economy", "v5 ConfigV5DatabaseMigration", "v6 ConfigV6CombatAndDbTimeout",
                        "v7 ConfigV7EliteMobsBridge", "v8 ConfigV8MythicMobsBridge", "v9 ConfigV9WorldInventoriesAndBags", "v10 ConfigV10ClientGameModeSwitcher", "v11 ConfigV11SplitCurrencies", "v12 ConfigV12WorldGroups", "v13 ConfigV13ClassesAndSkillSystem", "v14 ConfigV14WorldModes", "v15 ConfigV15ProgressionAndAdvance", "v16 ConfigV16CityHealthAndKillXp", "v17 ConfigV17CityMobDamage", "v18 ConfigV18IgnoreGameModes", "v19 ConfigV19ClassResetAndSkillMode", "v20 ConfigV20NotificationsAndXpBoost"),
                migrator(dir.resolve("a")).migrate(ConfigFileSpec.CONFIG, "test").steps());
        Assertions.assertEquals(List.of("v5 ConfigV5DatabaseMigration", "v6 ConfigV6CombatAndDbTimeout",
                        "v7 ConfigV7EliteMobsBridge", "v8 ConfigV8MythicMobsBridge", "v9 ConfigV9WorldInventoriesAndBags", "v10 ConfigV10ClientGameModeSwitcher", "v11 ConfigV11SplitCurrencies", "v12 ConfigV12WorldGroups", "v13 ConfigV13ClassesAndSkillSystem", "v14 ConfigV14WorldModes", "v15 ConfigV15ProgressionAndAdvance", "v16 ConfigV16CityHealthAndKillXp", "v17 ConfigV17CityMobDamage", "v18 ConfigV18IgnoreGameModes", "v19 ConfigV19ClassResetAndSkillMode", "v20 ConfigV20NotificationsAndXpBoost"),
                migrator(dir.resolve("b")).migrate(ConfigFileSpec.CONFIG, "test").steps());
        for (String sub : List.of("a", "b")) {
            YamlConfiguration c = YamlConfiguration.loadConfiguration(dir.resolve(sub).resolve("config.yml").toFile());
            Settings s = Settings.load(c, Map.of("FOILA_DB_PASSWORD", "x"));
            Assertions.assertEquals(Settings.MigrationMode.MANUAL, s.migration().mode());
        }
    }

    @Test
    void v5FileGetsEvadeCapAndStatementTimeout(@TempDir Path dir) throws Exception {
        Path cfgFile = dir.resolve("config.yml");
        copyResource("history/config-v5-5f475e8.yml", cfgFile);
        YamlConfiguration user = YamlConfiguration.loadConfiguration(cfgFile.toFile());
        user.set("combat.min-hit-chance", 0.1);   // 使用者改過的值
        user.save(cfgFile.toFile());

        ConfigFileMigrator.Result r = migrator(dir).migrate(ConfigFileSpec.CONFIG, "test");
        Assertions.assertEquals(List.of("v6 ConfigV6CombatAndDbTimeout", "v7 ConfigV7EliteMobsBridge", "v8 ConfigV8MythicMobsBridge", "v9 ConfigV9WorldInventoriesAndBags", "v10 ConfigV10ClientGameModeSwitcher", "v11 ConfigV11SplitCurrencies", "v12 ConfigV12WorldGroups", "v13 ConfigV13ClassesAndSkillSystem", "v14 ConfigV14WorldModes", "v15 ConfigV15ProgressionAndAdvance", "v16 ConfigV16CityHealthAndKillXp", "v17 ConfigV17CityMobDamage", "v18 ConfigV18IgnoreGameModes", "v19 ConfigV19ClassResetAndSkillMode", "v20 ConfigV20NotificationsAndXpBoost"), r.steps());
        YamlConfiguration after = YamlConfiguration.loadConfiguration(cfgFile.toFile());
        Assertions.assertEquals(20, after.getInt("config-version"));
        Assertions.assertEquals(0.1, after.getDouble("combat.min-hit-chance"), 1e-9, "使用者的值要保留");
        Assertions.assertEquals(0.4, after.getDouble("combat.max-evade-chance"), 1e-9);
        Assertions.assertEquals(10000, after.getLong("database.pool.statement-timeout-ms"));
        Settings s = Settings.load(after, Map.of("FOILA_DB_PASSWORD", "x"));
        Assertions.assertEquals(0.4, s.formulas().combat().maxEvadeChance(), 1e-9);
        Assertions.assertEquals(10000, s.db().statementTimeoutMs());
    }

    @Test
    void v9EconomyMovesToCurrenciesAndOldDefaultPriorityBecomesHighest(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("a"));
        Files.createDirectories(dir.resolve("b"));
        String v9 = """
                config-version: 10
                economy:
                  currency-singular: 銀幣
                  currency-plural: 銀幣們
                  starting-balance: 12.5
                  register-vault: true
                  vault-priority: %s
                """;
        Files.writeString(dir.resolve("a/config.yml"), v9.formatted("LOWEST"), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("b/config.yml"), v9.formatted("HIGH"), StandardCharsets.UTF_8);

        ConfigFileMigrator.Result r = migrator(dir.resolve("a")).migrate(ConfigFileSpec.CONFIG, "test");
        Assertions.assertEquals(List.of("v11 ConfigV11SplitCurrencies", "v12 ConfigV12WorldGroups", "v13 ConfigV13ClassesAndSkillSystem", "v14 ConfigV14WorldModes", "v15 ConfigV15ProgressionAndAdvance", "v16 ConfigV16CityHealthAndKillXp", "v17 ConfigV17CityMobDamage", "v18 ConfigV18IgnoreGameModes", "v19 ConfigV19ClassResetAndSkillMode", "v20 ConfigV20NotificationsAndXpBoost"), r.steps());
        YamlConfiguration a = YamlConfiguration.loadConfiguration(dir.resolve("a/config.yml").toFile());
        Assertions.assertEquals("銀幣", a.getString("economy.currencies.rpg.singular"), "使用者的貨幣名稱要保留");
        Assertions.assertEquals("銀幣們", a.getString("economy.currencies.rpg.plural"));
        Assertions.assertEquals(12.5, a.getDouble("economy.currencies.rpg.starting-balance"), 1e-9);
        Assertions.assertEquals("城市幣", a.getString("economy.currencies.city.singular"));
        Assertions.assertFalse(a.contains("economy.currency-singular"));
        Assertions.assertFalse(a.contains("economy.starting-balance"));
        Assertions.assertFalse(a.contains("economy.default-currency"), "v12 搬到 world-groups.default-wallet");
        Assertions.assertEquals("rpg", a.getString("world-groups.default-wallet"));
        Assertions.assertEquals("HIGHEST", a.getString("economy.vault-priority"), "舊預設 LOWEST 改成 HIGHEST");
        Assertions.assertEquals("Balance", a.getString("economy.cmi-import.balance-column"));
        Assertions.assertTrue(log(dir.resolve("a")).contains("economy.vault-priority LOWEST → HIGHEST"));

        migrator(dir.resolve("b")).migrate(ConfigFileSpec.CONFIG, "test");
        YamlConfiguration b = YamlConfiguration.loadConfiguration(dir.resolve("b/config.yml").toFile());
        Assertions.assertEquals("HIGH", b.getString("economy.vault-priority"), "使用者改過的優先級不動");
    }

    @Test
    void v11WorldInventoryGroupsMoveToWorldGroupsWithWildcardAndWallets(@TempDir Path dir) throws Exception {
        String v11 = """
                config-version: 11
                economy:
                  currencies:
                    rpg: {singular: 金幣, plural: 金幣, starting-balance: 0}
                    city: {singular: 城市幣, plural: 城市幣, starting-balance: 0}
                  default-currency: rpg
                world-inventories:
                  enabled: true
                  default-group: rpg
                  groups:
                    city: [city]
                    arena: [duel]
                  include-dimensions: false
                  separate: [inventory]
                """;
        Files.writeString(dir.resolve("config.yml"), v11, StandardCharsets.UTF_8);
        ConfigFileMigrator.Result r = migrator(dir).migrate(ConfigFileSpec.CONFIG, "test");
        Assertions.assertEquals(List.of("v12 ConfigV12WorldGroups", "v13 ConfigV13ClassesAndSkillSystem", "v14 ConfigV14WorldModes", "v15 ConfigV15ProgressionAndAdvance", "v16 ConfigV16CityHealthAndKillXp", "v17 ConfigV17CityMobDamage", "v18 ConfigV18IgnoreGameModes", "v19 ConfigV19ClassResetAndSkillMode", "v20 ConfigV20NotificationsAndXpBoost"), r.steps());
        YamlConfiguration c = YamlConfiguration.loadConfiguration(dir.resolve("config.yml").toFile());
        Assertions.assertEquals("rpg", c.getString("world-groups.default-inventory"));
        Assertions.assertFalse(c.getBoolean("world-groups.include-dimensions", true), "使用者的值要保留");
        Assertions.assertEquals(List.of("city", "city_*"), c.getStringList("world-groups.inventories.city"));
        Assertions.assertEquals(List.of("duel"), c.getStringList("world-groups.inventories.arena"));
        Assertions.assertEquals(List.of(), c.getStringList("world-groups.inventories.rpg"));
        Assertions.assertEquals("rpg", c.getString("world-groups.default-wallet"));
        Assertions.assertEquals(List.of("rpg"), c.getStringList("world-groups.wallets.rpg"));
        Assertions.assertEquals(List.of("city"), c.getStringList("world-groups.wallets.city"));
        Assertions.assertFalse(c.contains("world-groups.wallets.arena"), "arena 沒有同名貨幣：用預設錢包");
        Assertions.assertFalse(c.contains("world-inventories.groups"));
        Assertions.assertFalse(c.contains("world-inventories.default-group"));
        Assertions.assertFalse(c.contains("economy.default-currency"));
        Assertions.assertTrue(c.getBoolean("world-inventories.enabled"), "背包的其他設定不動");

        dev.foila.rpg.world.WorldGroups g = dev.foila.rpg.world.WorldGroupsConfig.load(c, java.util.Set.of("rpg", "city"));
        Assertions.assertEquals("city", g.inventoryGroupOf("city_pvp_2"));
        Assertions.assertEquals("city", g.walletOf("city_pvp_2"));
        Assertions.assertEquals("arena", g.inventoryGroupOf("duel"));
        Assertions.assertEquals("rpg", g.walletOf("duel"));
        Assertions.assertEquals("rpg", g.inventoryGroupOf("world_nether"));
        Assertions.assertTrue(dev.foila.rpg.inventory.WorldInventoryConfig.load(c).enabled());
    }

    @Test
    void fileWithoutVersionIsTreatedAsV1(@TempDir Path dir) throws Exception {
        Path cfgFile = dir.resolve("config.yml");
        Files.writeString(cfgFile, "autosave-seconds: 120\n", StandardCharsets.UTF_8);
        ConfigFileMigrator.Result r = migrator(dir).migrate(ConfigFileSpec.CONFIG, "test");
        Assertions.assertEquals(1, r.from());
        Assertions.assertEquals(20, r.to());
        YamlConfiguration after = YamlConfiguration.loadConfiguration(cfgFile.toFile());
        Assertions.assertEquals(120, after.getInt("autosave-seconds"));
        Assertions.assertEquals(20, after.getInt("config-version"));
    }

    @Test
    void skillsFileGetsBaselineVersion(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("skills.yml");
        copyResource("history/skills-unversioned-614e797.yml", f);
        ConfigFileMigrator.Result r = migrator(dir).migrate(ConfigFileSpec.SKILLS, "test");
        Assertions.assertEquals(0, r.from());
        Assertions.assertEquals(3, r.to());
        Assertions.assertEquals(List.of("v1 SkillsV1Baseline", "v2 SkillsV2BranchesAndActives", "v3 SkillsV3Tags"),
                r.steps());
        YamlConfiguration after = YamlConfiguration.loadConfiguration(f.toFile());
        Assertions.assertEquals(3, after.getInt("config-version"));
        Assertions.assertEquals(List.of("fire"), after.getStringList("skills.fireball.tags"), "v3 補上技能標籤");
        Assertions.assertFalse(after.contains("skills.iron_skin.tags"), "被動技能不加標籤");
        // v1 的原型技能沒改過，換成 v2 的定義（berserk 改到 fury 分支，不再要求 iron_skin）
        Assertions.assertEquals("fury", after.getString("skills.berserk.branch"));
        Assertions.assertEquals(List.of(), after.getStringList("skills.berserk.requires"));
        Assertions.assertEquals(2, after.getInt("tier-points.2"));
        java.util.Map<String, String> parents = java.util.Map.of("guardian", "warrior", "berserker", "warrior",
                "sniper", "ranger", "trapper", "ranger", "elementalist", "mage", "chronomancer", "mage",
                "cleric", "priest", "hexer", "priest");
        java.util.Set<String> all = new java.util.HashSet<>(parents.keySet());
        all.addAll(java.util.Set.of("warrior", "ranger", "mage", "priest"));
        Assertions.assertEquals(88, Settings.loadSkills(after, all, parents).all().size());
    }

    @Test
    void skillsV2KeepsUserEditedPrototypeSkill(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("skills.yml");
        Files.writeString(f, """
                config-version: 1
                skills:
                  iron_skin:
                    class: warrior
                    name: 鐵皮
                    cost: 1
                    requires: []
                    modifiers:
                      - {stat: def, op: add, amount: 5}
                """, StandardCharsets.UTF_8);
        migrator(dir).migrate(ConfigFileSpec.SKILLS, "test");
        YamlConfiguration after = YamlConfiguration.loadConfiguration(f.toFile());
        Assertions.assertEquals(5, ((Number) after.getMapList("skills.iron_skin.modifiers").get(0).get("amount")).intValue(),
                "使用者改過的數值保留");
        Assertions.assertEquals("guard", after.getString("skills.iron_skin.branch"), "補上分支");
        Assertions.assertEquals("passive", after.getString("skills.iron_skin.type"));
        Assertions.assertTrue(after.contains("skills.meteor"), "新技能加入");
    }

    @Test
    void skillsV3KeepsUserTagsAndOnlyTagsActiveSkills(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("skills.yml");
        Files.writeString(f, """
                config-version: 2
                skills:
                  fireball:
                    class: mage
                    type: active
                    tags: [arcane]
                  frost_bolt:
                    class: mage
                    type: active
                  smite:
                    class: priest
                    type: passive
                """, StandardCharsets.UTF_8);
        ConfigFileMigrator.Result r = migrator(dir).migrate(ConfigFileSpec.SKILLS, "test");
        Assertions.assertEquals(List.of("v3 SkillsV3Tags"), r.steps());
        YamlConfiguration after = YamlConfiguration.loadConfiguration(f.toFile());
        Assertions.assertEquals(List.of("arcane"), after.getStringList("skills.fireball.tags"), "使用者的標籤保留");
        Assertions.assertEquals(List.of("frost"), after.getStringList("skills.frost_bolt.tags"));
        Assertions.assertFalse(after.contains("skills.smite.tags"), "改成被動的技能不加");
        Assertions.assertFalse(after.contains("skills.meteor"), "v3 不新增技能");
    }

    @Test
    void newerVersionIsRejectedAndFileUntouched(@TempDir Path dir) throws Exception {
        Path cfgFile = dir.resolve("config.yml");
        Files.writeString(cfgFile, "config-version: 99\n", StandardCharsets.UTF_8);
        var ex = Assertions.assertThrows(ConfigMigrationException.class,
                () -> migrator(dir).migrate(ConfigFileSpec.CONFIG, "test"));
        Assertions.assertTrue(ex.getMessage().contains("請勿降版"));
        Assertions.assertEquals("config-version: 99\n", Files.readString(cfgFile));
        Assertions.assertTrue(log(dir).contains("結束：失敗"));
    }

    @Test
    void failingStepLeavesOriginalFileUntouched(@TempDir Path dir) throws Exception {
        Path cfgFile = dir.resolve("config.yml");
        Files.writeString(cfgFile, "config-version: 1\nkeep: me\n", StandardCharsets.UTF_8);
        ConfigMigration boom = new ConfigMigration() {
            @Override
            public int version() {
                return 3;
            }

            @Override
            public String description() {
                return "故意失敗";
            }

            @Override
            public void apply(YamlConfiguration cfg, Changes changes) {
                throw new IllegalStateException("boom");
            }
        };
        ConfigFileSpec spec = new ConfigFileSpec("config.yml", "config-version", 1, List.of(new ConfigV2Baseline(), boom));
        Assertions.assertThrows(ConfigMigrationException.class, () -> migrator(dir).migrate(spec, "test"));
        Assertions.assertEquals("config-version: 1\nkeep: me\n", Files.readString(cfgFile), "失敗時不可改原檔");
        String log = log(dir);
        Assertions.assertTrue(log.contains("v2 ConfigV2Baseline：標記版本（沒有 config-version 的舊檔，內容不變）：成功"));
        Assertions.assertTrue(log.contains("：失敗") && log.contains("boom"));
    }

    @Test
    void specRejectsNonContiguousSteps() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new ConfigFileSpec("x.yml", "config-version", 1, List.of(new ConfigV3DatabasePool())));
    }
}
