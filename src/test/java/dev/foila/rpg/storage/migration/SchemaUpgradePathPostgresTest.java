package dev.foila.rpg.storage.migration;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.economy.EconomyRepository;
import dev.foila.rpg.economy.LedgerEntry;
import dev.foila.rpg.migration.FileMigrationLog;
import dev.foila.rpg.storage.Database;
import dev.foila.rpg.storage.ProfileRepository;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 升級路徑：用各歷史提交「原樣」的 SQL 建出舊資料庫，再以目前的程式升級，驗證最終結構、資料、
 * 版本紀錄、備份、紀錄檔，以及回退與還原。每個情境使用獨立的 PostgreSQL schema。
 * 只在設定 {@code FOILA_TEST_DB_URL} 時執行；請指向專用的測試資料庫。
 */
class SchemaUpgradePathPostgresTest {

    // ---------------------------------------------------------------- 歷史 SQL（凍結，不可跟著程式改）

    /** b9a9594 起的 v1（各分支相同）。 */
    private static final List<String> HIST_V1 = List.of(
            """
            CREATE TABLE IF NOT EXISTS foila_player (
                uuid UUID PRIMARY KEY,
                name VARCHAR(32) NOT NULL,
                class_id VARCHAR(32),
                level INT NOT NULL,
                xp BIGINT NOT NULL,
                skill_points INT NOT NULL,
                updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
            )""",
            """
            CREATE TABLE IF NOT EXISTS foila_player_skill (
                uuid UUID NOT NULL REFERENCES foila_player(uuid) ON DELETE CASCADE,
                skill_id VARCHAR(64) NOT NULL,
                PRIMARY KEY (uuid, skill_id)
            )""");

