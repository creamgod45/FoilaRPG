package dev.foila.rpg.inventory;

import dev.foila.rpg.storage.KeyedSequencer;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 依世界群組切換玩家的背包、裝備與其他狀態。
 *
 * <h2>資料放在哪裡</h2>
 * <ul>
 *   <li><b>玩家身上（原版存檔）</b>：目前所在群組的狀態，就是玩家現在的背包。玩家資料標記（PDC）記錄
 *       「這份背包屬於哪個群組」，與背包寫在同一個玩家存檔裡，所以兩者一定一致。</li>
 *   <li><b>待寫入副本（也在 PDC）</b>：剛離開的群組的快照，寫進資料庫成功後才移除。</li>
 *   <li><b>資料庫</b>：其他群組的快照（{@code foila_world_inventory}）。目前所在群組在資料庫裡的那一列
 *       可能是舊的，永遠不會被讀來套用；離開該群組時會被新快照覆蓋。</li>
 * </ul>
 * 任一時刻，玩家的物品只存在於「身上（目前群組）」「待寫入副本（剛離開的群組）」「資料庫（其他群組）」，
 * 同一個群組不會同時被套用兩份，所以不會複製；快照寫進資料庫前都留在玩家存檔裡，所以不會遺失。
 *
 * <h2>切換流程（從群組 A 到 B）</h2>
 * <ol>
 *   <li>在資料庫執行緒讀取 B 的快照（同一玩家的讀寫依序執行）。這段時間玩家照常遊玩，身上仍是 A。</li>
 *   <li>回到玩家自己的執行緒，<b>在同一個 tick 內</b>：重新確認玩家仍在 B、身上仍是 A；關閉開著的介面；
 *       擷取 A → 放進待寫入副本；套用 B（待寫入副本裡若有 B，以它為準，因為它比資料庫新）；標記為 B；
 *       立即寫入玩家存檔。中間沒有讓玩家操作的空檔，不需要鎖背包。</li>
 *   <li>在資料庫執行緒寫入 A 的快照；成功後回到玩家執行緒移除 A 的待寫入副本（版本相同才移除）。</li>
 * </ol>
 * 伺服器在任何一步當機：玩家存檔是「切換前」或「切換後」的完整狀態，待寫入副本在下次登入時補寫，
 * 補寫以 revision 保護，重複寫入沒有副作用。
 *
 * <h2>重複觸發</h2>
 * 同一玩家同時只有一個切換在進行；進行中再收到觸發（換世界、重生、登入、定時檢查）只會記下「做完再檢查一次」。
 */
public final class WorldInventoryService {

    /** 玩家端的操作（正式實作為 {@link PaperLivePlayer}）。除了 {@link #uuid()} 與排程，其他方法都只能在玩家自己的執行緒呼叫。 */
    public interface LivePlayer {
        UUID uuid();

        String name();

        /**
         * 在玩家自己的執行緒執行 {@code task}；玩家已離線或實體已失效時改呼叫 {@code retired}。
         * 兩者恰好會有一個被呼叫一次。
         */
        void runOnPlayerThread(Runnable task, Runnable retired);

        /** 過幾 tick 後在玩家自己的執行緒上執行。預設不做（測試用的假玩家不需要延遲重試）。 */
        default void runOnPlayerThreadLater(Runnable task, Runnable retired, long ticks) {
        }

        /** 玩家可以切換（有效且沒有死亡）。 */
        boolean ready();

        String worldName();

        /** 身上這份狀態屬於哪個群組；從未標記過時為 null。 */
        String liveGroup();

        void setLiveGroup(String group);

        long lastRevision();

        void setLastRevision(long revision);

        /** 待寫入副本：群組 → {@link SnapshotCodec} 資料。 */
        Map<String, byte[]> outbox();

        void putOutbox(String group, byte[] data);

        void removeOutbox(String group);

        /** 擷取前的準備（關閉開著的介面，讓游標與合成格的物品回到背包）。 */
        void prepareCapture();

        GroupSnapshot capture(String group, long revision, Set<InventoryAspect> aspects);

        /** 套用快照中的項目；{@code snapshot} 為 null 或缺少某項時，該項重設為初始狀態（第一次進入該群組）。 */
        void apply(GroupSnapshot snapshot, Set<InventoryAspect> aspects);

        /** 立即寫入玩家存檔。 */
        void saveFile();
    }

