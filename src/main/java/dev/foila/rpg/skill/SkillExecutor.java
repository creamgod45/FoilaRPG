package dev.foila.rpg.skill;

import dev.foila.rpg.api.event.FoilaSkillHitEvent;
import dev.foila.rpg.core.Combat;
import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.SkillEffect;
import dev.foila.rpg.core.SkillMath;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.service.ProfileService;
import dev.foila.rpg.vfx.VfxService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * 執行技能效果組件。
 *
 * <p>Folia 規則（設計文件「戰鬥與技能的 Folia 實作規則」）：
 * <ul>
 *   <li>技能本身在施法者的實體執行緒上執行（由技能模式的事件或指令觸發）。</li>
 *   <li>找目標只在施法者附近（半徑最多 32 格），對每個目標先用 {@code Bukkit.isOwnedByCurrentRegion} 確認；
 *       不屬於目前區域時改排進目標自己的實體排程器，不直接改動。</li>
 *   <li>區域效果（zone）用 RegionScheduler 排在效果位置所屬的區域執行緒上，每次觸發才在那裡找目標。</li>
 * </ul>
 */
public final class SkillExecutor {

    /** 被淨化移除的負面效果（原版鍵名）。 */
    private static final Set<String> HARMFUL = Set.of("slowness", "mining_fatigue", "instant_damage", "nausea",
            "blindness", "hunger", "weakness", "poison", "wither", "levitation", "unluck", "darkness", "infested",
            "oozing", "weaving", "wind_charged");

    private final Plugin plugin;
    private final ProfileService profiles;
    private final SkillService skills;
    private final Logger log;
    private volatile VfxService vfx;

    public SkillExecutor(Plugin plugin, ProfileService profiles, SkillService skills, Logger log) {
        this.plugin = plugin;
        this.profiles = profiles;
        this.skills = skills;
        this.log = log;
    }

    /** 技能特效（vfx.yml）；沒設定時只播放一個簡單的揮擊音效。 */
    public void setVfx(VfxService vfx) {
        this.vfx = vfx;
    }

    private boolean fx() {
        VfxService v = vfx;
        return v != null && v.enabled();
    }

    /** 啟動時檢查所有技能用到的藥水效果名稱都存在，回傳問題清單。 */
    public static List<String> validate(SkillTree tree) {
        List<String> problems = new ArrayList<>();
        for (SkillTree.Skill s : tree.all()) {
            if (s.active() == null) {
                continue;
            }
            for (SkillEffect e : s.active().effects()) {
                checkPotion(s.id(), e, problems);
                if (e instanceof SkillEffect.Zone z) {
                    z.effects().forEach(inner -> checkPotion(s.id(), inner, problems));
                }
            }
        }
        return problems;
    }

    private static void checkPotion(String skill, SkillEffect e, List<String> problems) {
        if (e instanceof SkillEffect.Potion p && potionType(p.effect()) == null) {
            problems.add("技能 " + skill + " 的藥水效果 " + p.effect() + " 不存在");
        }
    }

    static PotionEffectType potionType(String name) {
        return Registry.EFFECT.get(NamespacedKey.minecraft(name.toLowerCase(Locale.ROOT)));
    }

    /** 在施法者的實體執行緒上呼叫。 */
    public void execute(Player caster, SkillTree.Skill skill, StatCalculator.Result stats) {
        boolean fx = fx();
        if (fx) {
            vfx.cast(caster, skill);
        } else {
            caster.getWorld().playSound(caster.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.8f, 1.2f);
        }
        boolean[] beamed = {false};
        for (SkillEffect e : skill.active().effects()) {
            try {
                apply(caster, skill, e, stats, beamed);
            } catch (RuntimeException ex) {
                log.warning("技能 " + skill.id() + " 的效果 " + e.getClass().getSimpleName() + " 執行失敗：" + ex);
            }
        }
    }

    /** 單體技能的光束：打到目標就畫到目標身上，沒打到就畫到準心方塊或射程盡頭（看得出自己打偏）。一次施放只畫一次。 */
    private void beam(Player caster, SkillTree.Skill skill, SkillEffect.Target target, double range,
                      List<LivingEntity> hits, boolean[] beamed) {
        if (target != SkillEffect.Target.SINGLE || beamed[0] || !fx()) {
            return;
        }
        beamed[0] = true;
        Location end;
        if (!hits.isEmpty()) {
            LivingEntity t = hits.get(0);
            end = t.getLocation().add(0, t.getHeight() * 0.55, 0);
        } else {
            Location eye = caster.getEyeLocation();
            Vector dir = eye.getDirection().normalize();
            RayTraceResult r = caster.getWorld().rayTraceBlocks(eye, dir, range);
            end = r != null ? r.getHitPosition().toLocation(caster.getWorld()) : eye.clone().add(dir.multiply(range));
        }
        vfx.beam(caster, skill, end);
    }

