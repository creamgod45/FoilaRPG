package dev.foila.rpg.skill;

import dev.foila.rpg.config.SkillSystemSettings;
import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.ResourceKind;
import dev.foila.rpg.core.ResourcePool;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillMath;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.service.ProfileService;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * 主動技能：技能模式、技能資源、冷卻與暫時增益。
 *
 * <p>每位線上玩家一個狀態物件，只存在記憶體（資源與冷卻不存檔，重新登入時重來）。
 * 每位玩家有一個每秒執行一次的工作，排在玩家自己的 EntityScheduler 上：回復資源、移除到期的增益、
 * 技能模式中更新動作列。100 人約每秒 100 個極短的工作，分散在各自的區域執行緒。
 */
public final class SkillService {

    /** 暫時增益。 */
    record ActiveBuff(String source, StatModifier modifier, long expiresAt) {
    }

    private static final class State {
        volatile boolean mode;
        volatile long lastCastAt;
        volatile ResourcePool pool;
        volatile ScheduledTask ticker;
        final Map<String, Long> readyAt = new ConcurrentHashMap<>();
        final List<ActiveBuff> buffs = new CopyOnWriteArrayList<>();
    }

    /** 施放結果（給技能模式顯示訊息）。 */
    public enum CastResult {
        OK, NOT_IN_ALLOWED_WORLD, NO_CLASS, EMPTY_SLOT, NOT_LEARNED, ON_COOLDOWN, GLOBAL_COOLDOWN, NOT_ENOUGH_RESOURCE,
        DISABLED
    }

    private final Plugin plugin;
    private final ProfileService profiles;
    private final SkillSystemSettings settings;
    private final Function<String, String> inventoryGroupOfWorld;
    private final Logger log;
    private final Map<UUID, State> states = new ConcurrentHashMap<>();
    private final List<java.util.function.Consumer<Player>> tickHooks = new CopyOnWriteArrayList<>();
    private SkillExecutor executor;
    /** 世界模式：這個世界能不能用技能（城市不能）。沒有設定時不限制。 */
    private volatile java.util.function.Predicate<String> skillsEnabledInWorld = w -> true;

    public SkillService(Plugin plugin, ProfileService profiles, SkillSystemSettings settings,
                        Function<String, String> inventoryGroupOfWorld, Logger log) {
        this.plugin = plugin;
        this.profiles = profiles;
        this.settings = settings;
        this.inventoryGroupOfWorld = inventoryGroupOfWorld;
        this.log = log;
    }

    /** 設定世界模式的技能開關（WorldModeService#skillsEnabled）。 */
    public void setSkillsEnabledInWorld(java.util.function.Predicate<String> gate) {
        this.skillsEnabledInWorld = gate == null ? w -> true : gate;
    }

    public void setExecutor(SkillExecutor executor) {
        this.executor = executor;
    }

    /** 技能模式的背包（存背包、空背包、技能圖示）；沒有設定時技能模式不動背包（測試用）。 */
    private volatile dev.foila.rpg.skill.mode.SkillModeInventory modeInventory;

    public void setModeInventory(dev.foila.rpg.skill.mode.SkillModeInventory inv) {
        this.modeInventory = inv;
    }

    public dev.foila.rpg.skill.mode.SkillModeInventory modeInventory() {
        return modeInventory;
    }

    public SkillSystemSettings settings() {
        return settings;
    }

    /** 每秒工作額外要做的事（例如檢查穿戴的裝備），在玩家的實體執行緒上呼叫。 */
    public void addTickHook(java.util.function.Consumer<Player> hook) {
        tickHooks.add(hook);
    }

    // ---- 生命週期 ----

    /** 玩家上線（或插件啟用時已在線）：建立狀態並在玩家的實體排程器上開始每秒工作。 */
    public void onJoin(Player player) {
        State st = new State();
        State old = states.put(player.getUniqueId(), st);
        if (old != null && old.ticker != null) {
            old.ticker.cancel();
        }
        st.ticker = player.getScheduler().runAtFixedRate(plugin, t -> tick(player, st), null, 20L, 20L);
    }