    /** b9a9594 起的 v2（原本以迴圈產生）。 */
    private static final List<String> HIST_V2 = List.of(
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attribute_points INT NOT NULL DEFAULT 0",
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_str INT NOT NULL DEFAULT 0",
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_vit INT NOT NULL DEFAULT 0",
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_agi INT NOT NULL DEFAULT 0",
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_dex INT NOT NULL DEFAULT 0",
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_int INT NOT NULL DEFAULT 0",
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_luk INT NOT NULL DEFAULT 0");

    /** main 27890e7 的 v3。 */
    private static final List<String> HIST_MAIN_V3 = List.of(
            "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS revision BIGINT NOT NULL DEFAULT 0");

    /** e47f63c 的 v3 與 f048777 的 v4：經濟資料表，ledger 沒有 tx_id。 */
    private static final List<String> HIST_ECONOMY_NO_TXID = List.of(
            """
            CREATE TABLE IF NOT EXISTS foila_economy_account (
                uuid UUID PRIMARY KEY,
                balance_cents BIGINT NOT NULL CHECK (balance_cents >= 0),
                updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
            )""",
            """
            CREATE TABLE IF NOT EXISTS foila_economy_ledger (
                id BIGSERIAL PRIMARY KEY,
                uuid UUID NOT NULL,
                amount_cents BIGINT NOT NULL,
                balance_after_cents BIGINT NOT NULL,
                reason VARCHAR(64) NOT NULL,
                source_plugin VARCHAR(64) NOT NULL,
                created_at TIMESTAMPTZ NOT NULL
            )""",
            "CREATE INDEX IF NOT EXISTS foila_economy_ledger_uuid_time ON foila_economy_ledger (uuid, created_at)");

    private static final String HIST_VERSION_TABLE = "CREATE TABLE IF NOT EXISTS foila_schema_version (version INT PRIMARY KEY)";

    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    private static String url;
    private static String user;
    private static String password;
    private static Set<String> reference;

    @TempDir
    Path tmp;

    @BeforeAll
    static void requireDb() {
        url = System.getenv("FOILA_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未設定 FOILA_TEST_DB_URL，略過 PostgreSQL 測試");
        user = System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres");
        password = System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", "");
    }

    // ---------------------------------------------------------------- 測試環境

    /** 一個獨立 schema 的資料庫，加上自己的備份資料夾與紀錄檔。 */
    private final class Env implements AutoCloseable {
        final String schema;
        final Database db;
        final Path backups;
        final Path logFile;

        Env(String schema) throws Exception {
            this.schema = schema;
            admin("DROP SCHEMA IF EXISTS " + schema + " CASCADE", "CREATE SCHEMA " + schema);
            String u = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
            db = new Database(new Settings.DbSettings(u, user, password, 2, 0, 5000, 10000, 30000, 1));
            backups = tmp.resolve(schema).resolve("backups");
            logFile = tmp.resolve(schema).resolve("migration.log");
            db.migrator().setBackupStore(new DbBackupStore(backups));
            db.migrator().setLog(new FileMigrationLog(logFile, null));
        }

        SchemaMigrator m() {
            return db.migrator();
        }

        <T> T q(Database.Work<T> work) throws Exception {
            try {
                return db.run(work).get(60, TimeUnit.SECONDS);
            } catch (ExecutionException ex) {
                Throwable c = ex.getCause();
                if (c instanceof java.util.concurrent.CompletionException && c.getCause() != null) {
                    c = c.getCause();
                }
                if (c instanceof Exception e) {
                    throw e;
                }
                throw ex;
            }
        }

        void exec(List<String> sqls) throws Exception {
            q(conn -> {
                try (Statement st = conn.createStatement()) {
                    for (String s : sqls) {
                        st.execute(s);
                    }
                }
                return null;
            });
        }

        void exec(String... sqls) throws Exception {
            exec(List.of(sqls));
        }

        long count(String sql) throws Exception {
            return q(conn -> {
                try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    rs.next();
                    return rs.getLong(1);
                }
            });
        }

        String log() throws Exception {
            return Files.exists(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
        }

        @Override
        public void close() throws Exception {
            db.close();
            admin("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private static void admin(String... sqls) throws SQLException {
        try (Connection c = DriverManager.getConnection(url, user, password); Statement st = c.createStatement()) {
            for (String s : sqls) {
                st.execute(s);
            }
        }
    }

    // ---------------------------------------------------------------- 歷史狀態

    private static List<String> versions(int... vs) {
        List<String> out = new ArrayList<>(List.of(HIST_VERSION_TABLE));
        for (int v : vs) {
            out.add("INSERT INTO foila_schema_version (version) VALUES (" + v + ")");
        }
        return out;
    }

    private static final String SEED_PLAYER = """
            INSERT INTO foila_player (uuid, name, class_id, level, xp, skill_points, attribute_points,
                attr_str, attr_vit, attr_agi, attr_dex, attr_int, attr_luk)
            VALUES ('00000000-0000-0000-0000-0000000000a1', 'Old', 'warrior', 7, 1234, 2, 3, 5, 0, 0, 0, 0, 0)""";
    private static final String SEED_SKILL =
            "INSERT INTO foila_player_skill (uuid, skill_id) VALUES ('00000000-0000-0000-0000-0000000000a1', 'iron_skin')";
    private static final List<String> SEED_ECONOMY_NO_TXID = List.of(
            "INSERT INTO foila_economy_account (uuid, balance_cents) VALUES ('00000000-0000-0000-0000-0000000000a1', 1500)",
            """
            INSERT INTO foila_economy_ledger (uuid, amount_cents, balance_after_cents, reason, source_plugin, created_at)
            VALUES ('00000000-0000-0000-0000-0000000000a1', 1000, 1000, 'mob-drop', 'test', now()),
                   ('00000000-0000-0000-0000-0000000000a1', 500, 1500, 'mob-drop', 'test', now())""");

    /** e47f63c 的建置跑過：v3 = 經濟資料表（沒有 tx_id），沒有 revision。 */
    private void buildE47f63cAtV3(Env e) throws Exception {
        List<String> all = new ArrayList<>(HIST_V1);
        all.addAll(HIST_V2);
        all.addAll(HIST_ECONOMY_NO_TXID);
        all.addAll(versions(1, 2, 3));
        all.add(SEED_PLAYER);
        all.add(SEED_SKILL);
        all.addAll(SEED_ECONOMY_NO_TXID);
        e.exec(all);
    }

    /** f048777 的建置跑過：v3 = revision，v4 = 經濟資料表（沒有 tx_id）。 */
    private void buildF048777AtV4(Env e) throws Exception {
        List<String> all = new ArrayList<>(HIST_V1);
        all.addAll(HIST_V2);
        all.addAll(HIST_MAIN_V3);
        all.addAll(HIST_ECONOMY_NO_TXID);
        all.addAll(versions(1, 2, 3, 4));
        all.add(SEED_PLAYER);
        all.add(SEED_SKILL);
        all.addAll(SEED_ECONOMY_NO_TXID);
        e.exec(all);
    }

    /** main（27890e7）的建置跑過：v3 = revision，沒有經濟資料表。 */
    private void buildMainAtV3(Env e) throws Exception {
        List<String> all = new ArrayList<>(HIST_V1);
        all.addAll(HIST_V2);
        all.addAll(HIST_MAIN_V3);
        all.addAll(versions(1, 2, 3));
        all.add(SEED_PLAYER);
        all.add(SEED_SKILL);
        e.exec(all);
    }

    // ---------------------------------------------------------------- 結構比對

    /** 欄位（不含順序）、約束、索引的完整描述，排除備份表。 */
    private static Set<String> structure(Env e) throws Exception {
        return e.q(conn -> {
            Set<String> out = new TreeSet<>();
            String[] sqls = {
                    """
                    SELECT 'col ' || table_name || '.' || column_name || ' ' || data_type || ' null=' || is_nullable
                        || ' default=' || COALESCE(column_default, '-') || ' len=' || COALESCE(character_maximum_length::text, '-')
                    FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name LIKE 'foila\\_%'""",
                    """
                    SELECT 'con ' || conrelid::regclass::text || ' ' || conname || ' ' || contype::text || ' ' || pg_get_constraintdef(oid)
                    FROM pg_constraint WHERE connamespace = current_schema()::regnamespace""",
                    """
                    SELECT 'idx ' || tablename || ' ' || indexname || ' ' || replace(indexdef, current_schema() || '.', '')
                    FROM pg_indexes WHERE schemaname = current_schema()"""
            };
            try (Statement st = conn.createStatement()) {
                for (String sql : sqls) {
                    try (ResultSet rs = st.executeQuery(sql)) {
                        while (rs.next()) {
                            out.add(rs.getString(1));
                        }
                    }
                }
            }
            return out;
        });
    }

    private Set<String> reference() throws Exception {
        if (reference == null) {
            try (Env fresh = new Env("foila_mig_reference")) {
                fresh.q(conn -> fresh.m().migrateToLatestAndVerify(conn, "test"));
                reference = structure(fresh);
            }
        }
        return reference;
    }

    // ---------------------------------------------------------------- 共用驗證

    private static List<SchemaMigrator.Applied> applied(Env e) throws Exception {
        return e.q(conn -> e.m().status(conn).applied());
    }

    /** 升到 HEAD 後的共同檢查。baselineUpTo：舊版插件記錄、應被補記 baseline 的最高版本。 */
    private void assertUpgradedToHead(Env e, int baselineUpTo, boolean hadEconomy) throws Exception {
        List<SchemaMigrator.Applied> rows = applied(e);
        Assertions.assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), rows.stream().map(SchemaMigrator.Applied::version).toList());
        int lastRank = 0;
        for (SchemaMigrator.Applied a : rows) {
            Migration m = Migrations.byVersion(a.version()).orElseThrow();
            Assertions.assertEquals(m.checksum(), a.checksum(), "v" + a.version() + " checksum");
            Assertions.assertEquals(m.name(), a.name());
            Assertions.assertEquals(a.version() <= baselineUpTo, a.baseline(), "v" + a.version() + " baseline");
            Assertions.assertNotNull(a.installedRank());
            Assertions.assertTrue(a.installedRank() > lastRank, "執行順序必須遞增");
            lastRank = a.installedRank();
            if (!a.baseline()) {
                Assertions.assertNotNull(a.appliedAt());
                Assertions.assertNotNull(a.executionMs());
            }
        }
        Assertions.assertEquals(List.of(), e.q(conn -> e.m().verify(conn)));
        Assertions.assertEquals(reference(), structure(e), "最終結構必須與全新安裝完全相同");

        // 資料保留
        Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player WHERE level = 7 AND xp = 1234 AND attr_str = 5 AND revision = 0"));
        Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player_skill WHERE skill_id = 'iron_skin'"));
        Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player WHERE prog_group = 'rpg'"), "v9：既有資料歸 rpg");
        Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player_skill WHERE prog_group = 'rpg'"));
        if (hadEconomy) {
            Assertions.assertEquals(2, e.count("SELECT COUNT(*) FROM foila_economy_ledger"));
            Assertions.assertEquals(2, e.count("SELECT COUNT(DISTINCT tx_id) FROM foila_economy_ledger WHERE tx_id IS NOT NULL"));
            Assertions.assertEquals(1500, e.count("SELECT balance_cents FROM foila_economy_account"));
            Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_economy_account WHERE currency = 'rpg'"),
                    "v7：分貨幣前的餘額歸 rpg");
            Assertions.assertEquals(2, e.count("SELECT COUNT(*) FROM foila_economy_ledger WHERE currency = 'rpg'"));
        }

        // 程式能正常讀寫
        ProfileRepository profiles = new ProfileRepository(e.db);
        PlayerProfile.Snapshot loaded = profiles.load(P1, "Old").get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(7, loaded.level());
        Assertions.assertEquals(0L, loaded.revision());
        Assertions.assertTrue(profiles.save(new PlayerProfile.Snapshot(P1, "Old", "warrior", 8, 2000, 2, 3,
                Map.of(PrimaryAttribute.STR, 5), Set.of("iron_skin"), 1)).get(10, TimeUnit.SECONDS));
        Assertions.assertEquals(8, profiles.load(P1, "Old").get(10, TimeUnit.SECONDS).level());

        EconomyRepository economy = new EconomyRepository(e.db);
        long before = hadEconomy ? 1500 : 0;
        economy.persist(P1, List.of(new LedgerEntry(UUID.randomUUID(), P1, 100, before + 100, "test", "test", Instant.now())))
                .get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(before + 100, economy.loadBalance(P1).get(10, TimeUnit.SECONDS).orElseThrow());
        economy.persist(P1, List.of(new LedgerEntry(UUID.randomUUID(), P1, "city", 30, 30, "test", "test", Instant.now())))
                .get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(Map.of("rpg", before + 100, "city", 30L), economy.loadBalances(P1).get(10, TimeUnit.SECONDS));
    }

