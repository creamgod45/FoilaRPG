package dev.foila.rpg.bag;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.inventory.WorldInventoryRepository;
import dev.foila.rpg.storage.Database;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 提袋與分世界背包的資料表（v6）在真的 PostgreSQL 上的行為：鎖、revision 保護、補發。
 * 只在設定 FOILA_TEST_DB_URL 時執行。
 */
class BagRepositoryPostgresTest {

    private static Database db;
    private static BagRepository bags;
    private static WorldInventoryRepository inventories;
    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();

    @BeforeAll
    static void open() throws Exception {
        String url = System.getenv("FOILA_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未設定 FOILA_TEST_DB_URL，略過 PostgreSQL 測試");
        db = new Database(new Settings.DbSettings(url,
                System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres"),
                System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", ""),
                2, 0, 5000, 10000, 30000, 2));
        db.migrator().setBackupStore(new dev.foila.rpg.storage.migration.DbBackupStore(
                java.nio.file.Files.createTempDirectory("foila-db-backup")));
        db.open();
        bags = new BagRepository(db);
        inventories = new WorldInventoryRepository(db);
    }

    @AfterAll
    static void close() throws Exception {
        if (db == null) {
            return;
        }
        db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM foila_bag WHERE created_by IN (?, ?) OR last_opened_by IN (?, ?) OR bag_type LIKE 'test%'")) {
                ps.setObject(1, A);
                ps.setObject(2, B);
                ps.setObject(3, A);
                ps.setObject(4, B);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM foila_world_inventory WHERE uuid IN (?, ?)")) {
                ps.setObject(1, A);
                ps.setObject(2, B);
                ps.executeUpdate();
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
        db.close();
    }

    private static <T> T get(java.util.concurrent.CompletableFuture<T> f) throws Exception {
        return f.get(10, TimeUnit.SECONDS);
    }

    @Test
    void lockIsExclusiveReentrantAndSurvivesUntilReleased() throws Exception {
        UUID bag = UUID.randomUUID();
        get(bags.create(bag, "test-small", A));
        BagStore.Acquired a = get(bags.acquire(bag, "test-small", A));
        Assertions.assertTrue(a.granted());
        Assertions.assertEquals("test-small", a.type());
        Assertions.assertTrue(a.data().isEmpty());
        Assertions.assertTrue(get(bags.acquire(bag, "test-small", A)).granted(), "同一位玩家可重入");
        BagStore.Acquired b = get(bags.acquire(bag, "test-small", B));
        Assertions.assertFalse(b.granted());
        Assertions.assertEquals(A, b.lockedBy());

        Assertions.assertTrue(get(bags.save(bag, 10, new byte[]{1}, A, false)));
        Assertions.assertFalse(get(bags.save(bag, 20, new byte[]{2}, B, true)), "別人鎖著時不能寫");
        Assertions.assertFalse(get(bags.save(bag, 9, new byte[]{3}, A, true)), "舊 revision 不寫，但會解鎖");
        BagStore.Info info = get(bags.find(bag)).orElseThrow();
        Assertions.assertNull(info.lockedBy());
        Assertions.assertArrayEquals(new byte[]{1}, info.data().orElseThrow());
        Assertions.assertEquals(A, info.lastOpenedBy());

        Assertions.assertTrue(get(bags.acquire(bag, null, ADMIN)).granted(), "管理員一樣要拿鎖");
        Assertions.assertEquals(A, get(bags.find(bag)).orElseThrow().lastOpenedBy(), "管理員不改最後打開的玩家");
        Assertions.assertFalse(get(bags.acquire(bag, "test-small", A)).granted(), "管理員開著時玩家打不開");
        Assertions.assertEquals(Optional.of(ADMIN), get(bags.forceUnlock(bag)));
        Assertions.assertEquals(1, get(bags.listFor(A, 20)).stream().filter(i -> i.bagId().equals(bag)).count());
        Assertions.assertEquals(List.of(bag), get(bags.findByPrefix(bag.toString().substring(0, 13))));
    }

    @Test
    void acquireWithoutTypeDoesNotCreateAndReleaseAllClearsLocks() throws Exception {
        UUID missing = UUID.randomUUID();
        BagStore.Acquired r = get(bags.acquire(missing, null, ADMIN));
        Assertions.assertFalse(r.granted());
        Assertions.assertNull(r.type());
        Assertions.assertTrue(get(bags.find(missing)).isEmpty());

        UUID x = UUID.randomUUID();
        UUID y = UUID.randomUUID();
        get(bags.acquire(x, "test-a", B));
        get(bags.acquire(y, "test-a", B));
        Assertions.assertEquals(2, get(bags.releaseAll(B)));
        Assertions.assertTrue(get(bags.acquire(x, "test-a", A)).granted());
        get(bags.release(x, A));
        Assertions.assertNull(get(bags.find(x)).orElseThrow().lockedBy());
    }

    @Test
    void reissueMovesContentsAndRetiresOldBagAtomically() throws Exception {
        UUID old = UUID.randomUUID();
        get(bags.create(old, "test-small", A));
        get(bags.acquire(old, "test-small", A));
        get(bags.save(old, 50, new byte[]{9, 9}, A, false));
        BagStore.Reissued locked = get(bags.reissue(old, UUID.randomUUID()));
        Assertions.assertFalse(locked.ok(), "鎖著時不能補發");
        get(bags.release(old, A));

        UUID fresh = UUID.randomUUID();
        BagStore.Reissued r = get(bags.reissue(old, fresh));
        Assertions.assertTrue(r.ok(), r.reason());
        Assertions.assertArrayEquals(new byte[]{9, 9}, r.data().orElseThrow());
        BagStore.Info n = get(bags.find(fresh)).orElseThrow();
        Assertions.assertArrayEquals(new byte[]{9, 9}, n.data().orElseThrow());
        Assertions.assertEquals(A, n.createdBy());
        BagStore.Info o = get(bags.find(old)).orElseThrow();
        Assertions.assertEquals(BagStore.RETIRED, o.type());
        Assertions.assertTrue(o.data().isEmpty());
        // 舊提袋的殘留記錄（任何 revision）都寫不回去
        get(bags.acquire(old, "test-small", A));
        Assertions.assertFalse(get(bags.save(old, System.currentTimeMillis() * 10, new byte[]{1}, A, true)));
        Assertions.assertFalse(get(bags.reissue(old, UUID.randomUUID())).ok(), "作廢的不能再補發");
    }

    @Test
    void worldInventoryRowsAreGuardedByRevision() throws Exception {
        Assertions.assertTrue(get(inventories.load(A, "rpg")).isEmpty());
        Assertions.assertTrue(get(inventories.save(A, "rpg", 100, new byte[]{1})));
        Assertions.assertFalse(get(inventories.save(A, "rpg", 100, new byte[]{2})), "相同 revision 略過");
        Assertions.assertFalse(get(inventories.save(A, "rpg", 99, new byte[]{3})), "舊 revision 略過");
        Assertions.assertTrue(get(inventories.save(A, "rpg", 101, new byte[]{4})));
        Assertions.assertArrayEquals(new byte[]{4}, get(inventories.load(A, "rpg")).orElseThrow());
        Assertions.assertTrue(get(inventories.save(A, "city", 1, new byte[]{5})), "不同群組各一列");
        Assertions.assertArrayEquals(new byte[]{5}, get(inventories.load(A, "city")).orElseThrow());
    }
}
