package dev.foila.rpg.bag;

import dev.foila.rpg.inventory.GroupSnapshot;
import dev.foila.rpg.inventory.InventoryAspect;
import dev.foila.rpg.inventory.SnapshotCodec;
import dev.foila.rpg.inventory.WorldInventorySettings;
import dev.foila.rpg.storage.KeyedSequencer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 提袋（小背包）：提袋是一個帶編號的物品，內容只存在資料庫（{@code foila_bag}），不寫在物品上。
 *
 * <h2>防複製</h2>
 * <ul>
 *   <li><b>提袋物品被複製</b>：兩個物品編號相同，打開的是同一份內容，複製物品不會複製內容。</li>
 *   <li><b>同一提袋兩人同時開</b>：打開前在資料庫上鎖（伺服器重開也還在），鎖住時其他人打不開。
 *       同一位玩家同時只能開一個提袋，重複右鍵只算一次。</li>
 *   <li><b>開著時移動提袋</b>：提袋介面開著時，任何牽涉提袋物品的點擊、拖曳都會被擋（不能丟出、
 *       不能放進提袋本身），見 {@code BagListener}。其他提袋只有種類符合 {@code holds-bags}
 *       （預設大背包收小背包，只能一層）才能放進去；放進去的只是編號，內容仍在資料庫、用自己的鎖。</li>
 *   <li><b>當機</b>：打開期間每次變動，下一個 tick 就把提袋內容記在玩家資料標記（PDC，與背包同一個
 *       玩家存檔），每隔 save-ticks 先寫玩家存檔、再寫資料庫；關閉時一定寫一次並解鎖。資料庫永遠不會
 *       比玩家存檔新，當機後登入時用存檔裡的記錄補寫（以 revision 保護，舊資料不會蓋掉新的）再解鎖。</li>
 * </ul>
 */
public final class BagService {

    /** 提袋編號與種類（從物品上讀出）。 */
    public record HeldBag(UUID bagId, String type) {
    }

    /** 玩家端操作（正式實作為 {@link PaperBagViewer}）。排程以外的方法只能在玩家自己的執行緒呼叫。 */
    public interface Viewer {
        UUID uuid();

        String name();

        /** 在玩家執行緒執行；玩家已離線時改呼叫 retired。兩者恰好一個被呼叫一次。 */
        void runOnPlayerThread(Runnable task, Runnable retired);

        /** 在玩家執行緒延後 ticks 執行；玩家已離線時改呼叫 retired。 */
        void runLater(long ticks, Runnable task, Runnable retired);

        /** 主手拿著的提袋。 */
        Optional<HeldBag> heldBag();

        String worldName();

        /** 尚未寫進資料庫的提袋內容記錄：提袋編號 → {@link SnapshotCodec} 資料。 */
        Map<UUID, byte[]> journal();

        void putJournal(UUID bagId, byte[] data);

        void removeJournal(UUID bagId);

        void saveFile();

        /** 打開提袋介面；失敗時回傳 false。 */
        boolean openView(UUID bagId, BagType type, List<byte[]> contents);

        /** 目前開著的若是這個提袋，回傳介面內容；否則 null。 */
        List<byte[]> viewContents(UUID bagId);

        void message(String text);

        /** 內容的文字摘要（操作日誌用，例如「DIAMOND x3, IRON_SWORD x1」）。 */
        String describe(List<byte[]> contents);
    }

    /** 管理員操作日誌。 */
    @FunctionalInterface
    public interface Audit {
        void record(String line);
    }

    enum State { OPENING, OPEN, CLOSED }

    static final class Session {
        final UUID bagId;
        BagType type;
        State state = State.OPENING;
        long revision;
        boolean journalPending;
        boolean savePending;
        /** 管理員以指令打開（不需要拿著提袋，不受世界群組限制，開關都記日誌）。 */
        boolean admin;
        List<byte[]> before = List.of();

        Session(UUID bagId) {
            this.bagId = bagId;
        }
    }

