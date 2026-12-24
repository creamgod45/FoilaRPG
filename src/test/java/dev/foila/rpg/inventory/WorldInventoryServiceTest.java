package dev.foila.rpg.inventory;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/** 依世界分割背包的切換邏輯：原子性、重複觸發、當機與資料庫失敗時不複製也不遺失。 */
class WorldInventoryServiceTest {

    /** 測試會故意製造資料庫錯誤，日誌不輸出，避免淹沒 CI 的失敗摘要。 */
    static Logger quietLogger() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        return l;
    }


    private static final Set<String> GROUPS = Set.of("rpg", "city");
    private static final WorldInventorySettings SETTINGS = new WorldInventorySettings(true, "rpg",
            Map.of("city", "city"), true, EnumSet.of(InventoryAspect.INVENTORY, InventoryAspect.HEALTH), true, 5);

    private final FakeWorld w = new FakeWorld();
    private WorldInventoryService service = newService();

    /** 新的伺服器行程（當機重開時，進行中的狀態全部消失）。 */
    private WorldInventoryService newService() {
        return new WorldInventoryService(SETTINGS, w.store, quietLogger(), () -> w.now++);
    }

    private FakeWorld.FakePlayer join(String world, String... items) {
        FakeWorld.FakePlayer p = w.new FakePlayer(UUID.randomUUID(), world, List.of(items));
        service.onJoin(p);
        w.tick();
        return p;
    }

    private void go(FakeWorld.FakePlayer p, String world) {
        p.world = world;
        service.sync(p);
        w.tick();
    }

    private void assertExactlyOnce(FakeWorld.FakePlayer p, List<String> expected) {
        List<String> actual = new ArrayList<>(w.effectiveItems(p, GROUPS));
        Assertions.assertEquals(new HashSet<>(actual).size(), actual.size(), "物品被複製了：" + actual);
        Assertions.assertEquals(new HashSet<>(expected), new HashSet<>(actual), "物品遺失或多出");
    }

    @Test
    void firstEnableAdoptsCurrentInventoryForCurrentGroup() {
        FakeWorld.FakePlayer p = join("world", "sword");
        Assertions.assertEquals("rpg", p.liveGroup);
        Assertions.assertEquals(List.of("sword"), FakeWorld.ids(p.state));
        Assertions.assertEquals(0, w.store.loads, "第一次標記不讀資料庫");
        Assertions.assertEquals(0, service.inFlight());
    }

    @Test
    void groupsOfWorldsAndDimensions() {
        Assertions.assertEquals("city", SETTINGS.groupOf("City"));
        Assertions.assertEquals("city", SETTINGS.groupOf("city_nether"), "X_nether 跟著 X");
        Assertions.assertEquals("rpg", SETTINGS.groupOf("world_the_end"));
        Assertions.assertEquals("rpg", SETTINGS.groupOf("_nether"));
    }

    @Test
    void switchingAndComingBackRestoresEachGroup() {
        FakeWorld.FakePlayer p = join("world", "sword", "shield");
        go(p, "city");
        Assertions.assertEquals("city", p.liveGroup);
        Assertions.assertEquals(List.of(), FakeWorld.ids(p.state), "第一次進城市世界：空背包");
        Assertions.assertTrue(p.outbox.isEmpty(), "寫進資料庫後移除待寫入副本");
        Assertions.assertEquals(1, p.closes, "擷取前關閉介面");
        Assertions.assertTrue(p.fileSaves >= 2, "切換後立即寫玩家存檔");

        p.give("gun");
        go(p, "city_nether");
        Assertions.assertEquals(List.of("gun"), FakeWorld.ids(p.state), "同群組的世界不切換");

        go(p, "world_nether");
        Assertions.assertEquals("rpg", p.liveGroup);
        Assertions.assertEquals(List.of("sword", "shield"), FakeWorld.ids(p.state));
        assertExactlyOnce(p, List.of("sword", "shield", "gun"));
        Assertions.assertEquals(List.of("gun"), FakeWorld.ids(w.store.snapshot(p.uuid, "city")));
    }

    @Test
    void duplicateTriggersAreMergedIntoOneSwitch() {
        FakeWorld.FakePlayer p = join("world", "sword");
        w.store.holdLoads = true;
        p.world = "city";
        for (int i = 0; i < 5; i++) {
            service.sync(p);       // 換世界、重生、定時檢查同時觸發
            service.check(p);
        }
        w.tick();
        Assertions.assertEquals(1, w.store.loads, "進行中的切換只讀一次");
        w.store.releaseLoads();
        w.tick();
        Assertions.assertEquals("city", p.liveGroup);
        Assertions.assertEquals(1, w.store.writes, "只寫一次離開的群組");
        Assertions.assertEquals(0, service.inFlight());
        assertExactlyOnce(p, List.of("sword"));
    }

    @Test
    void worldChangedAgainWhileLoadingDoesNotSwitchToStaleTarget() {
        FakeWorld.FakePlayer p = join("world", "sword");
        w.store.holdLoads = true;
        go(p, "city");
        p.world = "world";          // 讀取期間又被傳回 RPG 世界
        w.store.releaseLoads();
        w.tick();
        Assertions.assertEquals("rpg", p.liveGroup);
        Assertions.assertEquals(List.of("sword"), FakeWorld.ids(p.state));
        Assertions.assertEquals(0, w.store.saves, "沒有切換就不寫入");
        Assertions.assertEquals(0, service.inFlight());
    }

    @Test
    void quitWhileLoadingLeavesEverythingAsIs() {
        FakeWorld.FakePlayer p = join("world", "sword");
        w.store.holdLoads = true;
        go(p, "city");
        p.online = false;
        w.store.releaseLoads();
        w.tick();
        Assertions.assertEquals("rpg", p.liveGroup);
        Assertions.assertEquals(0, service.inFlight(), "離線後不可卡住，之後的觸發才會執行");

        FakeWorld.FakePlayer again = w.new FakePlayer(p.uuid, p.file);
        again.world = "city";          // 下線時人在城市世界
        w.store.holdLoads = false;
        service.onJoin(again);
        w.tick();
        Assertions.assertEquals("city", again.liveGroup, "重新登入後在城市世界就切換");
        assertExactlyOnce(again, List.of("sword"));
    }

    @Test
    void deadPlayerIsNotSwitchedUntilRespawn() {
        FakeWorld.FakePlayer p = join("world", "sword");
        p.dead = true;
        go(p, "city");
        Assertions.assertEquals("rpg", p.liveGroup);
        p.dead = false;
        service.sync(p);       // 重生事件
        w.tick();
        Assertions.assertEquals("city", p.liveGroup);
    }

    @Test
    void crashBeforeDatabaseWriteKeepsTheLeftGroupInThePlayerFile() {
        FakeWorld.FakePlayer p = join("world", "sword", "shield");
        w.store.holdSaves = true;
        go(p, "city");
        Assertions.assertTrue(p.outbox.containsKey("rpg"), "資料庫還沒寫完，副本留在玩家身上");
        Assertions.assertEquals("city", p.file.liveGroup(), "切換結果已寫進玩家存檔");

        w.store.pendingSaves.clear();   // 當機：排隊中的資料庫寫入丟失
        FakeWorld.FakePlayer back = p.crashAndRejoin();
        w.store.holdSaves = false;
        service = newService();
        service.onJoin(back);
        w.tick();
        Assertions.assertTrue(back.outbox.isEmpty(), "登入時補寫");
        Assertions.assertEquals(List.of("sword", "shield"), FakeWorld.ids(w.store.snapshot(p.uuid, "rpg")));
        go(back, "world");
        Assertions.assertEquals(List.of("sword", "shield"), FakeWorld.ids(back.state));
        assertExactlyOnce(back, List.of("sword", "shield"));
    }

    @Test
    void crashAfterDatabaseWriteButBeforeOutboxRemovalIsHarmless() {
        FakeWorld.FakePlayer p = join("world", "sword");
        go(p, "city");
        // 資料庫已寫入、但「移除副本」還沒寫進玩家存檔就當機
        FakeWorld.PlayerFile f = p.file;
        Assertions.assertTrue(f.outbox().containsKey("rpg"));
        FakeWorld.FakePlayer back = p.crashAndRejoin();
        int writesBefore = w.store.writes;
        service = newService();
        service.onJoin(back);
        w.tick();
        Assertions.assertEquals(writesBefore, w.store.writes, "相同 revision 重寫會被略過");
        Assertions.assertTrue(back.outbox.isEmpty());
        assertExactlyOnce(back, List.of("sword"));
    }

    @Test
    void pendingCopyIsPreferredOverOlderDatabaseRow() {
        FakeWorld.FakePlayer p = join("world", "sword");
        go(p, "city");
        p.give("gun");
        go(p, "world");               // city 存進資料庫
        p.give("bow");
        w.store.failSaves = true;
        go(p, "city");                // rpg（sword、bow）寫入失敗，留在副本
        Assertions.assertTrue(p.outbox.containsKey("rpg"));
        go(p, "world");               // 回來時要用副本，不是資料庫裡舊的 rpg（只有 sword）
        Assertions.assertEquals(List.of("sword", "bow"), FakeWorld.ids(p.state));
        Assertions.assertFalse(p.outbox.containsKey("rpg"), "副本已成為身上這份");
        Assertions.assertTrue(p.outbox.containsKey("city"), "city 也寫入失敗，留在副本");
        w.store.failSaves = false;
        service.check(p);
        w.tick();
        Assertions.assertTrue(p.outbox.isEmpty(), "定時檢查補寫");
        assertExactlyOnce(p, List.of("sword", "bow", "gun"));
    }

    @Test
    void failedLoadLeavesPlayerInOldGroupAndRetriesLater() {
        FakeWorld.FakePlayer p = join("world", "sword");
        w.store.failLoads = true;
        go(p, "city");
        Assertions.assertEquals("rpg", p.liveGroup);
        Assertions.assertEquals(List.of("sword"), FakeWorld.ids(p.state));
        w.store.failLoads = false;
        service.check(p);
        w.tick();
        Assertions.assertEquals("city", p.liveGroup);
    }

    @Test
    void failedApplyPutsTheOriginalInventoryBack() {
        FakeWorld.FakePlayer p = join("world", "sword");
        p.failNextApply = true;
        go(p, "city");
        Assertions.assertEquals("rpg", p.liveGroup);
        Assertions.assertEquals(List.of("sword"), FakeWorld.ids(p.state), "原本的背包放回去");
        Assertions.assertTrue(p.outbox.isEmpty());
        Assertions.assertEquals(0, service.inFlight());
        assertExactlyOnce(p, List.of("sword"));
    }

    @Test
    void disabledServiceDoesNothing() {
        WorldInventorySettings off = new WorldInventorySettings(false, "rpg", Map.of("city", "city"), true,
                EnumSet.allOf(InventoryAspect.class), true, 5);
        WorldInventoryService s = new WorldInventoryService(off, w.store, quietLogger(), () -> 1);
        FakeWorld.FakePlayer p = w.new FakePlayer(UUID.randomUUID(), "city", List.of("x"));
        s.onJoin(p);
        s.sync(p);
        w.tick();
        Assertions.assertNull(p.liveGroup);
        Assertions.assertEquals(0, w.store.loads + w.store.saves);
    }

    /** 隨機換世界、撿東西、資料庫延遲或失敗、當機重登；任何時刻每件物品都剛好一份。 */
    @Test
    void randomizedNoDuplicationNoLoss() {
        String[] worlds = {"world", "world_nether", "city", "city_the_end", "mine"};
        for (int seed = 0; seed < 40; seed++) {
            Random r = new Random(seed);
            FakeWorld world = new FakeWorld();
            WorldInventoryService svc = new WorldInventoryService(SETTINGS, world.store, quietLogger(),
                    () -> world.now++);
            FakeWorld.FakePlayer p = world.new FakePlayer(UUID.randomUUID(), "world", List.of("start"));
            svc.onJoin(p);
            world.tick();
            List<String> owned = new ArrayList<>(List.of("start"));
            int counter = 0;
            for (int step = 0; step < 120; step++) {
                switch (r.nextInt(8)) {
                    case 0, 1, 2 -> {
                        p.world = worlds[r.nextInt(worlds.length)];
                        svc.sync(p);
                    }
                    case 3 -> {
                        String id = "i" + seed + "-" + counter++;
                        p.give(id);
                        owned.add(id);
                    }
                    case 4 -> {
                        world.store.holdSaves = r.nextBoolean();
                        world.store.holdLoads = r.nextBoolean();
                        world.store.failSaves = r.nextInt(4) == 0;
                    }
                    case 5 -> {
                        world.store.releaseLoads();
                        world.store.releaseSaves();
                    }
                    case 6 -> svc.check(p);
                    case 7 -> {
                        // 原版自動存檔後當機：排隊中的資料庫工作隨機完成或丟失
                        world.tick();
                        p.saveFile();
                        if (r.nextBoolean()) {
                            world.store.releaseSaves();
                        }
                        world.store.pendingSaves.clear();
                        world.store.pendingLoads.clear();
                        world.playerThread.clear();
                        p = p.crashAndRejoin();
                        world.store.holdLoads = false;
                        world.store.holdSaves = false;
                        world.store.failSaves = false;
                        // 新的伺服器行程：進行中的狀態全部消失
                        svc = new WorldInventoryService(SETTINGS, world.store, quietLogger(),
                                () -> world.now++);
                        svc.onJoin(p);
                    }
                }
                world.tick();
                List<String> actual = world.effectiveItems(p, GROUPS);
                Assertions.assertEquals(new HashSet<>(actual).size(), actual.size(),
                        "seed " + seed + " step " + step + " 物品被複製：" + actual);
                Assertions.assertEquals(new HashSet<>(owned), new HashSet<>(actual),
                        "seed " + seed + " step " + step + " 物品遺失或多出");
            }
            // 收尾：資料庫恢復後全部寫完，回到原本的群組
            world.store.holdLoads = false;
            world.store.holdSaves = false;
            world.store.failSaves = false;
            world.store.releaseLoads();
            world.store.releaseSaves();
            svc.check(p);
            world.tick();
            world.store.releaseSaves();
            world.tick();
            Assertions.assertTrue(p.outbox.isEmpty(), "seed " + seed + "：資料庫恢復後副本都寫完");
        }
    }
}
