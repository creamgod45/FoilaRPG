package dev.foila.rpg.bag;

import dev.foila.rpg.inventory.GroupSnapshot;
import dev.foila.rpg.inventory.InventoryAspect;
import dev.foila.rpg.inventory.SnapshotCodec;
import dev.foila.rpg.inventory.WorldInventorySettings;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/** 提袋：鎖、重複點擊、打開期間的記錄與寫入、當機補寫、管理員取出與日誌。 */
class BagServiceTest {

    /** 測試會故意製造資料庫錯誤，日誌不輸出，避免淹沒 CI 的失敗摘要。 */
    static Logger quietLogger() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        return l;
    }


    // ------------------------------------------------------------------ 測試環境

    /** 玩家執行緒：依 tick 執行的工作。 */
    static final class Clock {
        long tick;
        final List<long[]> order = new ArrayList<>();
        final Map<Long, Deque<Runnable>> due = new HashMap<>();

        void at(long t, Runnable r) {
            due.computeIfAbsent(t, k -> new ArrayDeque<>()).add(r);
        }

        /** 執行目前 tick 的工作（含執行中新排入同一 tick 的）。 */
        void runNow() {
            int guard = 0;
            Deque<Runnable> q;
            while ((q = due.get(tick)) != null && !q.isEmpty()) {
                q.poll().run();
                if (++guard > 10_000) {
                    throw new AssertionError("停不下來");
                }
            }
        }

        void advance(int ticks) {
            for (int i = 0; i < ticks; i++) {
                runNow();
                tick++;
            }
            runNow();
        }
    }

    static final class FakeStore implements BagStore {
        static final class Row {
            String type;
            long revision;
            byte[] data;
            UUID lockedBy;
            UUID createdBy;
            UUID lastOpenedBy;
        }

        final Map<UUID, Row> rows = new LinkedHashMap<>();
        boolean holdAcquire;
        boolean holdSaves;
        final Deque<Runnable> pending = new ArrayDeque<>();
        int acquires;

        private <T> CompletableFuture<T> later(boolean hold, java.util.function.Supplier<T> work) {
            CompletableFuture<T> f = new CompletableFuture<>();
            Runnable r = () -> f.complete(work.get());
            if (hold) {
                pending.add(r);
            } else {
                r.run();
            }
            return f;
        }

        void release() {
            while (!pending.isEmpty()) {
                pending.poll().run();
            }
        }

        @Override
        public CompletableFuture<Optional<Info>> find(UUID bagId) {
            Row r = rows.get(bagId);
            return CompletableFuture.completedFuture(r == null ? Optional.empty() : Optional.of(new Info(bagId, r.type,
                    r.createdBy, r.lastOpenedBy, r.lockedBy, r.revision, null, Optional.ofNullable(r.data))));
        }

        @Override
        public CompletableFuture<List<UUID>> findByPrefix(String prefix) {
            return CompletableFuture.completedFuture(rows.keySet().stream()
                    .filter(id -> id.toString().startsWith(prefix)).toList());
        }

        @Override
        public CompletableFuture<List<Info>> listFor(UUID player, int limit) {
            return CompletableFuture.completedFuture(List.of());
        }

        @Override
        public CompletableFuture<Void> create(UUID bagId, String type, UUID creator) {
            Row r = rows.computeIfAbsent(bagId, k -> new Row());
            if (r.type == null) {
                r.type = type;
                r.createdBy = creator;
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Acquired> acquire(UUID bagId, String type, UUID player) {
            acquires++;
            return later(holdAcquire, () -> {
                Row r = rows.get(bagId);
                if (r == null) {
                    if (type == null) {
                        return new Acquired(false, null, null, 0, Optional.empty());
                    }
                    r = new Row();
                    r.type = type;
                    rows.put(bagId, r);
                }
                if (r.lockedBy != null && !r.lockedBy.equals(player)) {
                    return new Acquired(false, r.lockedBy, r.type, r.revision, Optional.empty());
                }
                r.lockedBy = player;
                if (type != null) {
                    r.lastOpenedBy = player;
                }
                return new Acquired(true, player, r.type, r.revision, Optional.ofNullable(r.data));
            });
        }

        @Override
        public CompletableFuture<Boolean> save(UUID bagId, long revision, byte[] data, UUID player, boolean release) {
            return later(holdSaves, () -> {
                Row r = rows.get(bagId);
                boolean written = false;
                if (r != null && r.revision < revision && (r.lockedBy == null || r.lockedBy.equals(player))) {
                    r.revision = revision;
                    r.data = data;
                    written = true;
                }
                if (release && r != null && player.equals(r.lockedBy)) {
                    r.lockedBy = null;
                }
                return written;
            });
        }

        @Override
        public CompletableFuture<Void> release(UUID bagId, UUID player) {
            return later(false, () -> {
                Row r = rows.get(bagId);
                if (r != null && player.equals(r.lockedBy)) {
                    r.lockedBy = null;
                }
                return null;
            });
        }

        @Override
        public CompletableFuture<Integer> releaseAll(UUID player) {
            return later(holdSaves, () -> {
                int n = 0;
                for (Row r : rows.values()) {
                    if (player.equals(r.lockedBy)) {
                        r.lockedBy = null;
                        n++;
                    }
                }
                return n;
            });
        }

        @Override
        public CompletableFuture<Optional<UUID>> forceUnlock(UUID bagId) {
            Row r = rows.get(bagId);
            UUID was = r == null ? null : r.lockedBy;
            if (r != null) {
                r.lockedBy = null;
            }
            return CompletableFuture.completedFuture(Optional.ofNullable(was));
        }

        @Override
        public CompletableFuture<Reissued> reissue(UUID oldId, UUID newId) {
            throw new UnsupportedOperationException();
        }

        List<String> contents(UUID bagId) {
            Row r = rows.get(bagId);
            return r == null || r.data == null ? List.of() : ids(SnapshotCodec.decode(r.data).inventory());
        }
    }

    static byte[] item(String id) {
        return id.getBytes(StandardCharsets.UTF_8);
    }

    static List<String> ids(List<byte[]> items) {
        List<String> out = new ArrayList<>();
        if (items != null) {
            for (byte[] b : items) {
                if (b.length > 0) {
                    out.add(new String(b, StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    /** 玩家存檔：PDC 裡的提袋記錄。 */
    record File(Map<UUID, byte[]> journal) {
    }

    final class FakeViewer implements BagService.Viewer {
        final UUID uuid = UUID.randomUUID();
        boolean online = true;
        String world = "world";
        BagService.HeldBag held;
        final Map<UUID, byte[]> journal = new LinkedHashMap<>();
        File file = new File(Map.of());
        UUID viewing;
        List<byte[]> view;
        final List<String> messages = new ArrayList<>();

        @Override
        public UUID uuid() {
            return uuid;
        }

        @Override
        public String name() {
            return "p-" + uuid.toString().substring(0, 4);
        }

        @Override
        public void runOnPlayerThread(Runnable task, Runnable retired) {
            clock.at(clock.tick, () -> {
                if (online) {
                    task.run();
                } else {
                    retired.run();
                }
            });
        }

        @Override
        public void runLater(long ticks, Runnable task, Runnable retired) {
            clock.at(clock.tick + ticks, () -> {
                if (online) {
                    task.run();
                } else {
                    retired.run();
                }
            });
        }

        @Override
        public Optional<BagService.HeldBag> heldBag() {
            return Optional.ofNullable(held);
        }

        @Override
        public String worldName() {
            return world;
        }

        @Override
        public Map<UUID, byte[]> journal() {
            return new HashMap<>(journal);
        }

        @Override
        public void putJournal(UUID bagId, byte[] data) {
            journal.put(bagId, data);
        }

        @Override
        public void removeJournal(UUID bagId) {
            journal.remove(bagId);
        }

        @Override
        public void saveFile() {
            file = new File(new LinkedHashMap<>(journal));
        }

        @Override
        public boolean openView(UUID bagId, BagType type, List<byte[]> contents) {
            viewing = bagId;
            view = new ArrayList<>(contents);
            return true;
        }

        @Override
        public List<byte[]> viewContents(UUID bagId) {
            return bagId.equals(viewing) ? new ArrayList<>(view) : null;
        }

        @Override
        public void message(String text) {
            messages.add(text);
        }

        @Override
        public String describe(List<byte[]> contents) {
            return ids(contents).toString();
        }

        /** 玩家把東西放進提袋格子（觸發點擊事件）。 */
        void put(int slot, String id) {
            view.set(slot, item(id));
            service.changed(this);
        }

        void take(int slot) {
            view.set(slot, new byte[0]);
            service.changed(this);
        }

        void close() {
            UUID was = viewing;
            List<byte[]> c = view;
            viewing = null;
            service.close(this, was, c);
        }

        FakeViewer crashAndRejoin() {
            online = false;
            FakeViewer back = new FakeViewer();
            back.journal.putAll(file.journal());
            back.file = file;
            back.held = held;
            return back.withUuid(uuid);
        }

        FakeViewer withUuid(UUID u) {
            FakeViewer v = this;
            try {
                java.lang.reflect.Field f = FakeViewer.class.getDeclaredField("uuid");
                f.setAccessible(true);
                f.set(v, u);
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
            return v;
        }
    }

    private static final BagType SMALL = new BagType("small", "小背包", "LEATHER", 2, Set.of());
    private static final BagType CITY_ONLY = new BagType("city-bag", "城市包", "LEATHER", 1, Set.of("city"));
    private static final WorldInventorySettings WORLDS = new WorldInventorySettings(true, "rpg",
            Map.of("city", "city"), true, EnumSet.of(InventoryAspect.INVENTORY), true, 5);

    final Clock clock = new Clock();
    final FakeStore store = new FakeStore();
    final List<String> audit = new ArrayList<>();
    long now = 1_000;
    BagService service = newService();

    BagService newService() {
        return new BagService(new BagSettings(true, 20, Map.of("small", SMALL, "city-bag", CITY_ONLY), Set.of()),
                WORLDS, store, quietLogger(), () -> now++, audit::add);
    }

    private FakeViewer holding(UUID bag, String type) {
        FakeViewer v = new FakeViewer();
        v.held = new BagService.HeldBag(bag, type);
        return v;
    }

    private void open(FakeViewer v) {
        Assertions.assertTrue(service.open(v));
        clock.advance(0);
    }

    // ------------------------------------------------------------------ 測試

    @Test
    void openPutCloseAndReopenKeepsContentsInDatabaseOnly() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        open(a);
        Assertions.assertEquals(bag, a.viewing);
        Assertions.assertEquals(18, a.view.size(), "2 列 = 18 格");
        Assertions.assertEquals(a.uuid, store.rows.get(bag).lockedBy, "打開時上鎖");
        a.put(0, "diamond");
        a.put(5, "sword");
        a.close();
        clock.advance(1);
        Assertions.assertEquals(List.of("diamond", "sword"), store.contents(bag));
        Assertions.assertNull(store.rows.get(bag).lockedBy, "關閉後解鎖");
        Assertions.assertTrue(a.journal.isEmpty(), "寫進資料庫後移除記錄");
        Assertions.assertEquals(0, service.openSessions());

        a.held = new BagService.HeldBag(bag, "small");
        open(a);
        Assertions.assertEquals(List.of("diamond", "sword"), ids(a.view));
    }

    @Test
    void sameBagCannotBeOpenedByTwoPlayersEvenWithACopiedItem() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        FakeViewer b = holding(bag, "small");   // 被複製的提袋物品
        open(a);
        open(b);
        Assertions.assertNull(b.viewing);
        Assertions.assertTrue(b.messages.get(0).contains("使用中"), b.messages.toString());
        a.put(0, "gold");
        a.close();
        clock.advance(1);
        open(b);
        Assertions.assertEquals(List.of("gold"), ids(b.view), "第二個人看到的是同一份內容，不是複製的");
        b.take(0);
        b.close();
        clock.advance(1);
        Assertions.assertEquals(List.of(), store.contents(bag));
    }

    @Test
    void repeatedRightClicksOpenOnlyOnce() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        store.holdAcquire = true;
        for (int i = 0; i < 5; i++) {
            service.open(a);
        }
        Assertions.assertEquals(1, store.acquires);
        store.release();
        clock.advance(0);
        Assertions.assertEquals(bag, a.viewing);
        Assertions.assertEquals(1, service.openSessions());
    }

    @Test
    void switchingHeldItemWhileLoadingAbortsAndUnlocks() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        store.holdAcquire = true;
        service.open(a);
        a.held = null;                 // 讀取期間把提袋換掉（例如丟出）
        store.release();
        clock.advance(0);
        Assertions.assertNull(a.viewing);
        Assertions.assertNull(store.rows.get(bag).lockedBy);
        Assertions.assertEquals(0, service.openSessions());
    }

    @Test
    void changesAreJournaledNextTickAndSavedLaterWhileStillLocked() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        open(a);
        a.put(0, "apple");
        Assertions.assertTrue(a.journal.isEmpty(), "同一個 tick 還沒記錄");
        clock.advance(1);
        Assertions.assertTrue(a.journal.containsKey(bag), "下一個 tick 記在玩家資料");
        Assertions.assertEquals(List.of(), store.contents(bag), "資料庫還沒寫");
        clock.advance(20);
        Assertions.assertEquals(List.of("apple"), store.contents(bag), "定時寫入");
        Assertions.assertTrue(a.file.journal().containsKey(bag), "寫資料庫前先寫玩家存檔");
        Assertions.assertEquals(a.uuid, store.rows.get(bag).lockedBy, "還開著就保持上鎖");
    }

    @Test
    void crashWhileOpenKeepsBagLockedUntilOwnerRejoinsAndFlushes() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        open(a);
        a.put(0, "emerald");
        clock.advance(1);
        a.saveFile();                  // 原版自動存檔帶著記錄
        store.holdSaves = true;
        clock.advance(20);             // 資料庫寫入卡住
        store.pending.clear();         // 當機，排隊的寫入丟失
        store.holdSaves = false;
        FakeViewer back = a.crashAndRejoin();
        service = newService();        // 新的伺服器行程

        FakeViewer thief = holding(bag, "small");
        open(thief);
        Assertions.assertNull(thief.viewing, "主人還沒補寫前，別人打不開（不會讀到舊內容）");

        service.onJoin(back);
        clock.advance(1);
        Assertions.assertEquals(List.of("emerald"), store.contents(bag), "登入時用玩家存檔補寫");
        Assertions.assertNull(store.rows.get(bag).lockedBy, "補寫後解鎖");
        Assertions.assertTrue(back.journal.isEmpty());
        open(thief);
        Assertions.assertEquals(List.of("emerald"), ids(thief.view));
    }

    @Test
    void reopeningBeforeDatabaseCaughtUpUsesTheNewerJournal() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        open(a);
        a.put(0, "pearl");
        store.holdSaves = true;
        a.close();                     // 寫入卡住，記錄還在
        clock.advance(1);
        Assertions.assertTrue(a.journal.containsKey(bag));
        a.held = new BagService.HeldBag(bag, "small");
        open(a);                       // 鎖仍是自己的（可重入），內容要用較新的記錄
        store.release();
        clock.advance(1);
        Assertions.assertEquals(List.of("pearl"), ids(a.view));
    }

    @Test
    void groupRestrictionIsChecked() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "city-bag");
        open(a);
        Assertions.assertNull(a.viewing);
        Assertions.assertEquals(0, store.acquires, "不在允許的群組就不碰資料庫");
        a.world = "city";
        open(a);
        Assertions.assertEquals(bag, a.viewing);
    }

    @Test
    void contentsBeyondCapacityAreNotOpenedOrTruncated() {
        UUID bag = UUID.randomUUID();
        store.create(bag, "small", null);
        List<byte[]> big = new ArrayList<>();
        for (int i = 0; i < 27; i++) {
            big.add(i == 25 ? item("extra") : new byte[0]);
        }
        store.rows.get(bag).data = SnapshotCodec.encode(new GroupSnapshot("small", 5,
                Set.of(InventoryAspect.INVENTORY), big, null, null, null, null, null));
        store.rows.get(bag).revision = 5;
        FakeViewer a = holding(bag, "small");
        open(a);
        Assertions.assertNull(a.viewing, "超過容量的格子有東西：不打開，避免被截掉");
        Assertions.assertNull(store.rows.get(bag).lockedBy);
        Assertions.assertEquals(List.of("extra"), store.contents(bag));
    }

    @Test
    void retiredBagCannotBeOpened() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, BagStore.RETIRED);
        open(a);
        Assertions.assertNull(a.viewing);
        Assertions.assertTrue(a.messages.get(0).contains("作廢"));
    }

    @Test
    void adminTakeLocksOutThePlayerAndIsAudited() {
        UUID bag = UUID.randomUUID();
        FakeViewer owner = holding(bag, "small");
        open(owner);
        owner.put(0, "ruby");
        owner.close();
        clock.advance(1);

        FakeViewer admin = new FakeViewer();
        service.openAsAdmin(admin, bag);
        clock.advance(0);
        Assertions.assertEquals(bag, admin.viewing, "管理員不需要拿著提袋");
        owner.held = new BagService.HeldBag(bag, "small");
        open(owner);
        Assertions.assertNull(owner.viewing, "管理員開著時，玩家打不開");

        admin.take(0);
        admin.close();
        clock.advance(1);
        Assertions.assertEquals(List.of(), store.contents(bag));
        Assertions.assertEquals(owner.uuid, store.rows.get(bag).lastOpenedBy, "管理員打開不改最後打開的玩家");
        Assertions.assertEquals(2, audit.size(), audit.toString());
        Assertions.assertTrue(audit.get(0).contains("打開提袋") && audit.get(0).contains("ruby"), audit.get(0));
        Assertions.assertTrue(audit.get(1).contains("關閉提袋") && audit.get(1).contains("[ruby]")
                && audit.get(1).contains("關閉時 []"), audit.get(1));
    }

    @Test
    void adminCannotTakeWhilePlayerHasItOpenAndUnknownBagIsReported() {
        UUID bag = UUID.randomUUID();
        FakeViewer owner = holding(bag, "small");
        open(owner);
        FakeViewer admin = new FakeViewer();
        service.openAsAdmin(admin, bag);
        clock.advance(0);
        Assertions.assertNull(admin.viewing);
        Assertions.assertTrue(admin.messages.get(0).contains("使用中"), admin.messages.toString());

        service.openAsAdmin(admin, UUID.randomUUID());
        clock.advance(0);
        Assertions.assertTrue(admin.messages.get(1).contains("沒有這個提袋"), admin.messages.toString());
        Assertions.assertEquals(1, store.rows.size(), "管理員打開不存在的編號不會建立提袋");
    }

    @Test
    void staleJournalAfterForcedUnlockCannotOverwriteNewerContents() {
        UUID bag = UUID.randomUUID();
        FakeViewer a = holding(bag, "small");
        open(a);
        a.put(0, "old-stuff");
        clock.advance(1);
        a.saveFile();
        store.holdSaves = true;
        FakeViewer aBack = a.crashAndRejoin();     // A 當機，一直沒回來
        store.pending.clear();
        store.holdSaves = false;
        service = newService();
        store.forceUnlock(bag);                    // 管理員強制解鎖

        FakeViewer b = holding(bag, "small");
        open(b);
        b.put(1, "new-stuff");
        b.close();
        clock.advance(1);

        service.onJoin(aBack);                     // A 終於回來，補寫舊記錄
        clock.advance(1);
        Assertions.assertEquals(List.of("new-stuff"), store.contents(bag), "舊記錄被 revision 擋下");
        Assertions.assertTrue(aBack.journal.isEmpty());
    }
}