    private final BagSettings settings;
    private final WorldInventorySettings worlds;
    private final BagStore store;
    private final Logger log;
    private final LongSupplier clock;
    /** 同一位玩家的提袋讀寫依序執行（上鎖、寫入、解鎖不會亂序）。 */
    private final KeyedSequencer<UUID> io = new KeyedSequencer<>();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final Audit audit;

    public BagService(BagSettings settings, WorldInventorySettings worlds, BagStore store, Logger log,
                      LongSupplier clock, Audit audit) {
        this.settings = settings;
        this.worlds = worlds;
        this.store = store;
        this.log = log;
        this.clock = clock;
        this.audit = audit;
    }

    public BagSettings settings() {
        return settings;
    }

    /** 開著或正在打開提袋的玩家數（測試與除錯用）。 */
    public int openSessions() {
        return sessions.size();
    }

    /** 目前開著的提袋編號（防複製檢查用）。 */
    public Optional<UUID> openBag(UUID player) {
        Session s = sessions.get(player);
        return s == null ? Optional.empty() : Optional.of(s.bagId);
    }

    public CompletableFuture<Void> drain() {
        return io.drain();
    }

    /** 建立新提袋（資料庫先建立，再發物品）。 */
    public CompletableFuture<Void> create(UUID bagId, String type, UUID creator) {
        return io.submit(creator, () -> store.create(bagId, type, creator));
    }

    /** 登入：把上次沒寫完的提袋內容補寫並解鎖，再解除這位玩家殘留的所有鎖。 */
    public void onJoin(Viewer v) {
        if (!settings.enabled()) {
            return;
        }
        v.runOnPlayerThread(() -> {
            sessions.remove(v.uuid());
            for (Map.Entry<UUID, byte[]> e : v.journal().entrySet()) {
                persist(v, e.getKey(), e.getValue(), true);
            }
            UUID uuid = v.uuid();
            io.submit(uuid, () -> store.releaseAll(uuid)).whenComplete((n, err) -> {
                if (err != null) {
                    log.log(Level.WARNING, "解除 " + v.name() + " 殘留的提袋鎖失敗", err);
                } else if (n != null && n > 0) {
                    log.info("已解除 " + v.name() + " 殘留的 " + n + " 個提袋鎖");
                }
            });
        }, () -> {
        });
    }

    /** 右鍵拿著提袋（玩家執行緒）。回傳 true 表示這次點擊由提袋處理（事件應取消）。 */
    public boolean open(Viewer v) {
        Optional<HeldBag> held = v.heldBag();
        if (held.isEmpty()) {
            return false;
        }
        if (!settings.enabled()) {
            v.message("提袋功能目前沒有開放");
            return true;
        }
        Optional<BagType> declared = settings.type(held.get().type());
        if (declared.isEmpty()) {
            v.message(BagStore.RETIRED.equals(held.get().type()) ? "這個提袋已作廢"
                    : "這個提袋的種類 " + held.get().type() + " 已不存在，請聯絡管理員");
            return true;
        }
        String group = worlds.groupOf(v.worldName());
        if (!declared.get().allowedIn(group)) {
            v.message("這個提袋不能在這個世界打開");
            return true;
        }
        start(v, held.get().bagId(), held.get().type(), false);
        return true;
    }

    /**
     * 管理員打開任何提袋（玩家執行緒）：一樣要取得資料庫鎖，玩家正在用時打不開，
     * 打開期間玩家也打不開，所以不會同時編輯造成複製。打開與關閉的內容都寫進操作日誌。
     */
    public void openAsAdmin(Viewer v, UUID bagId) {
        if (!settings.enabled()) {
            v.message("提袋功能目前沒有開放");
            return;
        }
        start(v, bagId, null, true);
    }

