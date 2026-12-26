package dev.foila.rpg.service;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.LevelCurve;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.storage.KeyedSequencer;
import dev.foila.rpg.storage.ProfileStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 線上玩家的 RPG 狀態快取與存取入口。
 *
 * <p>快取用 {@link ConcurrentHashMap}，任何區域執行緒都能安全讀寫。
 * 推算結果也快取在 {@code derivedCache}，戰鬥事件直接讀取，不必每次重算。
 * 實體屬性的套用一律透過玩家自己的 EntityScheduler 執行。
 *
 * <p>資料一致性：
 * <ul>
 *   <li>同一玩家的讀檔與存檔經 {@link KeyedSequencer} 依提交順序執行，不會平行或亂序。
 *       重新登入時的讀檔一定排在上一次離線存檔之後。</li>
 *   <li>每次登入取得一個 session 編號；讀檔完成時若玩家已離線（或已有更新的登入），結果直接丟掉，
 *       不會進入快取。session 的檢查與快取寫入在同一個原子操作內完成。</li>
 *   <li>存檔帶 revision，資料庫只接受比現有資料新的快照（見 {@code ProfileRepository}）。</li>
 * </ul>
 */
public final class ProfileService {

    private final Plugin plugin;
    private final ProfileStore repo;
    private final Logger log;
    private final Settings settings;
    private final RpgClass.Registry classes;
    private final SkillTree skills;
    private final Formulas formulas;
    private final LevelCurve curve;
    private final AttributeApplier applier;
    /** 線上玩家的資料：每個進度群組一份，加上目前生效的是哪一份。 */
    private final Map<UUID, Records> cache = new ConcurrentHashMap<>();
    private final Map<UUID, StatCalculator.Result> derivedCache = new ConcurrentHashMap<>();
    /** 線上玩家目前的登入編號；不在表中表示離線。快取寫入與移除都在此表的 compute 內進行。 */
    private final Map<UUID, Long> sessions = new ConcurrentHashMap<>();
    private final AtomicLong sessionCounter = new AtomicLong();
    private final KeyedSequencer<UUID> sequencer = new KeyedSequencer<>();
    /** 技能以外的屬性修飾來源（裝備、暫時增益），由技能與裝備服務啟用後設定。 */
    private volatile java.util.function.Function<UUID, java.util.List<dev.foila.rpg.core.StatModifier>> extraModifiers =
            id -> java.util.List.of();
    /** 玩家目前世界模式的屬性規則（城市不帶職業與技能）；沒有設定時全部生效。 */
    private volatile java.util.function.Function<UUID, dev.foila.rpg.core.ModeProfile> modeProfile =
            id -> dev.foila.rpg.core.ModeProfile.FULL;
    /** 玩家目前所在的進度群組（任何執行緒都會呼叫）；沒有設定時全部算在 {@link ProfileStore#DEFAULT_GROUP}。 */
    private volatile java.util.function.Function<UUID, String> progressionGroup = id -> ProfileStore.DEFAULT_GROUP;
    /** 屬性重算後的通知（例如更新法力上限）。 */
    private volatile java.util.function.BiConsumer<UUID, StatCalculator.Result> onRecompute = (id, r) -> { };

    public ProfileService(Plugin plugin, Logger log, ProfileStore repo, Settings settings,
                          RpgClass.Registry classes, SkillTree skills, AttributeApplier applier) {
        this.plugin = plugin;
        this.log = log;
        this.repo = repo;
        this.settings = settings;
        this.classes = classes;
        this.skills = skills;
        this.formulas = settings.formulas();
        this.applier = applier;
        this.curve = new LevelCurve(settings.levelCap(), settings.xpBaseStep(), settings.xpPerLevelStep());
    }

    /** 設定技能以外的屬性修飾來源（裝備、增益）。 */
    public void setExtraModifiers(java.util.function.Function<UUID, java.util.List<dev.foila.rpg.core.StatModifier>> f) {
        this.extraModifiers = f == null ? id -> java.util.List.of() : f;
    }

    /** 設定世界模式的屬性規則來源（任何執行緒都會呼叫）。 */
    public void setModeProfile(java.util.function.Function<UUID, dev.foila.rpg.core.ModeProfile> f) {
        this.modeProfile = f == null ? id -> dev.foila.rpg.core.ModeProfile.FULL : f;
    }

