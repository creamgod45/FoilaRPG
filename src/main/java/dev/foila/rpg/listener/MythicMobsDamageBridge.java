package dev.foila.rpg.listener;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.Combat;
import dev.foila.rpg.core.DamageKind;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.MobPluginDamage;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.service.ProfileService;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * MythicMobs 傷害整合：玩家與 MythicMobs 怪之間的傷害由 FoilaRPG 做最後結算。
 *
 * <p>MythicMobs 在 {@code EntityDamageByEntityEvent} 的 HIGHEST 階段寫入怪物攻擊力、技能傷害與它自己的數值
 * （技能傷害 {@code damage{}} 也是以傷害事件送到目標，傷害者是施放的怪）。這裡同樣在 HIGHEST 註冊，
 * 因為 FoilaRPG 晚於 MythicMobs 啟用（plugin.yml softdepend），會在它之後執行：
 * 以 MythicMobs 算好的數字為基礎，套用命中與迴避、暴擊、增傷、減傷與平衡倍率。
 * {@link CombatListener} 透過 {@link #involvesMythicMob} 略過這些傷害，避免重複結算。
 *
 * <p>沒有編譯期依賴：只以反射呼叫 {@code MythicBukkit.inst().getAPIHelper().isMythicMob(Entity)}。
 */
public final class MythicMobsDamageBridge implements Listener {

    static final String MYTHIC_BUKKIT = "io.lumine.mythic.bukkit.MythicBukkit";

    private final ProfileService profiles;
    private final Settings.MythicMobsSettings settings;
    private final Logger log;
    private final Object apiHelper;
    private final Method isMythicMob;
    private volatile boolean failed;

    private MythicMobsDamageBridge(ProfileService profiles, Settings.MythicMobsSettings settings, Logger log,
                                   Object apiHelper, Method isMythicMob) {
        this.profiles = profiles;
        this.settings = settings;
        this.log = log;
        this.apiHelper = apiHelper;
        this.isMythicMob = isMythicMob;
    }

    /** 有安裝並啟用 MythicMobs、且設定開啟時註冊；版本不相容時記錄警告並回傳空值。 */
    public static Optional<MythicMobsDamageBridge> register(Plugin plugin, ProfileService profiles,
                                                            Settings.MythicMobsSettings settings, Logger log) {
        if (settings == null || !settings.enabled()) {
            return Optional.empty();
        }
        Plugin mythic = plugin.getServer().getPluginManager().getPlugin("MythicMobs");
        if (mythic == null || !mythic.isEnabled()) {
            return Optional.empty();
        }
        try {
            Class<?> mb = Class.forName(MYTHIC_BUKKIT, true, mythic.getClass().getClassLoader());
            Object inst = mb.getMethod("inst").invoke(null);
            Object helper = mb.getMethod("getAPIHelper").invoke(inst);
            Method isMythic = helper.getClass().getMethod("isMythicMob", Entity.class);
            MythicMobsDamageBridge bridge = new MythicMobsDamageBridge(profiles, settings, log, helper, isMythic);
            plugin.getServer().getPluginManager().registerEvents(bridge, plugin);
            log.info("MythicMobs 傷害整合已啟用：玩家與 MythicMobs 怪之間的傷害由 FoilaRPG 做最後結算");
            return Optional.of(bridge);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            log.log(Level.WARNING, "MythicMobs 版本不相容，傷害整合未啟用（MythicMobs 怪的戰鬥改回一般結算）", ex);
            return Optional.empty();
        }
    }

    /** 這次傷害的任一方是 MythicMobs 怪（含它射出的投射物），且有玩家參與。 */
    public boolean involvesMythicMob(EntityDamageByEntityEvent event) {
        if (failed) {
            return false;
        }
        Entity victim = event.getEntity();
        Entity attacker = source(event.getDamager());
        boolean playerInvolved = victim instanceof Player || attacker instanceof Player;
        return playerInvolved && (isMythic(victim) || isMythic(attacker));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (failed || !(event.getEntity() instanceof LivingEntity victim) || !involvesMythicMob(event)) {
            return;
        }
        java.util.OptionalDouble skill = dev.foila.rpg.skill.SkillDamage.current();
        if (skill.isPresent()) {
            // FoilaRPG 技能：傷害已用核心公式算好（MythicMobs 在較早階段改過的數字也以技能為準）
            event.setDamage(skill.getAsDouble());
            return;
        }
        Formulas formulas = profiles.formulas();
        Formulas.CombatRules rules = formulas.combat();
        Player attackerPlayer = source(event.getDamager()) instanceof Player p ? p : null;
        boolean victimIsPlayer = victim instanceof Player;
        Combat.Plan plan = Combat.plan(attackerPlayer != null, victimIsPlayer,
                DamageKind.fromCause(event.getCause().name()));
        if (plan == Combat.Plan.VANILLA) {
            return;
        }
        Combat.Actor attacker = attackerPlayer != null ? actorOf(attackerPlayer, formulas) : Combat.Actor.mob(rules);
        Combat.Actor defender = victimIsPlayer ? actorOf((Player) victim, formulas) : Combat.Actor.mob(rules);
        double multiplier = victimIsPlayer ? settings.damageToPlayerMultiplier() : settings.damageToMobMultiplier();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        Combat.Outcome o = MobPluginDamage.resolve(plan, attacker, defender, rules, event.getDamage(),
                event.getDamager() instanceof Projectile, multiplier, rnd.nextDouble(), rnd.nextDouble());
        if (!o.hit()) {
            event.setCancelled(true);
            return;
        }
        event.setDamage(o.damage());
    }

    private static Entity source(Entity damager) {
        if (damager instanceof Projectile proj && proj.getShooter() instanceof Entity shooter) {
            return shooter;
        }
        return damager;
    }

    private boolean isMythic(Entity entity) {
        if (entity == null || entity instanceof Player) {
            return false;
        }
        try {
            return (boolean) isMythicMob.invoke(apiHelper, entity);
        } catch (IllegalAccessException | InvocationTargetException ex) {
            if (!failed) {
                failed = true;
                log.log(Level.SEVERE, "MythicMobs 傷害整合發生錯誤，已停用（MythicMobs 怪的戰鬥改回一般結算）", ex);
            }
            return false;
        }
    }

    private Combat.Actor actorOf(Player player, Formulas formulas) {
        return profiles.derived(player.getUniqueId()).map(Combat.Actor::of)
                .orElse(Combat.Actor.of(StatCalculator.empty(formulas)));
    }
}