    public void onQuit(UUID uuid) {
        // 背包已在 SkillModeListener 的下線事件（LOWEST）還原
        State st = states.remove(uuid);
        if (st != null && st.ticker != null) {
            st.ticker.cancel();
        }
    }

    public void shutdown() {
        for (State st : states.values()) {
            if (st.ticker != null) {
                st.ticker.cancel();
            }
        }
        states.clear();
    }

    // ---- 技能模式 ----

    public boolean inMode(UUID uuid) {
        State st = states.get(uuid);
        if (st != null && st.mode) {
            return true;
        }
        dev.foila.rpg.skill.mode.SkillModeInventory inv = modeInventory;
        return inv != null && inv.active(uuid);
    }

    /**
     * 這個玩家現在能不能用技能：世界模式要開放技能（城市不行），背包群組在 skill-system.allowed-groups 裡，
     * 而且遊戲模式不在 skill-system.ignore-gamemodes（預設創造、觀察者不用技能，F 照原版）。
     */
    public boolean allowedIn(Player player) {
        String world = player.getWorld().getName();
        return settings.enabled() && settings.gameModeAllowed(player.getGameMode().name())
                && skillsEnabledInWorld.test(world)
                && settings.allowedGroups().contains(inventoryGroupOfWorld.apply(world));
    }

    /** 換到不能用技能的模式（城市）：離開技能模式、清掉技能給的暫時增益。在玩家的執行緒上呼叫，之後由呼叫端重算屬性。 */
    public void leaveSkillWorld(Player player) {
        exitMode(player);
        State st = states.get(player.getUniqueId());
        if (st != null) {
            st.buffs.clear();
        }
    }

    /** 切換技能模式；回傳切換後的狀態。不能用技能的世界一律回到一般模式。在玩家的執行緒上呼叫。 */
    public boolean toggleMode(Player player) {
        State st = states.get(player.getUniqueId());
        if (st == null) {
            return false;
        }
        if (st.mode) {
            exitMode(player);
            return false;
        }
        if (!allowedIn(player)) {
            return false;
        }
        dev.foila.rpg.skill.mode.SkillModeInventory inv = modeInventory;
        if (inv != null && !inv.enter(player)) {
            return false;
        }
        st.mode = true;
        player.sendActionBar(Component.text("技能模式：快捷欄 1～8 施放技能，再按 F 回到一般模式（背包會還原）",
                NamedTextColor.GOLD));
        return true;
    }

    /** 強制離開技能模式（換世界、死亡、下線、換遊戲模式）：還原背包。在玩家的執行緒上呼叫。 */
    public void exitMode(Player player) {
        State st = states.get(player.getUniqueId());
        boolean was = st != null && st.mode;
        if (st != null) {
            st.mode = false;
        }
        dev.foila.rpg.skill.mode.SkillModeInventory inv = modeInventory;
        boolean restored = inv != null && inv.exit(player);
        if (was || restored) {
            player.sendActionBar(Component.text("一般模式", NamedTextColor.GRAY));
        }
    }

    // ---- 施放 ----

    /** 施放技能列第 slot 格（0 起算）。在玩家的實體執行緒上呼叫。 */
    public CastResult cast(Player player, int slot) {
        if (!settings.enabled() || executor == null) {
            return CastResult.DISABLED;
        }
        if (!allowedIn(player)) {
            return CastResult.NOT_IN_ALLOWED_WORLD;
        }
        State st = states.get(player.getUniqueId());
        Optional<PlayerProfile> profile = profiles.get(player.getUniqueId());
        if (st == null || profile.isEmpty() || profile.get().classId() == null) {
            return CastResult.NO_CLASS;
        }
        List<String> loadout = profile.get().loadout();
        String skillId = slot >= 0 && slot < loadout.size() ? loadout.get(slot) : "";
        if (skillId.isEmpty()) {
            return CastResult.EMPTY_SLOT;
        }
        SkillTree.Skill skill = profiles.skills().find(skillId).orElse(null);
        Set<String> lineage = profiles.lineage(player.getUniqueId());
        if (skill == null || !skill.type().castable() || !profile.get().unlocked().contains(skillId)
                || !lineage.contains(skill.classId())) {
            return CastResult.NOT_LEARNED;
        }
        long now = System.currentTimeMillis();
        if (now - st.lastCastAt < settings.globalCooldownMs()) {
            return CastResult.GLOBAL_COOLDOWN;
        }
        Long ready = st.readyAt.get(skillId);
        if (ready != null && ready > now) {
            return CastResult.ON_COOLDOWN;
        }
        StatCalculator.Result stats = profiles.derived(player.getUniqueId()).orElse(null);
        if (stats == null) {
            return CastResult.NO_CLASS;
        }
        ResourcePool pool = pool(player, st, stats);
        if (!pool.spend(skill.active().cost())) {
            return CastResult.NOT_ENOUGH_RESOURCE;
        }
        st.lastCastAt = now;
        st.readyAt.put(skillId, now + skill.active().cooldownMillis(stats.derived(DerivedStat.COOLDOWN_REDUCTION)));
        pool.markCombat(now);
        executor.execute(player, skill, stats);
        showBar(player, st);
        return CastResult.OK;
    }