    private void start(Viewer v, UUID bagId, String typeHint, boolean admin) {
        UUID uuid = v.uuid();
        Session s = new Session(bagId);
        s.admin = admin;
        if (sessions.putIfAbsent(uuid, s) != null) {
            if (admin) {
                v.message("你已經開著一個提袋");
            }
            return; // 已經開著或正在打開：重複點擊只算一次
        }
        byte[] journaled = v.journal().get(s.bagId);
        io.submit(uuid, () -> store.acquire(s.bagId, typeHint, uuid)).whenComplete((res, err) -> {
            if (err != null) {
                sessions.remove(uuid, s);
                log.log(Level.WARNING, "打開 " + v.name() + " 的提袋 " + s.bagId + " 失敗", err);
                v.runOnPlayerThread(() -> v.message("提袋讀取失敗，請稍後再試"), () -> {
                });
                return;
            }
            if (!res.granted()) {
                sessions.remove(uuid, s);
                String why = res.type() == null ? "沒有這個提袋"
                        : admin ? "這個提袋正在被使用中（" + res.lockedBy() + "），請等他關閉或用 unlock"
                        : "這個提袋正在被使用中";
                v.runOnPlayerThread(() -> v.message(why), () -> {
                });
                return;
            }
            // 拿到鎖了：之後任何失敗都要解鎖（或交給登入時的補寫）
            v.runOnPlayerThread(() -> {
                try {
                    finishOpen(v, s, res, journaled);
                } catch (RuntimeException ex) {
                    log.log(Level.SEVERE, "打開提袋失敗（" + v.name() + "）", ex);
                    abort(v, s, "提袋打開失敗");
                }
            }, () -> sessions.remove(uuid, s)); // 已離線：鎖留著，重新登入時解除
        });
    }

    private void finishOpen(Viewer v, Session s, BagStore.Acquired res, byte[] journaled) {
        if (sessions.get(v.uuid()) != s) {
            abort(v, s, null);
            return;
        }
        Optional<HeldBag> now = v.heldBag();
        if (!s.admin && (now.isEmpty() || !now.get().bagId().equals(s.bagId))) {
            abort(v, s, null); // 讀取期間換了手上的物品
            return;
        }
        Optional<BagType> type = settings.type(res.type());
        if (type.isEmpty()) {
            abort(v, s, BagStore.RETIRED.equals(res.type()) ? "這個提袋已作廢（管理員已補發新的提袋）"
                    : "這個提袋的種類 " + res.type() + " 已不存在，請聯絡管理員");
            return;
        }
        if (!s.admin && !type.get().allowedIn(worlds.groupOf(v.worldName()))) {
            abort(v, s, "這個提袋不能在這個世界打開");
            return;
        }
        long revision = res.revision();
        List<byte[]> contents = List.of();
        if (res.data().isPresent()) {
            contents = SnapshotCodec.decode(res.data().get()).inventory();
        }
        if (journaled != null && SnapshotCodec.peekRevision(journaled) > revision) {
            GroupSnapshot j = SnapshotCodec.decode(journaled); // 玩家存檔裡比資料庫新的內容
            contents = j.inventory();
            revision = j.revision();
        }
        List<byte[]> padded = new ArrayList<>(contents == null ? List.of() : contents);
        for (int i = type.get().size(); i < padded.size(); i++) {
            if (padded.get(i).length > 0) {
                abort(v, s, "這個提袋的內容超過目前設定的容量，請聯絡管理員");
                return;
            }
        }
        while (padded.size() > type.get().size()) {
            padded.remove(padded.size() - 1);
        }
        while (padded.size() < type.get().size()) {
            padded.add(new byte[0]);
        }
        s.type = type.get();
        s.revision = revision;
        s.state = State.OPEN;
        s.before = List.copyOf(padded);
        if (!v.openView(s.bagId, type.get(), padded)) {
            s.state = State.CLOSED;
            abort(v, s, "提袋打開失敗");
            return;
        }
        if (s.admin) {
            audit.record("管理員 " + v.name() + " 打開提袋 " + s.bagId + "（" + type.get().id() + "）："
                    + v.describe(padded));
        }
    }

    /** 放棄這次打開（玩家執行緒）：有未寫完的記錄就補寫並解鎖，否則直接解鎖。 */
    private void abort(Viewer v, Session s, String message) {
        sessions.remove(v.uuid(), s);
        if (message != null) {
            v.message(message);
        }
        byte[] journaled = v.journal().get(s.bagId);
        if (journaled != null) {
            persist(v, s.bagId, journaled, true);
            return;
        }
        UUID uuid = v.uuid();
        io.submit(uuid, () -> store.release(s.bagId, uuid)).exceptionally(ex -> {
            log.log(Level.WARNING, "解鎖提袋 " + s.bagId + " 失敗（下次登入時解除）", ex);
            return null;
        });
    }

