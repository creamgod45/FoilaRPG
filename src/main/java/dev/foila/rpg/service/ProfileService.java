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
    private final Map<UUID, PlayerProfile> cache = new ConcurrentHashMap<>();
    private final Map<UUID, StatCalculator.Result> derivedCache = new ConcurrentHashMap<>();
    /** 線上玩家目前的登入編號；不在表中表示離線。快取寫入與移除都在此表的 compute 內進行。 */
    private final Map<UUID, Long> sessions = new ConcurrentHashMap<>();
    private final AtomicLong sessionCounter = new AtomicLong();
    private final KeyedSequencer<UUID> sequencer = new KeyedSequencer<>();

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

    public Optional<PlayerProfile> get(UUID uuid) {
        return Optional.ofNullable(cache.get(uuid));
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
        return sequencer.submit(uuid, () -> repo.load(uuid, name)).thenApply(snapshot -> {
            PlayerProfile profile = new PlayerProfile(snapshot);
            profile.updateName(name);
            StatCalculator.Result derived = recompute(profile.snapshot());
            PlayerProfile[] accepted = new PlayerProfile[1];
            sessions.computeIfPresent(uuid, (k, current) -> {
                if (current == session) {
                    cache.put(uuid, profile);
                    derivedCache.put(uuid, derived);
                    accepted[0] = profile;
                }
                return current;
            });
            if (accepted[0] == null) {
                log.fine("玩家 " + uuid + " 的讀檔完成時已離線或已重新登入，結果已丟棄");
            }
            return Optional.ofNullable(accepted[0]);
        });
    }

    /** 玩家離線：結束 session、移出快取，並排入存檔。 */
    public CompletableFuture<Boolean> unload(UUID uuid) {
        PlayerProfile[] removed = new PlayerProfile[1];
        sessions.compute(uuid, (k, current) -> {
            removed[0] = cache.remove(uuid);
            derivedCache.remove(uuid);
            return null;
        });
        if (removed[0] == null) {
            return CompletableFuture.completedFuture(false);
        }
        PlayerProfile profile = removed[0];
        return sequencer.submit(uuid, () -> repo.save(profile.snapshot()));
    }

    /** 定時存檔與關閉時使用：為所有線上玩家排入存檔（每位玩家依序，與其他讀寫不會亂序）。 */
    public CompletableFuture<Void> saveAll() {
        CompletableFuture<?>[] futures = cache.values().stream()
                .map(p -> sequencer.submit(p.uuid(), () -> repo.save(p.snapshot())).exceptionally(ex -> {
                    log.log(Level.SEVERE, "存檔失敗（" + p.uuid() + "）", ex);
                    return false;
                }))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(futures);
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

    public SkillTree.UnlockResult unlock(Player player, String skillId) {
        Optional<PlayerProfile> profile = get(player.getUniqueId());
        if (profile.isEmpty()) {
            return SkillTree.UnlockResult.UNKNOWN_SKILL;
        }
        SkillTree.UnlockResult result = profile.get().unlock(skills, skillId);
        if (result == SkillTree.UnlockResult.OK) {
            refresh(player);
        }
        return result;
    }

    /**
     * 增加經驗（可能來自任何區域執行緒）。升級訊息與屬性套用會切回玩家自己的執行緒。
     */
    public void grantXp(Player player, long amount) {
        Optional<PlayerProfile> opt = get(player.getUniqueId());
        if (opt.isEmpty()) {
            return;
        }
        PlayerProfile profile = opt.get();
        RpgClass cls = currentClass(profile).orElse(null);
        int classMax = cls == null ? settings.levelCap() : cls.maxLevel();
        int gained = profile.addXp(amount, curve, classMax,
                settings.skillPointsPerLevel(), formulas.attributePointsPerLevel());
        if (gained > 0) {
            int level = profile.level();
            player.getScheduler().run(plugin, t -> {
                player.sendMessage(Component.text("升級了！目前等級 " + level, NamedTextColor.GOLD));
                refresh(player);
            }, null);
        }
    }

    /** 在玩家的實體執行緒上重算並套用屬性（會同步更新快取）。 */
    public void applyAttributes(Player player) {
        refresh(player);
    }

    private void refresh(Player player) {
        get(player.getUniqueId()).ifPresent(profile -> {
            StatCalculator.Result r = recompute(profile.snapshot());
            derivedCache.put(player.getUniqueId(), r);
            player.getScheduler().run(plugin, t -> applier.apply(player, r), null);
        });
    }

    private StatCalculator.Result recompute(PlayerProfile.Snapshot snap) {
        RpgClass cls = snap.classId() == null ? null : classes.find(snap.classId()).orElse(null);
        return StatCalculator.compute(snap, cls, skills, formulas);
    }

    public Optional<RpgClass> currentClass(PlayerProfile profile) {
        String id = profile.classId();
        return id == null ? Optional.empty() : classes.find(id);
    }
}
