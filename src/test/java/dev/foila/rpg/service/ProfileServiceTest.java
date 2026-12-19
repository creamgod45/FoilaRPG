package dev.foila.rpg.service;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.storage.ProfileStore;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * ProfileService 的讀寫順序與 session 規則（以可手動完成的假儲存層重現競態）。
 */
class ProfileServiceTest {

    /** 每次 load/save 都回傳一個由測試手動完成的 future，並模擬資料庫的 revision 保護。 */
    static final class ManualStore implements ProfileStore {
        record Call(String kind, PlayerProfile.Snapshot snapshot, CompletableFuture<?> future) {
        }

        final Deque<Call> pending = new ArrayDeque<>();
        final List<String> started = new ArrayList<>();
        final Map<UUID, PlayerProfile.Snapshot> db = new ConcurrentHashMap<>();

        @Override
        public synchronized CompletableFuture<PlayerProfile.Snapshot> load(UUID uuid, String name) {
            CompletableFuture<PlayerProfile.Snapshot> f = new CompletableFuture<>();
            started.add("load");
            pending.add(new Call("load", new PlayerProfile.Snapshot(uuid, name, null, 1, 0, 0, 0, Map.of(), null), f));
            return f;
        }

        @Override
        public synchronized CompletableFuture<Boolean> save(PlayerProfile.Snapshot s) {
            CompletableFuture<Boolean> f = new CompletableFuture<>();
            started.add("save:" + s.revision());
            pending.add(new Call("save", s, f));
            return f;
        }

        /** 完成最早開始、尚未完成的工作（模擬資料庫處理完一筆）。 */
        @SuppressWarnings("unchecked")
        void completeNext() {
            Call c;
            synchronized (this) {
                c = pending.poll();
            }
            Assertions.assertNotNull(c, "沒有等待中的工作");
            if (c.kind().equals("load")) {
                PlayerProfile.Snapshot stored = db.get(c.snapshot().uuid());
                ((CompletableFuture<PlayerProfile.Snapshot>) c.future())
                        .complete(stored != null ? stored : c.snapshot());
            } else {
                PlayerProfile.Snapshot s = c.snapshot();
                PlayerProfile.Snapshot current = db.get(s.uuid());
                boolean apply = current == null || current.revision() < s.revision();
                if (apply) {
                    db.put(s.uuid(), s);
                }
                ((CompletableFuture<Boolean>) c.future()).complete(apply);
            }
        }

        synchronized int pendingCount() {
            return pending.size();
        }
    }

    private ManualStore store;
    private ProfileService service;
    private final UUID uuid = UUID.randomUUID();

    private static YamlConfiguration resource(String name) throws Exception {
        try (var in = ProfileServiceTest.class.getClassLoader().getResourceAsStream(name)) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        Settings settings = Settings.load(resource("config.yml"), Map.of("FOILA_DB_PASSWORD", "test-only"));
        RpgClass.Registry classes = new RpgClass.Registry(settings.classes());
        SkillTree skills = Settings.loadSkills(resource("skills.yml"),
                classes.all().stream().map(RpgClass::id).collect(Collectors.toSet()));
        store = new ManualStore();
        service = new ProfileService(null, Logger.getLogger("test"), store, settings, classes, skills,
                new AttributeApplier(null));
    }

    @Test
    void loadThatFinishesAfterQuitIsDiscarded() {
        CompletableFuture<Optional<PlayerProfile>> loaded = service.load(uuid, "Alice");
        service.unload(uuid);           // 讀檔還沒完成就離線
        store.completeNext();           // 讀檔這時才完成
        Assertions.assertTrue(loaded.join().isEmpty(), "離線後才完成的讀檔應丟棄");
        Assertions.assertTrue(service.get(uuid).isEmpty());
        Assertions.assertTrue(service.derived(uuid).isEmpty());
        service.saveAll();
        Assertions.assertEquals(List.of("load"), store.started, "丟棄的資料不可被定時存檔寫回");
    }