    private void apply(Player caster, SkillTree.Skill skill, SkillEffect e, StatCalculator.Result stats,
                       boolean[] beamed) {
        switch (e) {
            case SkillEffect.Damage d -> {
                List<LivingEntity> targets = enemies(caster, d.target(), d.radius(), d.range());
                beam(caster, skill, d.target(), d.range(), targets, beamed);
                for (LivingEntity t : targets) {
                    hit(caster, skill, t, d, stats);
                }
            }
            case SkillEffect.Heal h -> {
                for (Player ally : allies(caster, h.target(), h.radius())) {
                    runOn(ally, () -> {
                        if (heal(ally, h, stats) && fx()) {
                            vfx.ally(skill, caster.getUniqueId(), ally);
                        }
                    });
                }
            }
            case SkillEffect.Dash d -> {
                Vector dir = caster.getLocation().getDirection().setY(0);
                if (dir.lengthSquared() < 1e-6) {
                    dir = new Vector(0, 0, 0);
                } else {
                    dir.normalize();
                }
                caster.setVelocity(dir.multiply(d.power()).setY(d.up()));
                if (fx()) {
                    vfx.dash(skill, caster);
                }
            }
            case SkillEffect.Potion p -> {
                PotionEffectType type = potionType(p.effect());
                if (type == null) {
                    return;
                }
                PotionEffect effect = new PotionEffect(type, p.seconds() * 20, p.amplifier());
                if (p.target() == SkillEffect.Target.SELF || p.target() == SkillEffect.Target.ALLIES) {
                    for (LivingEntity t : allies(caster, p.target(), p.radius())) {
                        runOn(t, () -> {
                            t.addPotionEffect(effect);
                            if (fx()) {
                                vfx.ally(skill, caster.getUniqueId(), t);
                            }
                        });
                    }
                } else {
                    List<LivingEntity> targets = enemies(caster, p.target(), p.radius(), p.range());
                    beam(caster, skill, p.target(), p.range(), targets, beamed);
                    for (LivingEntity t : targets) {
                        runOn(t, () -> {
                            if (!Double.isNaN(fireHit(caster, skill, t, FoilaSkillHitEvent.Effect.DEBUFF, false, 0, p.effect()))) {
                                t.addPotionEffect(effect);
                                if (fx()) {
                                    vfx.debuff(skill, caster.getUniqueId(), t);
                                }
                            }
                        });
                    }
                }
            }
            case SkillEffect.Buff b -> {
                for (Player ally : allies(caster, b.target(), b.radius())) {
                    skills.addBuff(ally, skill.id(), b.modifier(), b.seconds());
                    if (fx()) {
                        runOn(ally, () -> vfx.ally(skill, caster.getUniqueId(), ally));
                    }
                }
            }
            case SkillEffect.Projectile p -> shoot(caster, skill, p);
            case SkillEffect.Zone z -> zone(caster, skill, z, stats);
            case SkillEffect.Taunt t -> {
                for (LivingEntity mob : enemies(caster, SkillEffect.Target.AREA, t.radius(), t.radius())) {
                    if (mob instanceof Mob m) {
                        runOn(m, () -> {
                            if (!Double.isNaN(fireHit(caster, skill, m, FoilaSkillHitEvent.Effect.TAUNT, false, 0, null))) {
                                m.setTarget(caster);
                                if (fx()) {
                                    vfx.debuff(skill, caster.getUniqueId(), m);
                                }
                            }
                        });
                    }
                }
            }
            case SkillEffect.Restore r -> skills.restore(caster, r.amount());
            case SkillEffect.Cleanse c -> {
                for (Player ally : allies(caster, c.target(), c.radius())) {
                    runOn(ally, () -> {
                        cleanse(ally);
                        if (fx()) {
                            vfx.ally(skill, caster.getUniqueId(), ally);
                        }
                    });
                }
            }
        }
    }

    // ---- 傷害與治療 ----

