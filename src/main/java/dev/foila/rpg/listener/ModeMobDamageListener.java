package dev.foila.rpg.listener;

import dev.foila.rpg.core.ModeProfile;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 怪物打玩家的傷害倍率（{@code world-modes.modes.<模式>.mob-damage-multiplier}）。
 *
 * <p>在 HIGHEST 階段、其他結算（核心戰鬥、MythicMobs 橋接）之後，把怪物對玩家的傷害乘上玩家所在世界模式的倍率。
 * 城市的最大生命是 100，原版怪的傷害照 20 血設計，所以城市預設 ×5。
 *
 * <p>不放大：玩家（含玩家的寵物、玩家射的箭）造成的傷害；EliteMobs 精英怪（傷害由它自己的等級決定）；
 * CityGen 拿槍 NPC 的子彈（CityGen 已經用 survival.health-scale 放大過，PDC 有 {@code citygen:npc_gun}）。
 */
public final class ModeMobDamageListener implements Listener {

    private static final NamespacedKey CITYGEN_GUN = NamespacedKey.fromString("citygen:npc_gun");

    private final Function<String, ModeProfile> profileOfWorld;
    private final Predicate<EntityDamageByEntityEvent> excluded;

    /**
     * @param profileOfWorld 世界名稱 → 該世界的模式規則
     * @param excluded       不放大的傷害（例如 EliteMobs 精英怪）
     */
    public ModeMobDamageListener(Function<String, ModeProfile> profileOfWorld,
                                 Predicate<EntityDamageByEntityEvent> excluded) {
        this.profileOfWorld = profileOfWorld;
        this.excluded = excluded == null ? e -> false : excluded;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        double mult = profileOfWorld.apply(victim.getWorld().getName()).mobDamage();
        if (mult == 1.0) {
            return;
        }
        Entity source = source(event.getDamager());
        if (!(source instanceof LivingEntity mob) || mob instanceof Player) {
            return;
        }
        if (mob instanceof Tameable t && t.getOwnerUniqueId() != null) {
            return;
        }
        if (CITYGEN_GUN != null && mob.getPersistentDataContainer().has(CITYGEN_GUN, PersistentDataType.STRING)) {
            return;
        }
        if (excluded.test(event)) {
            return;
        }
        event.setDamage(scaled(event.getDamage(), mult));
    }

    /** 放大後的傷害（倍率不合理時不變）。 */
    static double scaled(double damage, double mult) {
        if (!(mult > 0) || Double.isInfinite(mult) || !(damage > 0)) {
            return damage;
        }
        return damage * mult;
    }

    /** 真正出手的實體：投射物看射手，點燃的 TNT 看點火的，藥水雲與喚魔者尖牙看施放者。 */
    private static Entity source(Entity damager) {
        if (damager instanceof Projectile p) {
            return p.getShooter() instanceof Entity e ? e : null;
        }
        if (damager instanceof TNTPrimed t) {
            return t.getSource();
        }
        if (damager instanceof AreaEffectCloud c) {
            return c.getSource() instanceof Entity e ? e : null;
        }
        if (damager instanceof EvokerFangs f) {
            return f.getOwner();
        }
        return damager;
    }
}