    @Test
    void staleLoadFromPreviousLoginIsDiscardedAfterRejoin() {
        CompletableFuture<Optional<PlayerProfile>> first = service.load(uuid, "Alice");
        service.unload(uuid);
        CompletableFuture<Optional<PlayerProfile>> second = service.load(uuid, "Alice");
        store.completeNext();  // 第一次登入的讀檔
        Assertions.assertTrue(first.join().isEmpty());
        store.completeNext();  // 第二次登入的讀檔
        Assertions.assertTrue(second.join().isPresent());
        Assertions.assertSame(second.join().get(), service.get(uuid).orElseThrow());
    }

    @Test
    void rejoinLoadWaitsForPreviousQuitSave() {
        service.load(uuid, "Alice");
        store.completeNext();
        PlayerProfile p = service.get(uuid).orElseThrow();
        p.addXp(100, new dev.foila.rpg.core.LevelCurve(60, 50, 12), 60, 1, 3);
        long rev = p.revision();

        service.unload(uuid);                                   // 排入離線存檔（尚未完成）
        CompletableFuture<Optional<PlayerProfile>> rejoin = service.load(uuid, "Alice");
        Assertions.assertEquals(List.of("load", "save:" + rev), store.started,
                "重新登入的讀檔不可在上一次存檔完成前開始");

        store.completeNext();                                   // 存檔寫入
        Assertions.assertEquals(List.of("load", "save:" + rev, "load"), store.started);
        store.completeNext();                                   // 讀檔讀到剛寫入的資料
        PlayerProfile reloaded = rejoin.join().orElseThrow();
        Assertions.assertEquals(100L, reloaded.snapshot().xp(), "重新登入應讀到最新進度，不可回檔");
        Assertions.assertEquals(rev, reloaded.revision());
    }

    @Test
    void autosaveAndQuitSaveAreWrittenInOrder() {
        service.load(uuid, "Alice");
        store.completeNext();
        PlayerProfile p = service.get(uuid).orElseThrow();
        var curve = new dev.foila.rpg.core.LevelCurve(60, 50, 12);

        p.addXp(10, curve, 60, 1, 3);
        service.saveAll();                         // 定時存檔（較舊快照）
        p.addXp(20, curve, 60, 1, 3);
        service.unload(uuid);                      // 離線存檔（較新快照）

        Assertions.assertEquals(1, store.pendingCount(), "第二次存檔必須等第一次完成才開始");
        store.completeNext();
        store.completeNext();
        Assertions.assertEquals(30L, store.db.get(uuid).xp());
        Assertions.assertEquals(p.revision(), store.db.get(uuid).revision());
    }

    @Test
    void revisionIncreasesOnEveryChangeAndNotOnNoOps() {
        PlayerProfile p = new PlayerProfile(UUID.randomUUID(), "a");
        long r0 = p.revision();
        var curve = new dev.foila.rpg.core.LevelCurve(60, 50, 12);
        p.addXp(0, curve, 60, 1, 3);
        Assertions.assertEquals(r0, p.revision(), "沒有變更不應遞增");
        p.updateName("a");
        Assertions.assertEquals(r0, p.revision());
        p.addXp(5, curve, 60, 1, 3);
        long r1 = p.revision();
        Assertions.assertTrue(r1 > r0);
        p.updateName("b");
        Assertions.assertTrue(p.revision() > r1);
        Assertions.assertEquals(p.revision(), p.snapshot().revision());
    }

    @Test
    void renamedPlayerIsSavedWithNewName() {
        store.db.put(uuid, new PlayerProfile.Snapshot(uuid, "OldName", null, 1, 0, 0, 0, Map.of(), null, 7));
        service.load(uuid, "NewName");
        store.completeNext();
        service.unload(uuid);
        store.completeNext();
        Assertions.assertEquals("NewName", store.db.get(uuid).name());
        Assertions.assertEquals(8L, store.db.get(uuid).revision());
    }

    @Test
    void flushWaitsForSavesOfPlayersWhoAlreadyLeft() {
        service.load(uuid, "Alice");
        store.completeNext();
        service.get(uuid).orElseThrow().addXp(1, new dev.foila.rpg.core.LevelCurve(60, 50, 12), 60, 1, 3);
        service.unload(uuid);
        CompletableFuture<Void> flushed = service.flush();
        Assertions.assertFalse(flushed.isDone(), "已離線玩家的存檔還沒寫完");
        store.completeNext();
        Assertions.assertTrue(flushed.isDone());
        Assertions.assertEquals(0, service.pendingIo());
    }
}
