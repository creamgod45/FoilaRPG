package dev.foila.rpg.listener;

import dev.foila.rpg.boss.BossService;
import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.Combat;
import dev.foila.rpg.core.DamageKind;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.service.ProfileService;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/**
 * 戰鬥事件。
 *
 * <p>傷害由 {@link Combat#resolve} 結算：命中判定（命中 vs 迴避）、暴擊、增傷與減傷。
 * 物防由 Minecraft 原生護甲處理（DEF 已寫入護甲基礎值），不在這裡重複計算。
 * 怪物（非玩家）使用設定檔中的預設數值。
 *
 * <p>處理方式由 {@link Combat#plan} 決定：怪打怪不介入；爆炸、魔法等非攻擊傷害不擲迴避與暴擊，
 * 打到玩家時只套用減傷。
 */
public final class CombatListener implements Listener {

    private final BossService boss;
    private final ProfileService profiles;
    private final Settings settings;
    private final Predicate<EntityDamageByEntityEvent> handledElsewhere;
    /** 世界模式自己的殺怪經驗（城市）；empty 表示用 progression.mob-xp。 */
    private volatile java.util.function.BiFunction<Player, LivingEntity, java.util.OptionalLong> killXp =
            (p, e) -> java.util.OptionalLong.empty();

    /** 設定依世界模式算的殺怪經驗（見 world-modes.modes.&lt;模式&gt;.kill-xp）。 */
    public void setKillXp(java.util.function.BiFunction<Player, LivingEntity, java.util.OptionalLong> f) {
        this.killXp = f == null ? (p, e) -> java.util.OptionalLong.empty() : f;
    }

    public CombatListener(BossService boss, ProfileService profiles, Settings settings) {
        this(boss, profiles, settings, e -> false);
    }

    /**
     * @param handledElsewhere 由其他整合結算的傷害（例如 EliteMobs 精英怪），這裡不再重複結算
     */
    public CombatListener(BossService boss, ProfileService profiles, Settings settings,
                          Predicate<EntityDamageByEntityEvent> handledElsewhere) {
        this.boss = boss;
        this.profiles = profiles;
        this.settings = settings;
        this.handledElsewhere = handledElsewhere;
    }

    /** 結算傷害（只在此處寫入 setDamage；Boss 的傷害記錄在 MONITOR 階段另行處理）。 */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        java.util.OptionalDouble skill = dev.foila.rpg.skill.SkillDamage.current();
        if (skill.isPresent()) {
            // 技能傷害已在施法時用核心公式結算（命中、暴擊、增減傷），這裡只寫回，不重擲
            event.setDamage(skill.getAsDouble());
            return;
        }
        Formulas formulas = profiles.formulas();
        Formulas.CombatRules rules = formulas.combat();

        Player attackerPlayer = attackingPlayer(event);
        DamageKind kind = DamageKind.fromCause(event.getCause().name());
        Combat.Plan plan = Combat.plan(attackerPlayer != null, victim instanceof Player, kind);
        if (plan == Combat.Plan.VANILLA || handledElsewhere.test(event)) {
            return;
        }

        Combat.Actor defender = victim instanceof Player p
                ? profiles.derived(p.getUniqueId()).map(Combat.Actor::of)
                .orElse(Combat.Actor.of(StatCalculator.empty(formulas)))
                : Combat.Actor.mob(rules);

        if (plan == Combat.Plan.REDUCTION_ONLY) {
            event.setDamage(Combat.reduceOnly(defender, event.getDamage()));
            return;
        }

        Combat.Actor attacker = attackerPlayer == null ? Combat.Actor.mob(rules)
                : profiles.derived(attackerPlayer.getUniqueId()).map(Combat.Actor::of)
                .orElse(Combat.Actor.of(StatCalculator.empty(formulas)));

        boolean ranged = event.getDamager() instanceof Projectile;
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        Combat.Outcome outcome = Combat.resolve(attacker, defender, rules,
                event.getDamage(), ranged, rnd.nextDouble(), rnd.nextDouble());
        if (!outcome.hit()) {
            event.setCancelled(true);
            return;
        }
        event.setDamage(outcome.damage());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBossDamaged(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim) || !boss.isBoss(victim.getUniqueId())) {
            return;
        }
        boss.onDamaged(victim, attackingPlayer(event), event.getFinalDamage());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        if (boss.isBoss(dead.getUniqueId())) {
            boss.onDeath(dead.getUniqueId());
            return;
        }
        Player killer = dead.getKiller();
        if (killer == null) {
            return;
        }
        java.util.OptionalLong byMode = killXp.apply(killer, dead);
        long xp = byMode.isPresent() ? byMode.getAsLong()
                : settings.mobXp().getOrDefault(dead.getType().name(), settings.defaultMobXp());
        if (xp > 0) {
            profiles.grantXp(killer, xp);
        }
    }

    private static Player attackingPlayer(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player p) {
            return p;
        }
        if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) {
            return p;
        }
        return null;
    }
}
