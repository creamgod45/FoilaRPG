package dev.foila.rpg.service;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.LevelCurve;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.storage.ProfileRepository;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 線上玩家的 RPG 狀態快取與存取入口。
 *
 * <p>快取用 {@link ConcurrentHashMap}，任何區域執行緒都能安全讀寫。
 * 推算結果也快取在 {@code derivedCache}，戰鬥事件直接讀取，不必每次重算。
 * 實體屬性的套用一律透過玩家自己的 EntityScheduler 執行。
 */
public final class ProfileService {

    private final Plugin plugin;
    private final ProfileRepository repo;
    private final Settings settings;
    private final RpgClass.Registry classes;
    private final SkillTree skills;
    private final Formulas formulas;
    private final LevelCurve curve;
    private final AttributeApplier applier;
    private final Map<UUID, PlayerProfile> cache = new ConcurrentHashMap<>();
    private final Map<UUID, StatCalculator.Result> derivedCache = new ConcurrentHashMap<>();

    public ProfileService(Plugin plugin, ProfileRepository repo, Settings settings,
                          RpgClass.Registry classes, SkillTree skills, AttributeApplier applier) {
        this.plugin = plugin;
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

    public CompletableFuture<PlayerProfile> load(UUID uuid, String name) {
        return repo.load(uuid, name).thenApply(snapshot -> {
            PlayerProfile profile = new PlayerProfile(snapshot);
            cache.put(uuid, profile);
            derivedCache.put(uuid, recompute(profile.snapshot()));
            return profile;
        });
    }

    /** 玩家離線：移出快取並寫入資料庫。 */
    public CompletableFuture<Void> unload(UUID uuid) {
        PlayerProfile profile = cache.remove(uuid);
        derivedCache.remove(uuid);
        if (profile == null) {
            return CompletableFuture.completedFuture(null);
        }
        return repo.save(profile.snapshot());
    }

    /** 定時存檔與關閉時使用：寫入所有線上玩家的快照。 */
    public CompletableFuture<Void> saveAll() {
        CompletableFuture<?>[] futures = cache.values().stream()
                .map(p -> repo.save(p.snapshot()).exceptionally(ex -> {
                    plugin.getLogger().severe("存檔失敗（" + p.uuid() + "）：" + ex.getMessage());
                    return null;
                }))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(futures);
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