    /** 剩餘冷卻秒數（顯示用）。 */
    public double cooldownLeft(UUID uuid, String skillId) {
        State st = states.get(uuid);
        if (st == null) {
            return 0;
        }
        Long ready = st.readyAt.get(skillId);
        return ready == null ? 0 : SkillMath.remainingSeconds(ready, System.currentTimeMillis());
    }

    // ---- 資源 ----

    private ResourcePool pool(Player player, State st, StatCalculator.Result stats) {
        ResourceKind kind = profiles.get(player.getUniqueId())
                .flatMap(profiles::currentClass).map(RpgClass::resource).orElse(ResourceKind.RAGE);
        double max = switch (kind) {
            case RAGE -> settings.resources().rageMax();
            case ENERGY -> settings.resources().energyMax();
            case MANA -> stats == null ? 0 : stats.derived(DerivedStat.MP);
        };
        ResourcePool pool = st.pool;
        if (pool == null || pool.kind() != kind) {
            pool = new ResourcePool(kind, max);
            st.pool = pool;
        } else {
            pool.setMax(max);
        }
        return pool;
    }

    /** 屬性重算後更新法力上限（ProfileService 的通知）。 */
    public void onStatsChanged(UUID uuid, StatCalculator.Result stats) {
        State st = states.get(uuid);
        ResourcePool pool = st == null ? null : st.pool;
        if (pool != null && pool.kind() == ResourceKind.MANA) {
            pool.setMax(stats.derived(DerivedStat.MP));
        }
    }

    /**
     * 玩家的法力池（給補魔力道具用）：要在能用技能的世界（RPG）、有職業、職業資源是法力。
     * 還沒有資源池時建立。在玩家的執行緒上呼叫。
     */
    public Optional<ResourcePool> manaPool(Player player) {
        State st = states.get(player.getUniqueId());
        if (st == null || !allowedIn(player)) {
            return Optional.empty();
        }
        StatCalculator.Result stats = profiles.derived(player.getUniqueId()).orElse(null);
        if (stats == null || profiles.get(player.getUniqueId()).map(PlayerProfile::classId).isEmpty()) {
            return Optional.empty();
        }
        ResourcePool pool = pool(player, st, stats);
        return pool.kind() == ResourceKind.MANA ? Optional.of(pool) : Optional.empty();
    }

    public void restore(Player player, double amount) {
        State st = states.get(player.getUniqueId());
        if (st != null && st.pool != null) {
            st.pool.gain(amount);
        }
    }

    /** 技能命中：怒氣職業獲得怒氣。任何執行緒都可呼叫。 */
    public void onSkillHit(Player caster) {
        onDamageDealt(caster.getUniqueId());
    }

    /** 玩家造成傷害（近戰、箭、技能）。 */
    public void onDamageDealt(UUID uuid) {
        State st = states.get(uuid);
        ResourcePool pool = st == null ? null : st.pool;
        if (pool != null) {
            pool.markCombat(System.currentTimeMillis());
            if (pool.kind() == ResourceKind.RAGE) {
                pool.gain(settings.resources().ragePerHitDealt());
            }
        }
    }