    private static DbBackupStore.BackupInfo onlyBackup(Env e) throws Exception {
        List<DbBackupStore.BackupInfo> all = e.m().listBackups();
        Assertions.assertEquals(1, all.size(), "應該剛好有一份備份");
        return all.get(0);
    }

    // ---------------------------------------------------------------- 升級路徑

    @Test
    void fromE47f63cV3_economyAsV3_missingRevisionAndTxId() throws Exception {
        try (Env e = new Env("foila_mig_e47f63c")) {
            buildE47f63cAtV3(e);
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema() AND column_name = 'revision'"));

            List<Migration> done = e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));
            Assertions.assertEquals(List.of(4, 5, 6, 7, 8, 9, 10), done.stream().map(Migration::version).toList());
            assertUpgradedToHead(e, 3, true);

            DbBackupStore.BackupInfo b = onlyBackup(e);
            Assertions.assertEquals(3, b.schemaVersion());
            Assertions.assertEquals("migrate", b.operation());
            Assertions.assertEquals(DbBackupStore.schemaChecksum(Migrations.all(), 3), b.schemaChecksum());
            Assertions.assertEquals(List.of(), e.m().backupStore().verifyFiles(b));
            Assertions.assertTrue(b.tables().stream().anyMatch(t -> t.table().equals("foila_economy_ledger") && t.rows() == 2));
            List<String> index = Files.readAllLines(e.backups.resolve("backup-index.tsv"));
            Assertions.assertEquals(2, index.size());
            Assertions.assertTrue(index.get(1).startsWith(b.id() + "\t"));