    /** 玩家目前所在模式的屬性規則。 */
    public dev.foila.rpg.core.ModeProfile modeProfile(UUID uuid) {
        dev.foila.rpg.core.ModeProfile m = modeProfile.apply(uuid);
        return m == null ? dev.foila.rpg.core.ModeProfile.FULL : m;
    }

    /** 設定進度群組的來源（玩家 → 目前所在世界的進度群組）。 */
    public void setProgressionGroup(java.util.function.Function<UUID, String> f) {
        this.progressionGroup = f == null ? id -> ProfileStore.DEFAULT_GROUP : f;
    }

    /**
     * 一位線上玩家的全部進度：每個進度群組一份 {@link PlayerProfile}，{@code active} 是目前所在世界的那一份。
     * 換世界只換 {@code active}，不用重新讀資料庫，所以不會跟存檔互相競爭。
     */
    private static final class Records {
        final UUID uuid;
        final String name;
        final Map<String, PlayerProfile> byGroup = new ConcurrentHashMap<>();
        volatile String active;

        Records(UUID uuid, String name, String active) {
            this.uuid = uuid;
            this.name = name;
            this.active = active;
        }

        /** 目前生效的那一份；這個進度群組還沒有資料時建立 1 級的新資料（第一次有變動時才寫入資料庫）。 */
        PlayerProfile active() {
            return byGroup.computeIfAbsent(active, g -> new PlayerProfile(uuid, name));
        }
    }

    public void setOnRecompute(java.util.function.BiConsumer<UUID, StatCalculator.Result> listener) {
        this.onRecompute = listener == null ? (id, r) -> { } : listener;
    }

    /** 玩家目前所在進度群組的資料（RPG 世界與末日城市各一份）。 */
    public Optional<PlayerProfile> get(UUID uuid) {
        Records r = cache.get(uuid);
        return r == null ? Optional.empty() : Optional.of(r.active());
    }

    /** 玩家目前生效的進度群組；尚未載入時 empty。 */
    public Optional<String> activeGroup(UUID uuid) {
        Records r = cache.get(uuid);
        return r == null ? Optional.empty() : Optional.of(r.active);
    }

    /** 玩家在某個進度群組的資料（不一定是目前生效的那份）；沒有資料或尚未載入時 empty。 */
    public Optional<PlayerProfile.Snapshot> snapshotOf(UUID uuid, String group) {
        Records r = cache.get(uuid);
        PlayerProfile p = r == null ? null : r.byGroup.get(group);
        return p == null ? Optional.empty() : Optional.of(p.snapshot());
    }

    /**
     * 換上另一個進度群組的資料（換世界時，在玩家的區域執行緒上呼叫）。回傳 true 表示有換；
     * 呼叫端接著要重算並套用屬性（{@link #refreshStats}）。
     */
    public boolean activate(UUID uuid, String group) {
        Records r = cache.get(uuid);
        if (r == null || group == null || group.equals(r.active)) {
            return false;
        }
        r.active = group;
        PlayerProfile now = r.active();
        derivedCache.put(uuid, recompute(now.snapshot()));
        return true;
    }

    /** 最近一次推算的衍生數值；尚未載入的玩家回傳 empty。 */
    public Optional<StatCalculator.Result> derived(UUID uuid) {
        return Optional.ofNullable(derivedCache.get(uuid));
    }

    public SkillTree skills() {
        return skills;
    }

    public RpgClass.Registry classes() {
        return classes;
    }

    public Formulas formulas() {
        return formulas;
    }

    public int levelCap() {
        return settings.levelCap();
    }

    /**
     * 玩家登入：開始新的 session 並排入讀檔（排在該玩家先前的存檔之後）。
     * 讀檔完成時若玩家已離線或已重新登入，回傳 empty 且不寫入快取。
     */
    public CompletableFuture<Optional<PlayerProfile>> load(UUID uuid, String name) {
        long session = sessionCounter.incrementAndGet();
        sessions.put(uuid, session);
        return sequencer.submit(uuid, () -> repo.loadAll(uuid, name)).thenApply(all -> {
            Records records = new Records(uuid, name, progressionGroup.apply(uuid));
            all.forEach((group, snapshot) -> {
                PlayerProfile p = new PlayerProfile(snapshot);
                p.updateName(name);
                records.byGroup.put(group, p);
            });
            Records[] accepted = new Records[1];
            sessions.computeIfPresent(uuid, (k, current) -> {
                if (current == session) {
                    cache.put(uuid, records);
                    accepted[0] = records;
                }
                return current;
            });
            if (accepted[0] == null) {
                log.fine("玩家 " + uuid + " 的讀檔完成時已離線或已重新登入，結果已丟棄");
                return Optional.<PlayerProfile>empty();
            }
            // 讀檔期間換了世界：以目前所在的進度群組為準
            records.active = progressionGroup.apply(uuid);
            PlayerProfile profile = records.active();
            StatCalculator.Result derived = recompute(profile.snapshot());
            derivedCache.put(uuid, derived);
            onRecompute.accept(uuid, derived);
            return Optional.of(profile);
        });
    }