    /** 玩家受到傷害。 */
    public void onDamageTaken(UUID uuid, double damage) {
        State st = states.get(uuid);
        ResourcePool pool = st == null ? null : st.pool;
        if (pool != null) {
            pool.markCombat(System.currentTimeMillis());
            if (pool.kind() == ResourceKind.RAGE) {
                pool.gain(damage * settings.resources().ragePerDamageTaken());
            }
        }
    }

    // ---- 暫時增益 ----

    /** 加上暫時增益並重算屬性；同一來源的同一屬性會覆蓋（刷新時間，不疊加）。 */
    public void addBuff(Player player, String source, StatModifier modifier, double seconds) {
        State st = states.get(player.getUniqueId());
        if (st == null) {
            return;
        }
        long expires = System.currentTimeMillis() + Math.round(seconds * 1000);
        st.buffs.removeIf(b -> b.source().equals(source) && b.modifier().stat().equals(modifier.stat())
                && b.modifier().operation() == modifier.operation());
        st.buffs.add(new ActiveBuff(source, modifier, expires));
        profiles.refreshStats(player);
    }

    /** 目前有效的增益（ProfileService 重算屬性時呼叫，任何執行緒）。 */
    public List<StatModifier> buffModifiers(UUID uuid) {
        State st = states.get(uuid);
        if (st == null || st.buffs.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        List<StatModifier> out = new ArrayList<>();
        for (ActiveBuff b : st.buffs) {
            if (b.expiresAt() > now) {
                out.add(b.modifier());
            }
        }
        return out;
    }

    // ---- 每秒工作（玩家的實體執行緒） ----

    private void tick(Player player, State st) {
        try {
            for (java.util.function.Consumer<Player> hook : tickHooks) {
                hook.accept(player);
            }
            long now = System.currentTimeMillis();
            StatCalculator.Result stats = profiles.derived(player.getUniqueId()).orElse(null);
            boolean allowed = allowedIn(player);
            // 不能用技能的世界（城市）資源不回復也不消退；法力上限在那裡是 0
            if (allowed && stats != null && profiles.get(player.getUniqueId()).map(PlayerProfile::classId).isPresent()) {
                pool(player, st, stats).tick(1.0, now, settings.resources());
            }
            if (st.buffs.removeIf(b -> b.expiresAt() <= now)) {
                profiles.refreshStats(player);
            }
            if (st.mode && !allowed) {
                exitMode(player);
            }
            dev.foila.rpg.skill.mode.SkillModeInventory inv = modeInventory;
            if (st.mode && inv != null) {
                inv.tick(player);
            }
            // 不能用技能的世界（例如城市）完全不顯示技能動作列，包括殘留的怒氣。
            if (allowed && (st.mode || (st.pool != null && st.pool.kind() == ResourceKind.RAGE && st.pool.current() > 0))) {
                showBar(player, st);
            }
        } catch (RuntimeException ex) {
            log.warning("技能每秒工作失敗（" + player.getName() + "）：" + ex);
        }
    }

    private void showBar(Player player, State st) {
        if (!settings.actionBar()) {
            return;
        }
        ResourcePool pool = st.pool;
        StringBuilder sb = new StringBuilder();
        if (pool != null) {
            sb.append(pool.kind().displayName()).append(' ')
                    .append((int) Math.floor(pool.current())).append('/').append((int) Math.floor(pool.max()));
        }
        if (st.mode) {
            List<String> loadout = profiles.get(player.getUniqueId()).map(PlayerProfile::loadout).orElse(List.of());
            for (int i = 0; i < loadout.size(); i++) {
                String id = loadout.get(i);
                if (id.isEmpty()) {
                    continue;
                }
                sb.append("　").append(i + 1).append(' ');
                String name = profiles.skills().find(id).map(SkillTree.Skill::name).orElse(id);
                double left = cooldownLeft(player.getUniqueId(), id);
                sb.append(name).append(left > 0 ? " " + left + "s" : " ✔");
            }
        }
        player.sendActionBar(Component.text(sb.toString(), st.mode ? NamedTextColor.GOLD : NamedTextColor.RED));
    }
}