            String log = e.log();
            Assertions.assertTrue(log.contains("補記 baseline：v3 V3PlayerRevision"), log);
            Assertions.assertTrue(log.contains("執行前備份（v3"), log);
            Assertions.assertTrue(log.contains("備份紀錄：id=" + b.id()), log);
            Assertions.assertTrue(log.contains("v4 V4Economy：成功"), log);
            Assertions.assertTrue(log.contains("v5 V5RepairRevisionAndTxId：成功"), log);
            Assertions.assertTrue(log.contains("結構驗證：通過"), log);
            Assertions.assertTrue(log.contains("v6 V6WorldInventoriesAndBags：成功"), log);
            Assertions.assertTrue(log.contains("v7 V7CurrencyPerWorldGroup：成功"), log);
            Assertions.assertTrue(log.contains("v8 V8SkillLoadoutAndGuilds：成功"), log);
            Assertions.assertTrue(log.contains("v9 V9ProgressionPerWorldGroup：成功"), log);
            Assertions.assertTrue(log.contains("v10 V10AccessoriesAndMaterialStorage：成功"), log);
            Assertions.assertTrue(log.contains("結束：成功，v3 → v10"), log);
        }
    }

    @Test
    void fromF048777V4_economyWithoutTxId() throws Exception {
        try (Env e = new Env("foila_mig_f048777")) {
            buildF048777AtV4(e);
            List<Migration> done = e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));
            Assertions.assertEquals(List.of(5, 6, 7, 8, 9, 10), done.stream().map(Migration::version).toList());
            assertUpgradedToHead(e, 4, true);
            Assertions.assertEquals(4, onlyBackup(e).schemaVersion());
        }
    }

    @Test
    void fromMainV3_revisionAsV3_noEconomy() throws Exception {
        try (Env e = new Env("foila_mig_main")) {
            buildMainAtV3(e);
            List<Migration> done = e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));
            Assertions.assertEquals(List.of(4, 5, 6, 7, 8, 9, 10), done.stream().map(Migration::version).toList());
            assertUpgradedToHead(e, 3, false);
        }
    }

    @Test
    void freshInstall_dryRunWritesNothing_thenMigrates() throws Exception {
        try (Env e = new Env("foila_mig_fresh")) {
            SchemaMigrator.MigrateOutcome dry = e.q(conn -> e.m().migrate(conn, MigrateRequest.latest(true), "test"));
            String text = String.join("\n", dry.dryRunLines());
            Assertions.assertTrue(text.contains("== v1 V1PlayerAndSkill"));
            Assertions.assertTrue(text.contains("CREATE TABLE IF NOT EXISTS foila_economy_ledger"));
            Assertions.assertTrue(text.contains("checksum " + new V5RepairRevisionAndTxId().checksum()));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM pg_tables WHERE schemaname = current_schema()"),
                    "dry run 不可建立任何資料表");
            Assertions.assertTrue(e.m().listBackups().isEmpty(), "dry run 不備份");
            Assertions.assertTrue(e.log().contains("dry run 完成，未寫入"));

            e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));
            Assertions.assertEquals(reference(), structure(e));
            Assertions.assertTrue(applied(e).stream().noneMatch(SchemaMigrator.Applied::baseline));
            Assertions.assertEquals(0, onlyBackup(e).schemaVersion());
        }
    }

    @Test
    void stepToAndOnlyEnforceOneVersionAtATime() throws Exception {
        try (Env e = new Env("foila_mig_steps")) {
            MigrationException skip = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--step", "2")), "test")));
            Assertions.assertTrue(skip.getMessage().contains("不可跳號"), skip.getMessage());

            e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--step", "next")), "test"));
            Assertions.assertEquals((Integer) 1, e.q(conn -> e.m().status(conn).current()));

            MigrationException gap = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--only", "V3PlayerRevision")), "test")));
            Assertions.assertTrue(gap.getMessage().contains("需要先執行 v2 V2PrimaryAttributes"), gap.getMessage());

            SchemaMigrator.MigrateOutcome only = e.q(conn -> e.m().migrate(conn,
                    MigrateRequest.parse(List.of("--only", "V3PlayerRevision,v2primaryattributes")), "test"));
            Assertions.assertEquals(List.of(2, 3), only.applied().stream().map(Migration::version).toList());
            Assertions.assertNull(only.verifyProblems(), "沒有到最新版不驗證");

            Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--to", "2")), "test")));
            e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--to", "4")), "test"));
            Assertions.assertEquals((Integer) 4, e.q(conn -> e.m().status(conn).current()));

            SchemaMigrator.MigrateOutcome last = e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of()), "test"));
            Assertions.assertEquals(List.of(), last.verifyProblems());
            Assertions.assertEquals(reference(), structure(e));
            Assertions.assertEquals(4, e.m().listBackups().size(), "每次會寫入的執行（step next、only、to 4、latest）都要備份");
        }
    }

    // ---------------------------------------------------------------- 嚴格版本管控

    @Test
    void checksumMismatchGapAndOrderAreRefusedAndLogged() throws Exception {
        try (Env e = new Env("foila_mig_strict")) {
            e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));

            e.exec("UPDATE foila_schema_version SET checksum = repeat('0', 64) WHERE version = 3");
            SchemaMigrator.Status s = e.q(conn -> e.m().status(conn));
            Assertions.assertTrue(s.problems().stream().anyMatch(p -> p.contains("v3 V3PlayerRevision 的 checksum 不符")), s.problems().toString());
            Assertions.assertFalse(e.q(conn -> e.m().startupCheck(conn, "test")).ready());
            Assertions.assertThrows(Exception.class, e.db::open, "自動模式啟動必須拒絕");
            Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 4, true, false, "test")));
            Assertions.assertTrue(e.log().contains("checksum 不符"), "拒絕原因要寫進遷移紀錄");
            e.exec("UPDATE foila_schema_version SET checksum = '" + new V3PlayerRevision().checksum() + "' WHERE version = 3");

            e.exec("UPDATE foila_schema_version SET name = 'Renamed' WHERE version = 2");
            Assertions.assertTrue(e.q(conn -> e.m().status(conn)).problems().stream().anyMatch(p -> p.contains("類別名稱不符")));
            e.exec("UPDATE foila_schema_version SET name = 'V2PrimaryAttributes' WHERE version = 2");

            e.exec("UPDATE foila_schema_version SET installed_rank = 99 WHERE version = 1");
            Assertions.assertTrue(e.q(conn -> e.m().status(conn)).problems().stream().anyMatch(p -> p.contains("執行順序不對")));
            e.exec("UPDATE foila_schema_version SET installed_rank = 1 WHERE version = 1");

            e.exec("DELETE FROM foila_schema_version WHERE version = 2");
            SchemaMigrator.Status gap = e.q(conn -> e.m().status(conn));
            Assertions.assertTrue(gap.problems().stream().anyMatch(p -> p.contains("缺少 v2")), gap.problems().toString());
            Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().migrate(conn, MigrateRequest.latest(false), "test")));
            Assertions.assertTrue(e.log().contains("版本表檢查不通過"));
        }
    }

    @Test
    void structuralDriftBlocksStartup() throws Exception {
        try (Env e = new Env("foila_mig_drift")) {
            e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));
            e.exec("ALTER TABLE foila_economy_ledger DROP COLUMN tx_id");

            SchemaMismatchException ex = Assertions.assertThrows(SchemaMismatchException.class, () -> {
                try {
                    e.db.open();
                } catch (ExecutionException wrapped) {
                    Throwable c = wrapped.getCause();
                    while (c != null && !(c instanceof SchemaMismatchException)) {
                        c = c.getCause();
                    }
                    if (c != null) {
                        throw c;
                    }
                    throw wrapped;
                }
            });
            Assertions.assertTrue(ex.problems().contains("缺少欄位 foila_economy_ledger.tx_id"), ex.problems().toString());
            Assertions.assertTrue(ex.problems().stream().anyMatch(p -> p.contains("[tx_id]")), "唯一鍵也要報");

            SchemaMigrator.StartupCheck check = e.q(conn -> e.m().startupCheck(conn, "test"));
            Assertions.assertFalse(check.ready());
            Assertions.assertTrue(check.verifyProblems().contains("缺少欄位 foila_economy_ledger.tx_id"));
            Assertions.assertTrue(e.log().contains("結構驗證失敗：缺少欄位 foila_economy_ledger.tx_id"));
        }
    }

    // ---------------------------------------------------------------- 回退與還原

    @Test
    void rollbackRequiresConfirmationBacksUpAndRestoresFromChosenBackup() throws Exception {
        try (Env e = new Env("foila_mig_rollback")) {
            buildF048777AtV4(e);
            e.q(conn -> e.m().migrateToLatestAndVerify(conn, "test"));   // 備份 #1（v4）

            // v10 → v9：會刪除飾品欄與素材倉庫，需要確認；三張表會先備份
            e.exec("INSERT INTO foila_material_storage (uuid, grp, material, amount) VALUES ('" + P1 + "', 'rpg', 'vanilla:BONE', 5)");
            MigrationException needConfirm10 = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 9, false, false, "test")));
            Assertions.assertTrue(needConfirm10.getMessage().contains("--confirm-data-loss"), needConfirm10.getMessage());
            SchemaMigrator.RollbackOutcome r10 = e.q(conn -> e.m().rollback(conn, 9, true, false, "test"));
            Assertions.assertEquals(10, r10.backup().schemaVersion());
            Assertions.assertTrue(r10.backup().tables().stream().anyMatch(t -> t.table().equals("foila_material_storage") && t.rows() == 1));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM pg_tables WHERE schemaname = current_schema()"
                    + " AND tablename IN ('foila_accessory', 'foila_material_storage', 'foila_material_log')"));

            // v9 → v8：會刪除 rpg 以外的進度群組（末日城市的等級），需要確認；玩家資料表會先備份
            e.exec("INSERT INTO foila_player (uuid, prog_group, name, level, xp, skill_points, attribute_points,"
                            + " attr_str, attr_vit, attr_agi, attr_dex, attr_int, attr_luk)"
                            + " VALUES ('" + P1 + "', 'city', 'Old', 3, 40, 0, 6, 0, 0, 0, 0, 0, 0)",
                    "INSERT INTO foila_player_skill (uuid, prog_group, skill_id) VALUES ('" + P1 + "', 'city', 'x')");
            MigrationException needConfirm9 = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 8, false, false, "test")));
            Assertions.assertTrue(needConfirm9.getMessage().contains("--confirm-data-loss"), needConfirm9.getMessage());
            SchemaMigrator.RollbackOutcome r9 = e.q(conn -> e.m().rollback(conn, 8, true, false, "test"));
            Assertions.assertEquals(9, r9.backup().schemaVersion());
            Assertions.assertTrue(r9.backup().tables().stream().anyMatch(t -> t.table().equals("foila_player") && t.rows() == 2));
            Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player"), "city 的進度被刪除，rpg 的留下");
            Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player_skill"));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema()"
                    + " AND column_name = 'prog_group'"));

            // v8 → v7：會刪除公會與技能列，需要確認；玩家與公會資料表會先備份
            e.exec("INSERT INTO foila_guild (name, name_key, tag, leader, currency) VALUES ('荒野', '荒野', 'WILD', '" + P1 + "', 'rpg')");
            MigrationException needConfirm8 = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 7, false, false, "test")));
            Assertions.assertTrue(needConfirm8.getMessage().contains("--confirm-data-loss"), needConfirm8.getMessage());
            SchemaMigrator.RollbackOutcome r8 = e.q(conn -> e.m().rollback(conn, 7, true, false, "test"));
            Assertions.assertEquals(8, r8.backup().schemaVersion());
            Assertions.assertTrue(r8.backup().tables().stream().anyMatch(t -> t.table().equals("foila_guild") && t.rows() == 1));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM pg_tables WHERE schemaname = current_schema()"
                    + " AND tablename LIKE 'foila_guild%'"));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema()"
                    + " AND column_name = 'skill_loadout'"));

            // v7 → v6：會刪除 rpg 以外的貨幣，需要確認；經濟資料表會先備份
            e.exec("INSERT INTO foila_economy_account (uuid, currency, balance_cents) VALUES ('" + P1 + "', 'city', 70)",
                    "INSERT INTO foila_economy_ledger (tx_id, uuid, currency, amount_cents, balance_after_cents, reason, source_plugin, created_at)"
                            + " VALUES (gen_random_uuid(), '" + P1 + "', 'city', 70, 70, 'loot', 'test', now())");
            MigrationException needConfirm7 = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 6, false, false, "test")));
            Assertions.assertTrue(needConfirm7.getMessage().contains("--confirm-data-loss"), needConfirm7.getMessage());
            SchemaMigrator.RollbackOutcome r7 = e.q(conn -> e.m().rollback(conn, 6, true, false, "test"));
            Assertions.assertEquals(7, r7.backup().schemaVersion());
            Assertions.assertTrue(r7.backup().tables().stream().anyMatch(t -> t.table().equals("foila_economy_ledger") && t.rows() == 3));
            Assertions.assertEquals(2, e.count("SELECT COUNT(*) FROM foila_economy_ledger"), "city 的紀錄被刪除，rpg 的留下");
            Assertions.assertEquals(1500, e.count("SELECT balance_cents FROM foila_economy_account"));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = current_schema()"
                    + " AND column_name = 'currency'"));

            // v6 → v5：會刪除分世界背包與提袋資料表，需要確認；兩張表會先備份
            MigrationException needConfirm = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 5, false, false, "test")));
            Assertions.assertTrue(needConfirm.getMessage().contains("--confirm-data-loss"), needConfirm.getMessage());
            SchemaMigrator.RollbackOutcome r0 = e.q(conn -> e.m().rollback(conn, 5, true, false, "test"));
            Assertions.assertEquals(6, r0.backup().schemaVersion());
            Assertions.assertTrue(r0.backup().tables().stream().anyMatch(t -> t.table().equals("foila_bag")));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM pg_tables WHERE schemaname = current_schema()"
                    + " AND tablename IN ('foila_bag', 'foila_world_inventory')"));
            Set<String> v5Structure = structure(e);

            // v5 → v4：v5 的回退不改結構，不需要確認
            SchemaMigrator.RollbackOutcome r1 = e.q(conn -> e.m().rollback(conn, 4, false, false, "test"));
            Assertions.assertEquals(5, r1.backup().schemaVersion());
            Assertions.assertEquals(v5Structure, structure(e), "v4 的結構與 v5 相同");

            // dry run：有警告、不寫入、不備份
            int backupsBefore = e.m().listBackups().size();
            SchemaMigrator.RollbackOutcome dry = e.q(conn -> e.m().rollback(conn, 3, false, true, "test"));
            String text = String.join("\n", dry.dryRunLines());
            Assertions.assertTrue(text.contains("!! 警告"));
            Assertions.assertTrue(text.contains("DROP TABLE IF EXISTS foila_economy_ledger"));
            Assertions.assertEquals(backupsBefore, e.m().listBackups().size());
            Assertions.assertEquals((Integer) 4, e.q(conn -> e.m().status(conn).current()));

            // v4 → v3 會刪經濟資料：沒有確認參數就拒絕，不做任何變更也不備份
            MigrationException refused = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 3, false, false, "test")));
            Assertions.assertTrue(refused.getMessage().contains("--confirm-data-loss"));
            Assertions.assertTrue(refused.getMessage().contains("foila_economy_ledger 目前 2 列"), refused.getMessage());
            Assertions.assertEquals(backupsBefore, e.m().listBackups().size());
            Assertions.assertEquals(2, e.count("SELECT COUNT(*) FROM foila_economy_ledger"));

            SchemaMigrator.RollbackOutcome r2 = e.q(conn -> e.m().rollback(conn, 3, true, false, "test"));
            DbBackupStore.BackupInfo v4Backup = r2.backup();
            Assertions.assertEquals(4, v4Backup.schemaVersion());
            Assertions.assertTrue(v4Backup.tables().stream().anyMatch(t -> t.table().equals("foila_economy_ledger") && t.rows() == 2));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM pg_tables WHERE schemaname = current_schema() AND tablename LIKE 'foila_economy%'"));
            Assertions.assertEquals((Integer) 3, e.q(conn -> e.m().status(conn).current()));

            // 升回 v4：經濟資料表是空的
            e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--to", "4")), "test"));
            Assertions.assertEquals(0, e.count("SELECT COUNT(*) FROM foila_economy_ledger"));

            // 指定錯誤版本的備份：拒絕
            MigrationException wrongVersion = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 4, true, false, r1.backup().id(), "test")));
            Assertions.assertTrue(wrongVersion.getMessage().contains("只能用在回退到 v5"), wrongVersion.getMessage());

            // 用 v4 的備份還原（目標等於目前版本：只還原資料）；沒有確認參數時拒絕
            Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 4, false, false, v4Backup.id(), "test")));
            SchemaMigrator.RollbackOutcome restored = e.q(conn -> e.m().rollback(conn, 4, true, false, v4Backup.id(), "test"));
            Assertions.assertEquals(v4Backup.id(), restored.plan().restore().id());
            Assertions.assertEquals(2, e.count("SELECT COUNT(*) FROM foila_economy_ledger"));
            Assertions.assertEquals(1500, e.count("SELECT balance_cents FROM foila_economy_account"));
            // 序列已調整：新的交易紀錄可以寫入
            e.exec("INSERT INTO foila_economy_ledger (tx_id, uuid, amount_cents, balance_after_cents, reason, source_plugin, created_at)"
                    + " VALUES (gen_random_uuid(), '" + P1 + "', 1, 1501, 't', 't', now())");

            // 被竄改的備份：拒絕
            Path csv = v4Backup.dir().resolve("foila_economy_ledger.csv");
            Files.writeString(csv, Files.readString(csv) + "\n", StandardCharsets.UTF_8);
            MigrationException tampered = Assertions.assertThrows(MigrationException.class,
                    () -> e.q(conn -> e.m().rollback(conn, 4, true, false, v4Backup.id(), "test")));
            Assertions.assertTrue(tampered.getMessage().contains("SHA-256"), tampered.getMessage());

            // 回到最新版
            SchemaMigrator.MigrateOutcome back = e.q(conn -> e.m().migrate(conn, MigrateRequest.latest(false), "test"));
            Assertions.assertEquals(List.of(), back.verifyProblems());
            Assertions.assertEquals(reference(), structure(e));

            String log = e.log();
            Assertions.assertTrue(log.contains("開始 rollback（test），參數：目標 v3 --confirm-data-loss"), log);
            Assertions.assertTrue(log.contains("回退 v4 V4Economy：成功"), log);
            Assertions.assertTrue(log.contains("用備份 " + v4Backup.id() + " 還原資料"), log);
            Assertions.assertTrue(log.contains("警告：會刪除或覆蓋資料"), log);
            Assertions.assertTrue(log.contains("只能用在回退到 v5"), "拒絕原因也要記錄");

            Set<String> ids = new HashSet<>();
            for (DbBackupStore.BackupInfo b : e.m().listBackups()) {
                Assertions.assertTrue(ids.add(b.id()));
            }
            List<String> index = Files.readAllLines(e.backups.resolve("backup-index.tsv"));
            Assertions.assertEquals(ids.size() + 1, index.size(), "每份備份在清單中一列");
        }
    }

    // ---------------------------------------------------------------- 驅動程式來自別的類別載入器

    /**
     * 正式服重現：v5 有資料，連線來自「另一份」PostgreSQL 驅動程式（別的插件帶的、或熱重載前的舊類別載入器），
     * 它實作的 {@code org.postgresql.PGConnection} 與插件自己的不是同一個類別，
     * {@code unwrap(PGConnection.class)} 會丟出 Cannot unwrap to org.postgresql.PGConnection。
     * 備份（COPY 匯出）、升到 v6、用備份還原（COPY 匯入）都必須照常完成。
     */
    @Test
    void fromV5WithData_backupUpgradeAndRestore_whenDriverIsFromAnotherClassLoader() throws Exception {
        try (Env e = new Env("foila_mig_v5_isolated")) {
            e.q(conn -> e.m().migrate(conn, MigrateRequest.parse(List.of("--to", "5")), "test"));
            e.exec(SEED_PLAYER, SEED_SKILL,
                    "INSERT INTO foila_economy_account (uuid, balance_cents) VALUES ('" + P1 + "', 1500)",
                    "INSERT INTO foila_economy_ledger (tx_id, uuid, amount_cents, balance_after_cents, reason, source_plugin, created_at)"
                            + " VALUES (gen_random_uuid(), '" + P1 + "', 1000, 1000, 'mob-drop', 'test', now()),"
                            + " (gen_random_uuid(), '" + P1 + "', 500, 1500, 'mob-drop', 'test', now())");

            URL driverJar = org.postgresql.Driver.class.getProtectionDomain().getCodeSource().getLocation();
            try (URLClassLoader other = new URLClassLoader(new URL[]{driverJar}, ClassLoader.getPlatformClassLoader())) {
                Driver driver = (Driver) Class.forName("org.postgresql.Driver", true, other)
                        .getDeclaredConstructor().newInstance();
                Assertions.assertNotSame(org.postgresql.Driver.class, driver.getClass(), "必須是另一份驅動程式");
                Properties props = new Properties();
                props.setProperty("user", user);
                props.setProperty("password", password);
                String u = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + e.schema;
                try (Connection conn = driver.connect(u, props)) {
                    Assertions.assertFalse(conn instanceof org.postgresql.PGConnection);
                    SQLException old = Assertions.assertThrows(SQLException.class,
                            () -> conn.unwrap(org.postgresql.PGConnection.class), "重現正式服的錯誤");
                    Assertions.assertTrue(old.getMessage().contains("Cannot unwrap"), old.getMessage());

                    List<Migration> done = e.m().migrateToLatestAndVerify(conn, "test");
                    Assertions.assertEquals(List.of(6, 7, 8, 9, 10), done.stream().map(Migration::version).toList());

                    List<DbBackupStore.BackupInfo> backups = e.m().listBackups();
                    Assertions.assertEquals(2, backups.size(), "建到 v5 時一份（v0），升 v6 前一份（v5）");
                    DbBackupStore.BackupInfo v5 = backups.get(0);
                    Assertions.assertEquals(5, v5.schemaVersion());
                    Assertions.assertEquals(List.of(), e.m().backupStore().verifyFiles(v5));
                    Assertions.assertTrue(v5.tables().stream().anyMatch(t -> t.table().equals("foila_player") && t.rows() == 1));
                    Assertions.assertTrue(v5.tables().stream().anyMatch(t -> t.table().equals("foila_economy_ledger") && t.rows() == 2));

                    // 用 v5 的備份回退並還原（COPY 匯入也走同一條路）
                    e.exec("UPDATE foila_economy_account SET balance_cents = 1");
                    e.exec("DELETE FROM foila_player_skill");
                    SchemaMigrator.RollbackOutcome r = e.m().rollback(conn, 5, true, false, v5.id(), "test");
                    Assertions.assertEquals(v5.id(), r.plan().restore().id());
                    Assertions.assertEquals((Integer) 5, e.m().status(conn).current());
                    Assertions.assertEquals(1500, e.count("SELECT balance_cents FROM foila_economy_account"));
                    Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player_skill WHERE skill_id = 'iron_skin'"));

                    e.m().migrateToLatestAndVerify(conn, "test");
                }
            }
            Assertions.assertEquals(reference(), structure(e));
            Assertions.assertEquals(1, e.count("SELECT COUNT(*) FROM foila_player WHERE level = 7 AND xp = 1234"));
            Assertions.assertEquals(2, e.count("SELECT COUNT(*) FROM foila_economy_ledger"));
            Assertions.assertTrue(e.log().contains("執行前備份（v5"), e.log());
            Assertions.assertTrue(e.log().contains("v6 V6WorldInventoriesAndBags：成功"), e.log());
        }
    }
}