    /** 玩家離線：結束 session、移出快取，並排入存檔。 */
    public CompletableFuture<Boolean> unload(UUID uuid) {
        Records[] removed = new Records[1];
        sessions.compute(uuid, (k, current) -> {
            removed[0] = cache.remove(uuid);
            derivedCache.remove(uuid);
            return null;
        });
        if (removed[0] == null) {
            return CompletableFuture.completedFuture(false);
        }
        Records records = removed[0];
        return sequencer.submit(uuid, () -> saveRecords(records));
    }

    /** 定時存檔與關閉時使用：為所有線上玩家排入存檔（每位玩家依序，與其他讀寫不會亂序）。 */
    public CompletableFuture<Void> saveAll() {
        CompletableFuture<?>[] futures = cache.values().stream()
                .map(r -> sequencer.submit(r.uuid, () -> saveRecords(r)).exceptionally(ex -> {
                    log.log(Level.SEVERE, "存檔失敗（" + r.uuid + "）", ex);
                    return false;
                }))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(futures);
    }

    /**
     * 依序寫入玩家每個進度群組的資料（快照在輪到它寫入時才取，所以是最新的）。
     * revision 0 的資料（從沒變動過的新群組）不寫。回傳是否至少寫入一份。
     */
    private CompletableFuture<Boolean> saveRecords(Records records) {
        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(false);
        for (Map.Entry<String, PlayerProfile> e : List.copyOf(records.byGroup.entrySet())) {
            chain = chain.thenCompose(any -> {
                PlayerProfile.Snapshot snap = e.getValue().snapshot();
                if (snap.revision() == 0) {
                    return CompletableFuture.completedFuture(any);
                }
                return repo.save(e.getKey(), snap).thenApply(written -> any || written);
            });
        }
        return chain;
    }

    /** 等待目前已排入的所有讀寫完成，包含已離線玩家尚未寫完的存檔（關閉時使用）。 */
    public CompletableFuture<Void> flush() {
        return sequencer.drain();
    }

    /** 仍有讀寫排隊或執行中的玩家數（除錯用）。 */
    public int pendingIo() {
        return sequencer.pendingKeys();
    }

    public boolean chooseClass(Player player, String classId) {
        Optional<RpgClass> target = classes.find(classId);
        Optional<PlayerProfile> profile = get(player.getUniqueId());
        if (target.isEmpty() || profile.isEmpty() || !profile.get().chooseClass(target.get())) {
            return false;
        }
        refresh(player);
        ProgressNotices n = notices;
        if (n != null) {
            n.classChanged(player, "選擇了職業：" + target.get().name());
        }
        return true;
    }

    public boolean spendAttribute(Player player, PrimaryAttribute attr) {
        Optional<PlayerProfile> profile = get(player.getUniqueId());
        if (profile.isEmpty() || !profile.get().spendAttributePoint(attr)) {
            return false;
        }
        refresh(player);
        return true;
    }

    /** 一次分配最多 count 點到同一個屬性；回傳實際分配的點數。 */
    public int spendAttributes(Player player, PrimaryAttribute attr, int count) {
        Optional<PlayerProfile> profile = get(player.getUniqueId());
        if (profile.isEmpty()) {
            return 0;
        }
        int n = profile.get().spendAttributePoints(attr, count);
        if (n > 0) {
            refresh(player);
        }
        return n;
    }

    /** 檢查能不能轉成某個進階職業（不改資料）。 */
    public PlayerProfile.AdvanceResult checkAdvance(UUID uuid, String classId) {
        return get(uuid).map(p -> p.checkAdvance(classes.find(classId).orElse(null)))
                .orElse(PlayerProfile.AdvanceResult.NOT_ADVANCED_CLASS);
    }