    private static final class Flight {
        LivePlayer player;
        boolean rerun;

        Flight(LivePlayer player) {
            this.player = player;
        }
    }

    private final WorldInventorySettings settings;
    private final WorldInventoryStore store;
    private final Logger log;
    private final LongSupplier clock;
    private final KeyedSequencer<UUID> io = new KeyedSequencer<>();
    private final Map<UUID, Flight> flights = new ConcurrentHashMap<>();
    /** 正在寫入資料庫的待寫入副本（uuid:group:revision），避免定時檢查重複排入。 */
    private final Set<String> flushing = ConcurrentHashMap.newKeySet();

    public WorldInventoryService(WorldInventorySettings settings, WorldInventoryStore store, Logger log,
                                 LongSupplier clock) {
        this.settings = settings;
        this.store = store;
        this.log = log;
        this.clock = clock;
    }

    public WorldInventorySettings settings() {
        return settings;
    }

    /** 登入：補寫上次沒寫完的待寫入副本，再檢查所在群組。 */
    public void onJoin(LivePlayer p) {
        if (!settings.enabled()) {
            return;
        }
        p.runOnPlayerThread(() -> flushOutbox(p), () -> {
        });
        sync(p);
    }

    /** 定時檢查：補寫待寫入副本並檢查所在群組（不相符時才會切換）。 */
    public void check(LivePlayer p) {
        if (!settings.enabled()) {
            return;
        }
        p.runOnPlayerThread(() -> flushOutbox(p), () -> {
        });
        sync(p);
    }

    /** 要求檢查玩家所在群組，必要時切換。可從任何執行緒呼叫，重複呼叫會合併。 */
    public void sync(LivePlayer p) {
        if (!settings.enabled()) {
            return;
        }
        boolean[] start = new boolean[1];
        Flight[] mine = new Flight[1];
        flights.compute(p.uuid(), (k, f) -> {
            if (f == null) {
                f = new Flight(p);
                start[0] = true;
            } else {
                f.player = p;
                f.rerun = true;
            }
            mine[0] = f;
            return f;
        });
        if (start[0]) {
            run(mine[0]);
        }
    }

    /** 進行中的切換數（測試與除錯用）。 */
    public int inFlight() {
        return flights.size();
    }

    /** 等待目前排入的資料庫讀寫完成（關閉時使用）。 */
    public CompletableFuture<Void> drain() {
        return io.drain();
    }

    private void run(Flight f) {
        LivePlayer p = f.player;
        p.runOnPlayerThread(() -> {
            try {
                begin(f, p);
            } catch (RuntimeException ex) {
                log.log(Level.SEVERE, "背包群組檢查失敗（" + p.name() + "）", ex);
                finish(f, p);
            }
        }, () -> finish(f, p));
    }

    /** 結束這次切換；期間有新的觸發就再跑一次（用最新的玩家物件）。 */
    private void finish(Flight f, LivePlayer p) {
        boolean[] again = new boolean[1];
        flights.compute(p.uuid(), (k, cur) -> {
            if (cur != f) {
                return cur;
            }
            if (f.rerun) {
                f.rerun = false;
                again[0] = true;
                return f;
            }
            return null;
        });
        if (again[0]) {
            run(f);
        }
    }

    /** 在玩家執行緒：決定要不要切換，需要時排入讀取目標群組。 */
    private void begin(Flight f, LivePlayer p) {
        if (!p.ready()) {
            finish(f, p);
            // 死亡中或剛換世界還沒放進世界：重生事件通常會再觸發，但有些傳送（例如死亡後馬上 /back）
            // 會在事件之間錯過，所以 2 秒後自己再檢查一次；玩家離線時排程會被取消。
            p.runOnPlayerThreadLater(() -> sync(p), () -> {
            }, 40L);
            return;
        }
        String target = settings.groupOf(p.worldName());
        String live = p.liveGroup();
        if (live == null) {
            // 第一次啟用：身上這份就當作目前群組的
            p.setLiveGroup(target);
            log.info("玩家 " + p.name() + " 的背包標記為群組 " + target + "（第一次啟用）");
            finish(f, p);
            return;
        }
        if (live.equals(target)) {
            finish(f, p);
            return;
        }
        if (p.outbox().containsKey(target)) {
            complete(f, p, target, live, Optional.empty());
            return;
        }
        UUID uuid = p.uuid();
        io.submit(uuid, () -> store.load(uuid, target)).whenComplete((data, error) -> {
            if (error != null) {
                log.log(Level.SEVERE, "讀取 " + p.name() + " 在群組 " + target + " 的背包失敗，維持原狀，稍後再試", error);
                finish(f, p);
                return;
            }
            p.runOnPlayerThread(() -> {
                try {
                    complete(f, p, target, live, data);
                } catch (RuntimeException ex) {
                    log.log(Level.SEVERE, "切換 " + p.name() + " 的背包失敗", ex);
                    finish(f, p);
                }
            }, () -> finish(f, p));
        });
    }