    /** 提袋介面內容有變動（玩家執行緒，在點擊事件中呼叫）：下一個 tick 記錄，之後定時寫入。 */
    public void changed(Viewer v) {
        Session s = sessions.get(v.uuid());
        if (s == null || s.state != State.OPEN || s.journalPending) {
            return;
        }
        s.journalPending = true;
        v.runLater(1, () -> {
            s.journalPending = false;
            if (s.state != State.OPEN) {
                return;
            }
            List<byte[]> contents = v.viewContents(s.bagId);
            if (contents == null) {
                return; // 介面已關閉，由關閉事件處理
            }
            writeJournal(v, s, contents);
            if (!s.savePending) {
                s.savePending = true;
                v.runLater(settings.saveTicks(), () -> {
                    s.savePending = false;
                    if (s.state == State.OPEN) {
                        byte[] data = v.journal().get(s.bagId);
                        if (data != null) {
                            persist(v, s.bagId, data, false);
                        }
                    }
                }, () -> {
                });
            }
        }, () -> {
        });
    }

    /** 提袋介面關閉（玩家執行緒；含離線、死亡造成的關閉）：寫入最後內容並解鎖。 */
    public void close(Viewer v, UUID bagId, List<byte[]> contents) {
        Session s = sessions.get(v.uuid());
        if (s == null || !s.bagId.equals(bagId) || s.state != State.OPEN) {
            return;
        }
        sessions.remove(v.uuid(), s);
        s.state = State.CLOSED;
        byte[] data = writeJournal(v, s, contents);
        persist(v, s.bagId, data, true);
        if (s.admin) {
            audit.record("管理員 " + v.name() + " 關閉提袋 " + s.bagId + "：打開時 " + v.describe(s.before)
                    + "；關閉時 " + v.describe(contents));
        }
    }

    private byte[] writeJournal(Viewer v, Session s, List<byte[]> contents) {
        long revision = Math.max(s.revision + 1, clock.getAsLong());
        s.revision = revision;
        byte[] data = SnapshotCodec.encode(new GroupSnapshot(s.type.id(), revision, Set.of(InventoryAspect.INVENTORY),
                contents, null, null, null, null, null));
        v.putJournal(s.bagId, data);
        return data;
    }

    /** 先寫玩家存檔再寫資料庫（資料庫永遠不比玩家存檔新）；release 時寫完解鎖並移除記錄。 */
    private void persist(Viewer v, UUID bagId, byte[] data, boolean release) {
        long revision = SnapshotCodec.peekRevision(data);
        try {
            v.saveFile();
        } catch (RuntimeException ex) {
            // 寫不了玩家存檔就不寫資料庫，留待之後（關閉時的離線存檔會帶著記錄）
            log.log(Level.WARNING, "寫入 " + v.name() + " 的玩家存檔失敗，提袋 " + bagId + " 暫不寫入資料庫", ex);
            return;
        }
        UUID uuid = v.uuid();
        io.submit(uuid, () -> store.save(bagId, revision, data, uuid, release)).whenComplete((written, err) -> {
            if (err != null) {
                log.log(Level.WARNING, "寫入提袋 " + bagId + " 失敗；內容留在 " + v.name()
                        + " 的玩家存檔中，提袋保持上鎖，下次登入時補寫", err);
                return;
            }
            if (!written) {
                log.fine("提袋 " + bagId + " 的 revision " + revision + " 不比資料庫新，略過寫入");
            }
            if (release) {
                v.runOnPlayerThread(() -> {
                    byte[] cur = v.journal().get(bagId);
                    if (cur != null && SnapshotCodec.peekRevision(cur) == revision) {
                        v.removeJournal(bagId);
                    }
                }, () -> {
                });
            }
        });
    }
}
