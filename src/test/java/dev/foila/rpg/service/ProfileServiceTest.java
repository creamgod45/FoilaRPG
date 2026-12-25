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
        record Call(String kind, String group, PlayerProfile.Snapshot snapshot, CompletableFuture<?> future) {
        }

        final Deque<Call> pending = new ArrayDeque<>();
        final List<String> started = new ArrayList<>();
        /** 預設進度群組（rpg）的資料，以 uuid 為鍵（沿用原本的測試寫法）。 */
        final Map<UUID, PlayerProfile.Snapshot> db = new ConcurrentHashMap<>();
        /** 其他進度群組的資料，以 uuid + ":" + 群組為鍵。 */
        final Map<String, PlayerProfile.Snapshot> others = new ConcurrentHashMap<>();

        PlayerProfile.Snapshot stored(UUID uuid, String group) {
            return ProfileStore.DEFAULT_GROUP.equals(group) ? db.get(uuid) : others.get(uuid + ":" + group);
        }

        @Override
        public synchronized CompletableFuture<Map<String, PlayerProfile.Snapshot>> loadAll(UUID uuid, String name) {
            CompletableFuture<Map<String, PlayerProfile.Snapshot>> f = new CompletableFuture<>();
            started.add("load");
            pending.add(new Call("load", null, new PlayerProfile.Snapshot(uuid, name, null, 1, 0, 0, 0, Map.of(), null), f));
            return f;
        }

        @Override
        public synchronized CompletableFuture<Boolean> save(String group, PlayerProfile.Snapshot s) {
            CompletableFuture<Boolean> f = new CompletableFuture<>();
            started.add(ProfileStore.DEFAULT_GROUP.equals(group) ? "save:" + s.revision() : "save:" + group + ":" + s.revision());
            pending.add(new Call("save", group, s, f));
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
                UUID id = c.snapshot().uuid();
                Map<String, PlayerProfile.Snapshot> all = new java.util.LinkedHashMap<>();
                if (db.containsKey(id)) {
                    all.put(ProfileStore.DEFAULT_GROUP, db.get(id));
                }
                others.forEach((k, v) -> {
                    if (k.startsWith(id + ":")) {
                        all.put(k.substring(k.indexOf(':') + 1), v);
                    }
                });
                ((CompletableFuture<Map<String, PlayerProfile.Snapshot>>) c.future()).complete(all);
            } else {
                PlayerProfile.Snapshot s = c.snapshot();
                PlayerProfile.Snapshot current = stored(s.uuid(), c.group());
                boolean apply = current == null || current.revision() < s.revision();
                if (apply) {
                    if (ProfileStore.DEFAULT_GROUP.equals(c.group())) {
                        db.put(s.uuid(), s);
                    } else {
                        others.put(s.uuid() + ":" + c.group(), s);
                    }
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

    @Test
    void eachProgressionGroupKeepsItsOwnLevelAndAttributes() {
        String[] where = {"rpg"};
        service.setProgressionGroup(id -> where[0]);
        var curve = new dev.foila.rpg.core.LevelCurve(60, 50, 12);
        service.load(uuid, "Alice");
        store.completeNext();
        PlayerProfile rpg = service.get(uuid).orElseThrow();
        rpg.addXp(500, curve, 60, 1, 3);
        rpg.spendAttributePoints(dev.foila.rpg.core.PrimaryAttribute.INT, 2);
        int rpgLevel = rpg.level();
        Assertions.assertTrue(rpgLevel > 1);

        // 進城：換成城市的那份，從 1 級開始，RPG 的進度不受影響
        where[0] = "city";
        Assertions.assertTrue(service.activate(uuid, "city"));
        Assertions.assertFalse(service.activate(uuid, "city"), "同一個群組不用再換");
        PlayerProfile city = service.get(uuid).orElseThrow();
        Assertions.assertNotSame(rpg, city);
        Assertions.assertEquals(1, city.level());
        Assertions.assertEquals(0, city.attributePoints());
        Assertions.assertEquals(Optional.of("city"), service.activeGroup(uuid));
        city.addXp(100, curve, 60, 1, 3);
        Assertions.assertEquals(3, city.spendAttributePoints(dev.foila.rpg.core.PrimaryAttribute.STR, 5),
                "屬性點不夠時只加剩下的");
        Assertions.assertEquals(rpgLevel, service.snapshotOf(uuid, "rpg").orElseThrow().level());

        // 離線：兩份都寫入，依序
        service.unload(uuid);
        store.completeNext();
        store.completeNext();
        Assertions.assertEquals(rpgLevel, store.db.get(uuid).level());
        Assertions.assertEquals(2, store.db.get(uuid).allocated().get(dev.foila.rpg.core.PrimaryAttribute.INT));
        Assertions.assertEquals(3, store.stored(uuid, "city").allocated().get(dev.foila.rpg.core.PrimaryAttribute.STR));
        Assertions.assertTrue(store.stored(uuid, "city").level() > 1);

        // 在城市重新登入：生效的是城市那份，RPG 那份也載入了
        service.load(uuid, "Alice");
        store.completeNext();
        Assertions.assertEquals(Optional.of("city"), service.activeGroup(uuid));
        Assertions.assertEquals(3, service.get(uuid).orElseThrow().snapshot().allocated()
                .get(dev.foila.rpg.core.PrimaryAttribute.STR));
        Assertions.assertTrue(service.activate(uuid, "rpg"));
        Assertions.assertEquals(rpgLevel, service.get(uuid).orElseThrow().level());
    }

    @Test
    void untouchedNewGroupIsNotWritten() {
        service.setProgressionGroup(id -> "city");
        service.load(uuid, "Alice");
        store.completeNext();
        Assertions.assertEquals(1, service.get(uuid).orElseThrow().level());
        service.unload(uuid);
        Assertions.assertEquals(List.of("load"), store.started, "沒變動過的新群組不寫入資料庫");
    }
}