    public SkillTree.UnlockResult unlock(Player player, String skillId) {
        Optional<PlayerProfile> profile = get(player.getUniqueId());
        if (profile.isEmpty()) {
            return SkillTree.UnlockResult.UNKNOWN_SKILL;
        }
        SkillTree.UnlockResult result = profile.get().unlock(skills, skillId, classes.lineage(profile.get().classId()));
        if (result == SkillTree.UnlockResult.OK) {
            refresh(player);
        }
        return result;
    }

    /** 升級、拿經驗、職業改變的通知（{@code dev.foila.rpg.notify.ProgressNotifier}）。 */
    public interface ProgressNotices {
        /** 拿到經驗（已套用加成）。 */
        void xpGained(Player p, String group, long base, long given, double multiplier);

        /** 升級（在玩家的執行緒上呼叫，屬性已重算）。 */
        void levelUp(Player p, String group, int from, int to, int skillPoints, int attributePoints);

        /** 選職業、轉職。 */
        void classChanged(Player p, String message);
    }

    private volatile ProgressNotices notices;
    /** 經驗加成：玩家、進度群組 → 倍率（1 = 沒有加成）。 */
    private volatile java.util.function.BiFunction<UUID, String, Double> xpMultiplier = (u, g) -> 1.0;

    public void setNotices(ProgressNotices notices) {
        this.notices = notices;
    }

    public void setXpMultiplier(java.util.function.BiFunction<UUID, String, Double> f) {
        this.xpMultiplier = f == null ? (u, g) -> 1.0 : f;
    }

    /** 玩家在這個進度群組目前的經驗倍率。 */
    public double xpMultiplier(UUID uuid, String group) {
        Double m = xpMultiplier.apply(uuid, group);
        return m == null || !(m >= 1) ? 1.0 : m;
    }

    /**
     * 增加經驗（可能來自任何區域執行緒），套用經驗加成，記到玩家目前所在世界的進度群組。
     * 升級訊息與屬性套用會切回玩家自己的執行緒。
     */
    public boolean grantXp(Player player, long amount) {
        return grantXp(player, amount, true) >= 0;
    }

    /**
     * 增加經驗；{@code boosted} 為 false 時不套用加成（管理員給的固定量）。回傳實際給的量，沒給時 -1。
     */
    public long grantXp(Player player, long amount, boolean boosted) {
        Records records = cache.get(player.getUniqueId());
        if (records == null || amount <= 0) {
            return -1;
        }
        String group = records.active;
        PlayerProfile profile = records.active();
        double mult = boosted ? xpMultiplier(player.getUniqueId(), group) : 1.0;
        long given = Math.max(1, Math.round(amount * mult));
        RpgClass cls = currentClass(profile).orElse(null);
        int classMax = cls == null ? settings.levelCap() : cls.maxLevel();
        int before = profile.level();
        int gained = profile.addXp(given, curve, classMax,
                settings.skillPointsPerLevel(), formulas.attributePointsPerLevel());
        ProgressNotices n = notices;
        if (n != null) {
            n.xpGained(player, group, amount, given, mult);
        }
        if (gained > 0) {
            int level = profile.level();
            player.getScheduler().run(plugin, t -> {
                refresh(player);
                if (n != null) {
                    n.levelUp(player, group, before, level, gained * settings.skillPointsPerLevel(),
                            gained * formulas.attributePointsPerLevel());
                } else {
                    player.sendMessage(Component.text("升級了！目前等級 " + level, NamedTextColor.GOLD));
                }
            }, null);
        }
        return given;
    }

    /** 30 級進階轉職。 */
    public PlayerProfile.AdvanceResult advance(Player player, String classId) {
        Optional<PlayerProfile> profile = get(player.getUniqueId());
        if (profile.isEmpty()) {
            return PlayerProfile.AdvanceResult.NOT_ADVANCED_CLASS;
        }
        PlayerProfile.AdvanceResult r = profile.get().advance(classes.find(classId).orElse(null));
        if (r == PlayerProfile.AdvanceResult.OK) {
            refresh(player);
            ProgressNotices n = notices;
            if (n != null) {
                n.classChanged(player, "轉職為 " + classes.find(classId).map(RpgClass::name).orElse(classId));
            }
        }
        return r;
    }

    /** 玩家職業與來源職業（可學、可施放的技能範圍）。 */
    public java.util.Set<String> lineage(UUID uuid) {
        return get(uuid).map(p -> classes.lineage(p.classId())).orElse(java.util.Set.of());
    }

