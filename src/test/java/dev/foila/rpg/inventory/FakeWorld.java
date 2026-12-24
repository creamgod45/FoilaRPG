package dev.foila.rpg.inventory;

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

/**
 * 測試用的「伺服器」：玩家執行緒是一個手動執行的佇列，資料庫寫入可以延遲、失敗或在當機時丟掉。
 * 物品用唯一字串代表，方便檢查有沒有複製或遺失。
 */
final class FakeWorld {

    final Deque<Runnable> playerThread = new ArrayDeque<>();
    final FakeStore store = new FakeStore();
    long now = 1_000;

    /** 執行玩家執行緒上排隊的工作直到清空（含執行中新排入的）。 */
    void tick() {
        int guard = 0;
        while (!playerThread.isEmpty()) {
            playerThread.poll().run();
            if (++guard > 10_000) {
                throw new AssertionError("玩家執行緒的工作停不下來（無限循環？）");
            }
        }
    }

    static byte[] item(String id) {
        return id.getBytes(StandardCharsets.UTF_8);
    }

    static List<String> ids(GroupSnapshot s) {
        List<String> out = new ArrayList<>();
        if (s != null && s.inventory() != null) {
            for (byte[] b : s.inventory()) {
                if (b.length > 0) {
                    out.add(new String(b, StandardCharsets.UTF_8));
                }
            }
        }
        if (s != null && s.enderChest() != null) {
            for (byte[] b : s.enderChest()) {
                if (b.length > 0) {
                    out.add("ender:" + new String(b, StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 資料庫

    static final class FakeStore implements WorldInventoryStore {
        record Row(long revision, byte[] data) {
        }

        final Map<String, Row> rows = new HashMap<>();
        int loads;
        int saves;
        int writes;
        /** true：load 先不完成，留在 pendingLoads。 */
        boolean holdLoads;
        /** true：save 先不完成，留在 pendingSaves（當機時可以丟掉）。 */
        boolean holdSaves;
        boolean failSaves;
        boolean failLoads;
        final Deque<Runnable> pendingLoads = new ArrayDeque<>();
        final Deque<Runnable> pendingSaves = new ArrayDeque<>();

        static String key(UUID u, String g) {
            return u + "/" + g;
        }

        @Override
        public CompletableFuture<Optional<byte[]>> load(UUID uuid, String group) {
            loads++;
            CompletableFuture<Optional<byte[]>> f = new CompletableFuture<>();
            Runnable r = () -> {
                if (failLoads) {
                    f.completeExceptionally(new RuntimeException("資料庫斷線（測試）"));
                    return;
                }
                Row row = rows.get(key(uuid, group));
                f.complete(row == null ? Optional.empty() : Optional.of(row.data.clone()));
            };
            if (holdLoads) {
                pendingLoads.add(r);
            } else {
                r.run();
            }
            return f;
        }

        @Override
        public CompletableFuture<Boolean> save(UUID uuid, String group, long revision, byte[] data) {
            saves++;
            CompletableFuture<Boolean> f = new CompletableFuture<>();
            Runnable r = () -> {
                if (failSaves) {
                    f.completeExceptionally(new RuntimeException("資料庫斷線（測試）"));
                    return;
                }
                Row cur = rows.get(key(uuid, group));
                if (cur != null && cur.revision >= revision) {
                    f.complete(false);
                    return;
                }
                rows.put(key(uuid, group), new Row(revision, data.clone()));
                writes++;
                f.complete(true);
            };
            if (holdSaves) {
                pendingSaves.add(r);
            } else {
                r.run();
            }
            return f;
        }

        void releaseLoads() {
            while (!pendingLoads.isEmpty()) {
                pendingLoads.poll().run();
            }
        }

        void releaseSaves() {
            while (!pendingSaves.isEmpty()) {
                pendingSaves.poll().run();
            }
        }

        GroupSnapshot snapshot(UUID u, String g) {
            Row r = rows.get(key(u, g));
            return r == null ? null : SnapshotCodec.decode(r.data);
        }
    }

    // ------------------------------------------------------------------ 玩家

    /** 原版玩家存檔的內容：背包狀態與 PDC。 */
    record PlayerFile(String world, String liveGroup, long revision, Map<String, byte[]> outbox, GroupSnapshot state) {
    }

    final class FakePlayer implements WorldInventoryService.LivePlayer {
        final UUID uuid;
        String world;
        boolean online = true;
        boolean dead;
        String liveGroup;
        long revision;
        final Map<String, byte[]> outbox = new LinkedHashMap<>();
        GroupSnapshot state;
        PlayerFile file;
        int fileSaves;
        int closes;
        /** 下一次套用丟出例外（測試套用失敗）；只影響一次。 */
        boolean failNextApply;

        FakePlayer(UUID uuid, String world, List<String> items) {
            this.uuid = uuid;
            this.world = world;
            List<byte[]> inv = new ArrayList<>();
            for (String i : items) {
                inv.add(item(i));
            }
            while (inv.size() < 41) {
                inv.add(new byte[0]);
            }
            this.state = new GroupSnapshot("live", 0, EnumSet.of(InventoryAspect.INVENTORY, InventoryAspect.HEALTH),
                    inv, null, null, 20.0, null, null);
            saveFile();
        }

        FakePlayer(UUID uuid, PlayerFile f) {
            this.uuid = uuid;
            this.world = f.world();
            this.liveGroup = f.liveGroup();
            this.revision = f.revision();
            this.outbox.putAll(f.outbox());
            this.state = f.state();
            this.file = f;
        }

        void give(String id) {
            List<byte[]> inv = new ArrayList<>(state.inventory());
            int free = -1;
            for (int i = 0; i < inv.size(); i++) {
                if (inv.get(i).length == 0) {
                    free = i;
                    break;
                }
            }
            if (free < 0) {
                inv.add(item(id));
            } else {
                inv.set(free, item(id));
            }
            state = new GroupSnapshot(state.group(), state.revision(), state.aspects(), inv, null, null,
                    state.health(), null, null);
        }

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
            playerThread.add(() -> {
                if (online) {
                    task.run();
                } else {
                    retired.run();
                }
            });
        }

        @Override
        public boolean ready() {
            return online && !dead;
        }

        @Override
        public String worldName() {
            return world;
        }

        @Override
        public String liveGroup() {
            return liveGroup;
        }

        @Override
        public void setLiveGroup(String group) {
            liveGroup = group;
        }

        @Override
        public long lastRevision() {
            return revision;
        }

        @Override
        public void setLastRevision(long r) {
            revision = r;
        }

        @Override
        public Map<String, byte[]> outbox() {
            return new HashMap<>(outbox);
        }

        @Override
        public void putOutbox(String group, byte[] data) {
            outbox.put(group, data);
        }

        @Override
        public void removeOutbox(String group) {
            outbox.remove(group);
        }

        @Override
        public void prepareCapture() {
            closes++;
        }

        @Override
        public GroupSnapshot capture(String group, long rev, Set<InventoryAspect> aspects) {
            return new GroupSnapshot(group, rev, Set.of(InventoryAspect.INVENTORY, InventoryAspect.HEALTH),
                    state.inventory(), null, null, state.health(), null, null);
        }

        @Override
        public void apply(GroupSnapshot s, Set<InventoryAspect> aspects) {
            if (failNextApply) {
                failNextApply = false;
                // 模擬套用到一半：背包已被清掉才失敗
                state = new GroupSnapshot("live", 0, state.aspects(), List.of(), null, null, 1.0, null, null);
                throw new IllegalStateException("套用失敗（測試）");
            }
            List<byte[]> inv = new ArrayList<>();
            if (s != null && s.inventory() != null) {
                inv.addAll(s.inventory());
            }
            while (inv.size() < 41) {
                inv.add(new byte[0]);
            }
            double h = s != null && s.health() != null ? s.health() : 20.0;
            state = new GroupSnapshot("live", 0, state.aspects(), inv, null, null, h, null, null);
        }

        @Override
        public void saveFile() {
            fileSaves++;
            file = new PlayerFile(world, liveGroup, revision, new LinkedHashMap<>(outbox), state);
        }

        /** 當機：回到最後一次寫入的玩家存檔。 */
        FakePlayer crashAndRejoin() {
            online = false;
            return new FakePlayer(uuid, file);
        }
    }

    // ------------------------------------------------------------------ 檢查

    /**
     * 玩家目前實際擁有的物品：身上（目前群組）＋ 其他群組（待寫入副本優先，否則資料庫）。
     */
    List<String> effectiveItems(FakePlayer p, Set<String> groups) {
        List<String> all = new ArrayList<>(ids(p.state));
        for (String g : groups) {
            if (g.equals(p.liveGroup)) {
                continue;
            }
            byte[] pending = p.outbox.get(g);
            GroupSnapshot s = pending != null ? SnapshotCodec.decode(pending) : store.snapshot(p.uuid, g);
            all.addAll(ids(s));
        }
        return all;
    }
}
