package dev.foila.rpg.storage;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 對真實 PostgreSQL 驗證遷移與 revision 保護的 upsert。
 *
 * <p>只在設定環境變數 {@code FOILA_TEST_DB_URL}（以及 {@code FOILA_TEST_DB_USER}、
 * {@code FOILA_TEST_DB_PASSWORD}）時執行，否則略過。請指向專用的測試資料庫，
 * 不要指向正式伺服器的資料庫：測試會建立資料表並寫入、刪除測試資料列。
 */
class ProfileRepositoryPostgresTest {

    private static Database db;
    private static ProfileRepository repo;
    private static final UUID PLAYER = UUID.randomUUID();

    @BeforeAll
    static void open() throws Exception {
        String url = System.getenv("FOILA_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未設定 FOILA_TEST_DB_URL，略過 PostgreSQL 測試");
        db = new Database(new Settings.DbSettings(url,
                System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres"),
                System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", ""),
                4, 1, 5000, 10000, 30000, 4));
        db.migrator().setBackupStore(new dev.foila.rpg.storage.migration.DbBackupStore(
                java.nio.file.Files.createTempDirectory("foila-db-backup")));
        db.open();
        repo = new ProfileRepository(db);
    }

    @AfterAll
    static void close() throws Exception {
        if (db == null) {
            return;
        }
        db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM foila_player WHERE uuid = ?")) {
                ps.setObject(1, PLAYER);
                return ps.executeUpdate();
            }
        }).get(10, TimeUnit.SECONDS);
        db.close();
    }

    private static PlayerProfile.Snapshot snap(long xp, Set<String> skills, long revision) {
        return new PlayerProfile.Snapshot(PLAYER, "Tester", "warrior", 2, xp, 1, 3,
                Map.of(PrimaryAttribute.STR, (int) xp), skills, revision);
    }

    @Test
    void onlyNewerRevisionsAreApplied() throws Exception {
        Assertions.assertEquals(0L, repo.load(PLAYER, "Tester").get(10, TimeUnit.SECONDS).revision(),
                "不存在的玩家應回傳 revision 0");

        Assertions.assertTrue(repo.save(snap(20, Set.of("iron_skin", "berserk"), 5)).get(10, TimeUnit.SECONDS));

        // 舊快照晚到：整筆略過，玩家資料與技能表都不變
        Assertions.assertFalse(repo.save(snap(10, Set.of(), 4)).get(10, TimeUnit.SECONDS));
        // 相同版本也不覆寫
        Assertions.assertFalse(repo.save(snap(99, Set.of(), 5)).get(10, TimeUnit.SECONDS));

        PlayerProfile.Snapshot loaded = repo.load(PLAYER, "Tester").get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(20L, loaded.xp());
        Assertions.assertEquals(5L, loaded.revision());
        Assertions.assertEquals(Set.of("iron_skin", "berserk"), loaded.unlocked());
        Assertions.assertEquals(20, loaded.allocated().get(PrimaryAttribute.STR));

        // 較新的快照會覆寫，包含技能表
        Assertions.assertTrue(repo.save(snap(30, Set.of("iron_skin"), 6)).get(10, TimeUnit.SECONDS));
        loaded = repo.load(PLAYER, "Tester").get(10, TimeUnit.SECONDS);
        Assertions.assertEquals(30L, loaded.xp());
        Assertions.assertEquals(6L, loaded.revision());
        Assertions.assertEquals(Set.of("iron_skin"), loaded.unlocked());
    }

    @Test
    void eachProgressionGroupIsStoredSeparately() throws Exception {
        UUID player = UUID.randomUUID();
        try {
            Assertions.assertTrue(repo.loadAll(player, "Two").get(10, TimeUnit.SECONDS).isEmpty());
            Assertions.assertTrue(repo.save("rpg", new PlayerProfile.Snapshot(player, "Two", "warrior", 12, 900, 2, 4,
                    Map.of(PrimaryAttribute.STR, 9), Set.of("iron_skin"), 3)).get(10, TimeUnit.SECONDS));
            Assertions.assertTrue(repo.save("city", new PlayerProfile.Snapshot(player, "Two", null, 2, 70, 0, 3,
                    Map.of(PrimaryAttribute.VIT, 1), Set.of(), 1)).get(10, TimeUnit.SECONDS));
            // 城市的版本號比 RPG 小也照樣寫入：revision 是每個群組各自比較
            Assertions.assertTrue(repo.save("city", new PlayerProfile.Snapshot(player, "Two", null, 3, 140, 0, 5,
                    Map.of(PrimaryAttribute.VIT, 2), Set.of(), 2)).get(10, TimeUnit.SECONDS));

            Map<String, PlayerProfile.Snapshot> all = repo.loadAll(player, "Two").get(10, TimeUnit.SECONDS);
            Assertions.assertEquals(Set.of("rpg", "city"), all.keySet());
            Assertions.assertEquals(12, all.get("rpg").level());
            Assertions.assertEquals(Set.of("iron_skin"), all.get("rpg").unlocked());
            Assertions.assertEquals(9, all.get("rpg").allocated().get(PrimaryAttribute.STR));
            Assertions.assertEquals(3, all.get("city").level());
            Assertions.assertEquals(2, all.get("city").allocated().get(PrimaryAttribute.VIT));
            Assertions.assertEquals(Set.of(), all.get("city").unlocked());
            Assertions.assertEquals(12, repo.load(player, "Two").get(10, TimeUnit.SECONDS).level(), "load() 讀 rpg");
        } finally {
            db.run(conn -> {
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM foila_player WHERE uuid = ?")) {
                    ps.setObject(1, player);
                    return ps.executeUpdate();
                }
            }).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void migrationIsIdempotent() throws Exception {
        // 第二次 open 不應重跑已完成的步驟或失敗
        Database again = new Database(new Settings.DbSettings(System.getenv("FOILA_TEST_DB_URL"),
                System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres"),
                System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", ""),
                2, 0, 5000, 10000, 30000, 1));
        again.migrator().setBackupStore(new dev.foila.rpg.storage.migration.DbBackupStore(
                java.nio.file.Files.createTempDirectory("foila-db-backup")));
        try {
            again.open();
            int version = again.run(conn -> {
                try (var st = conn.createStatement();
                     var rs = st.executeQuery("SELECT MAX(version) FROM foila_schema_version")) {
                    rs.next();
                    return rs.getInt(1);
                }
            }).get(10, TimeUnit.SECONDS);
            Assertions.assertEquals(Database.SCHEMA_VERSION, version);
        } finally {
            again.close();
        }
    }
}