    /** 在玩家的實體執行緒上重算並套用屬性（會同步更新快取）。 */
    public void applyAttributes(Player player) {
        refresh(player);
    }

    /** 屬性來源變了（裝備、增益、技能重置）：重算並套用。任何執行緒都可呼叫。 */
    public void refreshStats(Player player) {
        refresh(player);
    }

    private void refresh(Player player) {
        get(player.getUniqueId()).ifPresent(profile -> {
            StatCalculator.Result r = recompute(profile.snapshot());
            derivedCache.put(player.getUniqueId(), r);
            onRecompute.accept(player.getUniqueId(), r);
            player.getScheduler().run(plugin, t -> applier.apply(player, r), null);
        });
    }

    private StatCalculator.Result recompute(PlayerProfile.Snapshot snap) {
        RpgClass cls = snap.classId() == null ? null : classes.find(snap.classId()).orElse(null);
        return StatCalculator.compute(snap, cls, skills, formulas, extraModifiers.apply(snap.uuid()),
                modeProfile(snap.uuid()));
    }


    // ---- 管理員與重設職業用 ----

    public LevelCurve curve() {
        return curve;
    }

    public int skillPointsPerLevel() {
        return settings.skillPointsPerLevel();
    }

    /** 玩家資料是否已在記憶體（線上且讀檔完成）。 */
    public boolean loaded(UUID uuid) {
        return cache.containsKey(uuid);
    }

    /**
     * 線上玩家在某個進度群組的資料（不一定是目前生效的那份）；那個群組還沒有資料時建立 1 級的新資料。
     * 玩家不在線或還沒讀完檔時 empty。
     */
    public Optional<PlayerProfile> profileFor(UUID uuid, String group) {
        Records r = cache.get(uuid);
        if (r == null || group == null) {
            return Optional.empty();
        }
        return Optional.of(r.byGroup.computeIfAbsent(group, g -> new PlayerProfile(uuid, r.name)));
    }

    /** 這個進度群組是不是玩家目前生效的那份；是的話重算並套用屬性。任何執行緒都可呼叫。 */
    public boolean refreshIfActive(Player player, String group) {
        Records r = cache.get(player.getUniqueId());
        if (r == null || !group.equals(r.active)) {
            return false;
        }
        refresh(player);
        return true;
    }

    /** 離線編輯時玩家上線了：改用線上的方式重試。 */
    public static final class PlayerOnlineException extends RuntimeException {
        public PlayerOnlineException() {
            super("玩家剛好上線，請再執行一次");
        }
    }

    /**
     * 離線玩家：讀出某個進度群組的資料、套用 {@code op}、有變動就寫回（資料版本 +1）。
     * 排在這位玩家的其他讀寫之後依序執行；開始時如果玩家已經上線（登入讀檔排在後面也一樣），
     * 不改任何資料並以 {@link PlayerOnlineException} 結束，避免線上那份較舊的資料之後蓋掉，或這次的修改被蓋掉。
     */
    public <T> CompletableFuture<T> editOffline(UUID uuid, String name, String group,
                                                java.util.function.Function<PlayerProfile, T> op) {
        return sequencer.submit(uuid, () -> {
            if (sessions.containsKey(uuid)) {
                return CompletableFuture.failedFuture(new PlayerOnlineException());
            }
            return repo.loadAll(uuid, name).thenCompose(all -> {
                if (sessions.containsKey(uuid)) {
                    throw new PlayerOnlineException();
                }
                PlayerProfile.Snapshot snap = all.getOrDefault(group,
                        new PlayerProfile.Snapshot(uuid, name, null, 1, 0L, 0, 0, Map.of(), java.util.Set.of()));
                PlayerProfile profile = new PlayerProfile(snap);
                long before = profile.revision();
                T result = op.apply(profile);
                if (profile.revision() == before) {
                    return CompletableFuture.completedFuture(result);
                }
                return repo.save(group, profile.snapshot()).thenApply(written -> {
                    if (!written) {
                        throw new IllegalStateException("資料庫已有較新的資料，這次修改沒有寫入，請再執行一次");
                    }
                    return result;
                });
            });
        });
    }

    public Optional<RpgClass> currentClass(PlayerProfile profile) {
        String id = profile.classId();
        return id == null ? Optional.empty() : classes.find(id);
    }
}
