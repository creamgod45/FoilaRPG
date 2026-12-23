package dev.foila.rpg.listener;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.Combat;
import dev.foila.rpg.core.EliteDamage;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.service.ProfileService;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * EliteMobs 傷害整合（方案 C：數值歸核心）。
 *
 * <p>EliteMobs 會在 {@code EliteMobDamagedByPlayerEvent}（玩家打精英怪）與
 * {@code PlayerDamagedByEliteMobEvent}（精英怪打玩家）之後讀回 {@code getDamage()}，
 * 取消事件則不套用傷害。這裡在 HIGHEST 階段寫入 FoilaRPG 的最終值，
 * EliteMobs 自己的技能（迴避、格擋等）仍可在較早的階段取消事件。
 *
 * <p>不需要編譯期依賴：EliteMobs 的類別以名稱從它的 class loader 載入，沒裝 EliteMobs 時不會註冊。
 * {@link CombatListener} 透過 {@link #involvesElite} 略過精英怪相關的傷害，避免重複結算。
 */
public final class EliteMobsDamageBridge implements Listener {

    static final String PLAYER_TO_ELITE = "com.magmaguy.elitemobs.api.EliteMobDamagedByPlayerEvent";
    static final String ELITE_TO_PLAYER = "com.magmaguy.elitemobs.api.PlayerDamagedByEliteMobEvent";
    static final String TRACKER = "com.magmaguy.elitemobs.entitytracker.EntityTracker";

    private final ProfileService profiles;
    private final Settings.EliteMobsSettings settings;
    private final Logger log;

    private final Method isEliteMob;
    private final Method p2eGetPlayer;
    private final Method p2eGetBukkitEvent;
    private final Method p2eIsCustomDamage;
    private final Method p2eIsRanged;
    private final Method p2eSetDamage;
    private final Method e2pGetPlayer;
    private final Method e2pGetBukkitEvent;
    private final Method e2pIsBlocking;
    private final Method e2pGetDamage;
    private final Method e2pSetDamage;

    private volatile boolean failed;

    private EliteMobsDamageBridge(ProfileService profiles, Settings.EliteMobsSettings settings, Logger log,
                                  Class<?> p2e, Class<?> e2p, Class<?> tracker) throws NoSuchMethodException {
        this.profiles = profiles;
        this.settings = settings;
        this.log = log;
        this.isEliteMob = tracker.getMethod("isEliteMob", Entity.class);
        this.p2eGetPlayer = p2e.getMethod("getPlayer");
        this.p2eGetBukkitEvent = p2e.getMethod("getEntityDamageByEntityEvent");
        this.p2eIsCustomDamage = p2e.getMethod("isCustomDamage");
        this.p2eIsRanged = p2e.getMethod("isRangedAttack");
        this.p2eSetDamage = p2e.getMethod("setDamage", double.class);
        this.e2pGetPlayer = e2p.getMethod("getPlayer");
        this.e2pGetBukkitEvent = e2p.getMethod("getEntityDamageByEntityEvent");
        this.e2pIsBlocking = e2p.getMethod("isPlayerBlocking");
        this.e2pGetDamage = e2p.getMethod("getDamage");
        this.e2pSetDamage = e2p.getMethod("setDamage", double.class);
    }

    /**
     * 有安裝並啟用 EliteMobs、且設定開啟時註冊；否則回傳空值。
     * 找不到預期的類別或方法（EliteMobs 版本不相容）時記錄警告並回傳空值，戰鬥改回一般結算。
     */
    public static Optional<EliteMobsDamageBridge> register(Plugin plugin, ProfileService profiles,
                                                           Settings.EliteMobsSettings settings, Logger log) {
        if (settings == null || !settings.enabled()) {
            return Optional.empty();
        }
        Plugin elite = plugin.getServer().getPluginManager().getPlugin("EliteMobs");
        if (elite == null || !elite.isEnabled()) {
            return Optional.empty();
        }
        try {
            ClassLoader cl = elite.getClass().getClassLoader();
            Class<? extends Event> p2e = Class.forName(PLAYER_TO_ELITE, true, cl).asSubclass(Event.class);
            Class<? extends Event> e2p = Class.forName(ELITE_TO_PLAYER, true, cl).asSubclass(Event.class);
            Class<?> tracker = Class.forName(TRACKER, true, cl);
            EliteMobsDamageBridge bridge = new EliteMobsDamageBridge(profiles, settings, log, p2e, e2p, tracker);
            var pm = plugin.getServer().getPluginManager();
            pm.registerEvent(p2e, bridge, EventPriority.HIGHEST,
                    (l, e) -> { if (p2e.isInstance(e)) bridge.onPlayerHitsElite(e); }, plugin, true);
            pm.registerEvent(e2p, bridge, EventPriority.HIGHEST,
                    (l, e) -> { if (e2p.isInstance(e)) bridge.onEliteHitsPlayer(e); }, plugin, true);
            log.info("EliteMobs 傷害整合已啟用：玩家與精英怪之間的傷害由 FoilaRPG 結算");
            return Optional.of(bridge);
        } catch (ReflectiveOperationException | ClassCastException | LinkageError ex) {
            log.log(Level.WARNING, "EliteMobs 版本不相容，傷害整合未啟用（精英怪戰鬥維持 EliteMobs 原本的算法）", ex);
            return Optional.empty();
        }
    }

    /** 這次傷害的任一方是精英怪（含精英怪的投射物、喚魔者尖牙）。 */
    public boolean involvesElite(EntityDamageByEntityEvent event) {
        if (failed) {
            return false;
        }
        if (isElite(event.getEntity())) {
            return true;
        }
        Entity damager = event.getDamager();
        if (isElite(damager)) {
            return true;
        }
        if (damager instanceof Projectile proj && proj.getShooter() instanceof Entity shooter && isElite(shooter)) {
            return true;
        }
        return damager instanceof EvokerFangs fangs && fangs.getOwner() != null && isElite(fangs.getOwner());
    }

    private boolean isElite(Entity entity) {
        try {
            return entity != null && (boolean) isEliteMob.invoke(null, entity);
        } catch (IllegalAccessException | InvocationTargetException ex) {
            disable(ex);
            return false;
        }
    }

    void onPlayerHitsElite(Event event) {
        if (failed) {
            return;
        }
        try {
            java.util.OptionalDouble skill = dev.foila.rpg.skill.SkillDamage.current();
            if (skill.isPresent()) {
                // FoilaRPG 技能：傷害已用核心公式算好，照寫不重擲
                p2eSetDamage.invoke(event, skill.getAsDouble());
                return;
            }
            if ((boolean) p2eIsCustomDamage.invoke(event)) {
                return; // 技能、指令等自訂傷害維持 EliteMobs 給的數字
            }
            Object rawBukkit = p2eGetBukkitEvent.invoke(event);
            if (!(rawBukkit instanceof EntityDamageByEntityEvent bukkit) || !(p2eGetPlayer.invoke(event) instanceof Player player)) {
                return;
            }
            Formulas formulas = profiles.formulas();
            Combat.Actor attacker = actorOf(player, formulas);
            double base = bukkit.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE);
            boolean ranged = (boolean) p2eIsRanged.invoke(event);
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            Combat.Outcome o = EliteDamage.playerToElite(attacker, formulas.combat(), settings, base, ranged,
                    rnd.nextDouble(), rnd.nextDouble());
            if (!o.hit()) {
                ((Cancellable) event).setCancelled(true);
                return;
            }
            p2eSetDamage.invoke(event, o.damage());
        } catch (IllegalAccessException | InvocationTargetException | ClassCastException ex) {
            disable(ex);
        }
    }

    void onEliteHitsPlayer(Event event) {
        if (failed) {
            return;
        }
        try {
            if (!(e2pGetPlayer.invoke(event) instanceof Player player)) {
                return;
            }
            double base;
            if (settings.eliteToPlayerBase() == Settings.EliteDamageBase.VANILLA) {
                Object rawBukkit = e2pGetBukkitEvent.invoke(event);
                if (!(rawBukkit instanceof EntityDamageByEntityEvent bukkit)) {
                    return;
                }
                base = bukkit.getOriginalDamage(EntityDamageEvent.DamageModifier.BASE);
            } else {
                base = (double) e2pGetDamage.invoke(event);
            }
            Formulas formulas = profiles.formulas();
            Combat.Actor defender = actorOf(player, formulas);
            boolean blocking = (boolean) e2pIsBlocking.invoke(event);
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            Combat.Outcome o = EliteDamage.eliteToPlayer(defender, formulas.combat(), settings, base, blocking,
                    attribute(player, Attribute.ARMOR), attribute(player, Attribute.ARMOR_TOUGHNESS),
                    rnd.nextDouble(), rnd.nextDouble());
            if (!o.hit()) {
                ((Cancellable) event).setCancelled(true);
                return;
            }
            e2pSetDamage.invoke(event, o.damage());
        } catch (IllegalAccessException | InvocationTargetException | ClassCastException ex) {
            disable(ex);
        }
    }

    private Combat.Actor actorOf(Player player, Formulas formulas) {
        return profiles.derived(player.getUniqueId()).map(Combat.Actor::of)
                .orElse(Combat.Actor.of(StatCalculator.empty(formulas)));
    }

    private static double attribute(Player player, Attribute attribute) {
        AttributeInstance inst = player.getAttribute(attribute);
        return inst == null ? 0.0 : inst.getValue();
    }

    private void disable(Throwable ex) {
        if (!failed) {
            failed = true;
            log.log(Level.SEVERE, "EliteMobs 傷害整合發生錯誤，已停用（精英怪戰鬥改回 EliteMobs 原本的算法）", ex);
        }
    }
}
