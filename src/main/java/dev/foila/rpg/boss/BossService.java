package dev.foila.rpg.boss;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.BossRules;
import dev.foila.rpg.service.AttributeApplier;
import dev.foila.rpg.service.ProfileService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 第一隻 Boss（荒野裂爪）的生成、傷害記錄、狂暴與獎勵。
 *
 * <p>生成用 RegionScheduler（在目標位置所屬區域執行緒上建立實體）；
 * 傷害與死亡事件本身已在 Boss 的區域執行緒上觸發，可直接操作 Boss。
 * 戰鬥狀態只存在記憶體，伺服器重啟後 Boss 會消失（MVP 不持久化）。
 */
public final class BossService {

    private static final class Fight {
        final Map<UUID, Double> damage = new ConcurrentHashMap<>();
        volatile boolean enraged;
    }

    private final Plugin plugin;
    private final Settings.BossSettings cfg;
    private final ProfileService profiles;
    private final AttributeApplier applier;
    private final Map<UUID, Fight> fights = new ConcurrentHashMap<>();

    public BossService(Plugin plugin, Settings.BossSettings cfg, ProfileService profiles, AttributeApplier applier) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.profiles = profiles;
        this.applier = applier;
    }

    public boolean isBoss(UUID entityId) {
        return fights.containsKey(entityId);
    }

    public boolean hasActiveBoss() {
        return !fights.isEmpty();
    }

    /** 在設定的位置生成 Boss。回傳 false 表示世界不存在或設定停用。 */
    public boolean spawn() {
        if (!cfg.enabled()) {
            return false;
        }
        World world = Bukkit.getWorld(cfg.world());
        if (world == null) {
            return false;
        }
        Location loc = new Location(world, cfg.x(), cfg.y(), cfg.z());
        Bukkit.getRegionScheduler().execute(plugin, loc, () -> {
            Entity e = world.spawnEntity(loc, EntityType.valueOf(cfg.entityType()));
            if (e instanceof LivingEntity boss) {
                setup(boss);
            }
        });
        return true;
    }

    private void setup(LivingEntity boss) {
        boss.customName(Component.text(cfg.name(), NamedTextColor.DARK_RED));
        boss.setCustomNameVisible(true);
        boss.setRemoveWhenFarAway(false);
        AttributeInstance maxHealth = boss.getAttribute(Attribute.MAX_HEALTH);
        if (maxHealth != null) {
            maxHealth.setBaseValue(cfg.maxHealth());
        }
        AttributeInstance attack = boss.getAttribute(Attribute.ATTACK_DAMAGE);
        if (attack != null) {
            attack.setBaseValue(cfg.attackDamage());
        }
        boss.setHealth(cfg.maxHealth());
        fights.put(boss.getUniqueId(), new Fight());
    }

    /**
     * 玩家對 Boss 造成傷害（在 Boss 的區域執行緒上呼叫）。
     * 達到狂暴門檻時追加攻擊加成，且只觸發一次。
     */
    public void onDamaged(LivingEntity boss, Player attacker, double finalDamage) {
        Fight fight = fights.get(boss.getUniqueId());
        if (fight == null) {
            return;
        }
        if (attacker != null) {
            fight.damage.merge(attacker.getUniqueId(), finalDamage, Double::sum);
        }
        double maxHealth = boss.getAttribute(Attribute.MAX_HEALTH) == null
                ? cfg.maxHealth() : boss.getAttribute(Attribute.MAX_HEALTH).getValue();
        double remaining = boss.getHealth() - finalDamage;
        if (BossRules.shouldEnrage(remaining, maxHealth, cfg.enrageThreshold(), fight.enraged)) {
            fight.enraged = true;
            AttributeInstance attack = boss.getAttribute(Attribute.ATTACK_DAMAGE);
            if (attack != null) {
                attack.addModifier(new AttributeModifier(
                        applier.key("boss_enrage"),
                        cfg.enrageDamageMultiplier() - 1.0,
                        AttributeModifier.Operation.ADD_SCALAR));
            }
            broadcast(Component.text(cfg.name() + " 進入狂暴狀態！", NamedTextColor.RED));
        }
    }

    /** Boss 死亡（在 Boss 的區域執行緒上呼叫）：依傷害比例發放經驗。 */
    public void onDeath(UUID bossId) {
        Fight fight = fights.remove(bossId);
        if (fight == null) {
            return;
        }
        Map<UUID, Long> rewards = BossRules.splitReward(fight.damage, cfg.rewardXp());
        broadcast(Component.text(cfg.name() + " 已被擊敗！", NamedTextColor.GOLD));
        for (Map.Entry<UUID, Long> e : rewards.entrySet()) {
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null) {
                profiles.grantXp(p, e.getValue());
            }
        }
    }

    public void shutdown() {
        fights.clear();
    }

    private void broadcast(Component message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.getScheduler().run(plugin, t -> p.sendMessage(message), null);
        }
    }
}