    /** 在玩家執行緒、同一個 tick 內完成擷取與套用。 */
    private void complete(Flight f, LivePlayer p, String target, String expectedLive, Optional<byte[]> loaded) {
        if (!p.ready() || !target.equals(settings.groupOf(p.worldName()))
                || !Objects.equals(expectedLive, p.liveGroup())) {
            // 讀取期間又換了世界、死亡或狀態改變：從頭再檢查一次（死亡時 begin 會直接結束，等重生再觸發）
            run(f);
            return;
        }
        GroupSnapshot incoming;
        byte[] pending = p.outbox().get(target);
        if (pending != null) {
            incoming = SnapshotCodec.decode(pending); // 待寫入副本比資料庫新
        } else if (loaded.isPresent()) {
            incoming = SnapshotCodec.decode(loaded.get());
        } else {
            incoming = null; // 第一次進入這個群組
        }

        Set<InventoryAspect> aspects = settings.separate();
        long revision = Math.max(p.lastRevision() + 1, clock.getAsLong());
        p.prepareCapture();
        GroupSnapshot leaving = p.capture(expectedLive, revision, aspects);
        byte[] leavingData = SnapshotCodec.encode(leaving);
        p.putOutbox(expectedLive, leavingData);
        try {
            p.apply(incoming, aspects);
        } catch (RuntimeException ex) {
            // 套用到一半失敗：把離開的那份放回去，維持在原群組
            try {
                p.apply(leaving, aspects);
                p.removeOutbox(expectedLive);
            } catch (RuntimeException again) {
                ex.addSuppressed(again);
            }
            throw ex;
        }
        p.setLiveGroup(target);
        p.removeOutbox(target);
        p.setLastRevision(revision);
        if (settings.savePlayerFileAfterSwitch()) {
            try {
                p.saveFile();
            } catch (RuntimeException ex) {
                log.log(Level.WARNING, "切換後寫入 " + p.name() + " 的玩家存檔失敗（會在原版自動存檔時寫入）", ex);
            }
        }
        log.fine(p.name() + " 的背包：" + expectedLive + " → " + target + "（revision " + revision + "）");
        flush(p, expectedLive, revision, leavingData);
        finish(f, p);
    }

    /** 在玩家執行緒：把所有待寫入副本排入資料庫寫入。 */
    private void flushOutbox(LivePlayer p) {
        for (Map.Entry<String, byte[]> e : p.outbox().entrySet()) {
            long revision;
            try {
                revision = SnapshotCodec.peekRevision(e.getValue());
            } catch (IllegalArgumentException ex) {
                log.log(Level.SEVERE, p.name() + " 的群組 " + e.getKey() + " 待寫入副本已損壞，保留不動", ex);
                continue;
            }
            flush(p, e.getKey(), revision, e.getValue());
        }
    }

    private void flush(LivePlayer p, String group, long revision, byte[] data) {
        UUID uuid = p.uuid();
        String key = uuid + ":" + group + ":" + revision;
        if (!flushing.add(key)) {
            return;
        }
        io.submit(uuid, () -> store.save(uuid, group, revision, data)).whenComplete((written, error) -> {
            flushing.remove(key);
            if (error != null) {
                log.log(Level.WARNING, "寫入 " + p.name() + " 在群組 " + group
                        + " 的背包失敗；副本留在玩家存檔中，稍後重試", error);
                return;
            }
            p.runOnPlayerThread(() -> {
                byte[] cur = p.outbox().get(group);
                if (cur != null && SnapshotCodec.peekRevision(cur) == revision) {
                    p.removeOutbox(group);
                }
            }, () -> {
                // 已離線：副本仍在玩家存檔中，下次登入補寫（相同 revision 會被略過）
            });
        });
    }
}