    private void hit(Player caster, SkillTree.Skill skill, LivingEntity target, SkillEffect.Damage d,
                     StatCalculator.Result stats) {
        Formulas formulas = profiles.formulas();
        double scale = switch (d.scale()) {
            case ATK -> stats.derived(DerivedStat.ATK);
            case MATK -> stats.derived(DerivedStat.MATK);
            case HP -> stats.derived(DerivedStat.HP);
            case NONE -> 0.0;
        };
        double base = scale * d.multiplier() + d.flat();
        Combat.Actor attacker = Combat.Actor.of(stats);
        StatCalculator.Result defStats = target instanceof Player p ? profiles.derived(p.getUniqueId()).orElse(null) : null;
        Combat.Actor defender = defStats != null ? Combat.Actor.of(defStats) : Combat.Actor.mob(formulas.combat());
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        Combat.Outcome o = Combat.resolve(attacker, defender, formulas.combat(), base, false,
                rnd.nextDouble(), rnd.nextDouble());
        if (!o.hit()) {
            if (fx()) {
                runOn(target, () -> vfx.miss(skill, caster.getUniqueId(), target));
            }
            return;
        }
        double dmg = o.damage();
        if (d.magic() && defStats != null) {
            dmg *= 1.0 - SkillMath.magicReduction(defStats.derived(DerivedStat.MDEF));
        }
        final double rolledDamage = dmg;
        runOn(target, () -> {
            double finalDamage = fireHit(caster, skill, target, FoilaSkillHitEvent.Effect.DAMAGE, d.magic(),
                    rolledDamage, null);
            if (Double.isNaN(finalDamage)) {
                return;
            }
            SkillDamage.deal(target, caster, finalDamage, d.magic());
            skills.onSkillHit(caster);
            if (fx()) {
                vfx.hit(skill, caster.getUniqueId(), target, o.crit());
            }
        });
    }

    private static boolean heal(Player ally, SkillEffect.Heal h, StatCalculator.Result casterStats) {
        AttributeInstance max = ally.getAttribute(Attribute.MAX_HEALTH);
        double maxHp = max == null ? 20 : max.getValue();
        double scale = switch (h.scale()) {
            case ATK -> casterStats.derived(DerivedStat.ATK);
            case MATK -> casterStats.derived(DerivedStat.MATK);
            case HP -> maxHp;
            case NONE -> 0.0;
        };
        double amount = scale * h.multiplier() + h.flat();
        if (amount <= 0 || ally.isDead()) {
            return false;
        }
        ally.setHealth(Math.min(maxHp, ally.getHealth() + amount));
        return true;
    }

    private static void cleanse(Player ally) {
        for (PotionEffect pe : new ArrayList<>(ally.getActivePotionEffects())) {
            if (HARMFUL.contains(pe.getType().getKey().getKey())) {
                ally.removePotionEffect(pe.getType());
            }
        }
    }

    private void shoot(Player caster, SkillTree.Skill skill, SkillEffect.Projectile p) {
        Vector forward = caster.getEyeLocation().getDirection().normalize();
        for (int i = 0; i < p.count(); i++) {
            double angle = p.count() == 1 ? 0 : -p.spread() / 2 + p.spread() * i / (p.count() - 1);
            Vector dir = forward.clone().rotateAroundY(Math.toRadians(angle)).multiply(p.speed());
            Arrow arrow = caster.launchProjectile(Arrow.class, dir);
            arrow.setPickupStatus(AbstractArrow.PickupStatus.DISALLOWED);
            arrow.setDamage(arrow.getDamage() * p.multiplier());
            arrow.setCritical(true);
            if (fx()) {
                vfx.arrow(skill, caster.getUniqueId(), arrow);
            }
        }
    }

    // ---- 區域效果 ----

    private void zone(Player caster, SkillTree.Skill skill, SkillEffect.Zone z, StatCalculator.Result stats) {
        Location center;
        if (z.atTarget()) {
            Block b = caster.getTargetBlockExact((int) Math.ceil(z.range()));
            center = b == null ? caster.getLocation().add(caster.getLocation().getDirection().multiply(z.range()))
                    : b.getLocation().add(0.5, 1.0, 0.5);
        } else {
            center = caster.getLocation();
        }
        Location at = center.clone();
        UUID casterId = caster.getUniqueId();
        long delayTicks = Math.max(1, Math.round(z.delay() * 20));
        long periodTicks = Math.max(1, Math.round(z.interval() * 20));
        int pulses = z.duration() <= 0 ? 1 : (int) Math.max(1, Math.floor(z.duration() / z.interval()));
        int[] left = {pulses};
        if (fx()) {
            vfx.zoneStart(skill, casterId, at, z.radius(), delayTicks);
        }
        Bukkit.getRegionScheduler().runAtFixedRate(plugin, at, task -> {
            if (left[0]-- <= 0) {
                task.cancel();
                return;
            }
            Player owner = Bukkit.getPlayer(casterId);
            if (owner == null) {
                task.cancel();
                return;
            }
            if (fx()) {
                vfx.zonePulse(skill, casterId, at, z.radius(), left[0] <= 0);
            }
            pulse(owner, skill, at, z, stats);
        }, delayTicks, periodTicks);
    }

    /** 在效果位置的區域執行緒上執行；施法者可能在別的區域，所以只讀它的 UUID 與事先取好的數值。 */
    private void pulse(Player caster, SkillTree.Skill skill, Location at, SkillEffect.Zone z, StatCalculator.Result stats) {
        Collection<Entity> near = nearby(at, z.radius());
        for (SkillEffect inner : z.effects()) {
            for (Entity e : near) {
                if (!(e instanceof LivingEntity le) || le.isDead()) {
                    continue;
                }
                boolean ally = le instanceof Player;
                boolean enemy = !ally && isEnemy(le, caster);
                switch (inner) {
                    case SkillEffect.Damage d -> {
                        if (enemy) {
                            zoneHit(caster, skill, le, d, stats);
                        }
                    }
                    case SkillEffect.Heal h -> {
                        if (le instanceof Player p) {
                            heal(p, h, stats);
                        }
                    }
                    case SkillEffect.Potion p -> {
                        boolean forAllies = p.target() == SkillEffect.Target.ALLIES || p.target() == SkillEffect.Target.SELF;
                        PotionEffectType type = potionType(p.effect());
                        if (type != null && (forAllies ? ally : enemy) && (forAllies
                                || !Double.isNaN(fireHit(caster, skill, le, FoilaSkillHitEvent.Effect.DEBUFF, false, 0, p.effect())))) {
                            le.addPotionEffect(new PotionEffect(type, p.seconds() * 20, p.amplifier()));
                            if (!forAllies && fx()) {
                                vfx.debuff(skill, caster.getUniqueId(), le);
                            }
                        }
                    }
                    case SkillEffect.Buff b -> {
                        if (le instanceof Player p) {
                            skills.addBuff(p, "zone", b.modifier(), b.seconds());
                        }
                    }
                    case SkillEffect.Cleanse c -> {
                        if (le instanceof Player p) {
                            cleanse(p);
                        }
                    }
                    default -> {
                    }
                }
            }
        }
    }

    /**
     * 區域效果的傷害：施法者不一定在這個區域執行緒上，所以不能把施法者當作傷害來源直接呼叫
     * {@code damage(x, caster)}（會讀寫施法者的狀態）。傷害已經在這裡算好，以魔法傷害（無來源實體）結算，
     * 仇恨與擊殺歸屬不計給施法者。
     */
    private void zoneHit(Player caster, SkillTree.Skill skill, LivingEntity target, SkillEffect.Damage d,
                         StatCalculator.Result stats) {
        double scale = switch (d.scale()) {
            case ATK -> stats.derived(DerivedStat.ATK);
            case MATK -> stats.derived(DerivedStat.MATK);
            case HP -> stats.derived(DerivedStat.HP);
            case NONE -> 0.0;
        };
        double base = scale * d.multiplier() + d.flat();
        Formulas formulas = profiles.formulas();
        StatCalculator.Result defStats = target instanceof Player p ? profiles.derived(p.getUniqueId()).orElse(null) : null;
        Combat.Actor defender = defStats != null ? Combat.Actor.of(defStats) : Combat.Actor.mob(formulas.combat());
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        Combat.Outcome o = Combat.resolve(Combat.Actor.of(stats), defender, formulas.combat(), base, false,
                rnd.nextDouble(), rnd.nextDouble());
        if (!o.hit()) {
            return;
        }
        double dmg = o.damage();
        if (defStats != null) {
            dmg *= 1.0 - SkillMath.magicReduction(defStats.derived(DerivedStat.MDEF));
        }
        dmg = fireHit(caster, skill, target, FoilaSkillHitEvent.Effect.DAMAGE, true, dmg, null);
        if (Double.isNaN(dmg)) {
            return;
        }
        if (Bukkit.isOwnedByCurrentRegion(caster)) {
            SkillDamage.deal(target, caster, dmg, true);
        } else {
            SkillDamage.dealSourceless(target, dmg);
        }
        if (fx()) {
            vfx.hit(skill, caster.getUniqueId(), target, o.crit());
        }
    }

    // ---- 目標 ----

    private List<LivingEntity> enemies(Player caster, SkillEffect.Target target, double radius, double range) {
        List<LivingEntity> out = new ArrayList<>();
        switch (target) {
            case SINGLE -> {
                RayTraceResult r = caster.getWorld().rayTraceEntities(caster.getEyeLocation(),
                        caster.getEyeLocation().getDirection(), range, 0.6,
                        e -> e instanceof LivingEntity le && isEnemy(le, caster));
                if (r != null && r.getHitEntity() instanceof LivingEntity le) {
                    out.add(le);
                }
            }
            case AREA, CONE -> {
                Vector look = caster.getLocation().getDirection().setY(0);
                boolean cone = target == SkillEffect.Target.CONE && look.lengthSquared() > 1e-6;
                if (cone) {
                    look.normalize();
                }
                for (Entity e : nearby(caster.getLocation(), radius)) {
                    if (!(e instanceof LivingEntity le) || !isEnemy(le, caster)) {
                        continue;
                    }
                    if (cone) {
                        Vector to = le.getLocation().toVector().subtract(caster.getLocation().toVector()).setY(0);
                        if (to.lengthSquared() > 1e-6 && to.normalize().dot(look) < Math.cos(Math.toRadians(45))) {
                            continue;
                        }
                    }
                    out.add(le);
                }
            }
            default -> {
            }
        }
        return out;
    }

    private List<Player> allies(Player caster, SkillEffect.Target target, double radius) {
        List<Player> out = new ArrayList<>();
        out.add(caster);
        if (target == SkillEffect.Target.ALLIES) {
            for (Entity e : nearby(caster.getLocation(), radius)) {
                if (e instanceof Player p && !p.equals(caster)) {
                    out.add(p);
                }
            }
        }
        return out;
    }

    /** 半徑內的實體；只查目前區域擁有的範圍，查不到（跨區域）時當作沒有。 */
    private static Collection<Entity> nearby(Location at, double radius) {
        try {
            return at.getWorld().getNearbyEntities(at, radius, radius, radius,
                    e -> e.getLocation().distanceSquared(at) <= radius * radius);
        } catch (IllegalStateException ex) {
            return List.of();
        }
    }

    /**
     * 敵人：敵對生物，以及正在攻擊施法者的生物。
     * 技能目前不打玩家（PvE 為主；決鬥場的 PvP 技能之後另外處理），玩家都算隊友。
     */
    private static boolean isEnemy(LivingEntity e, Player caster) {
        if (e.equals(caster) || e instanceof Player || e instanceof ArmorStand || e.isDead() || e.isInvulnerable()) {
            return false;
        }
        if (e instanceof Enemy) {
            return true;
        }
        return e instanceof Mob m && caster.equals(m.getTarget());
    }

    /**
     * 觸發 {@link FoilaSkillHitEvent}（必須在目標的區域執行緒上呼叫），讓 Boss 腳本等監聽者取消或改寫這次效果。
     *
     * @return 監聽者改寫後的傷害；被取消時回傳 {@link Double#NaN}。沒有監聽者時直接回傳原傷害，不建立事件。
     */
    static double fireHit(Player caster, SkillTree.Skill skill, LivingEntity target, FoilaSkillHitEvent.Effect effect,
                          boolean magic, double damage, String potion) {
        if (FoilaSkillHitEvent.getHandlerList().getRegisteredListeners().length == 0) {
            return damage;
        }
        Player owned = Bukkit.isOwnedByCurrentRegion(caster) ? caster : null;
        FoilaSkillHitEvent event = new FoilaSkillHitEvent(owned, caster.getUniqueId(), target, skill.id(),
                skill.classId(), skill.branch(), skill.active() == null ? Set.of() : skill.active().tags(),
                effect, magic, damage, potion);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled() ? Double.NaN : event.getDamage();
    }

    /** 目標屬於目前區域就直接做，否則排進目標自己的實體排程器。 */
    private void runOn(Entity target, Runnable action) {
        if (Bukkit.isOwnedByCurrentRegion(target)) {
            action.run();
        } else {
            target.getScheduler().run(plugin, t -> action.run(), null);
        }
    }
}
