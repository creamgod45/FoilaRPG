package dev.foila.rpg.skill;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;

/**
 * 技能模式的操作（設計文件「施放方式」）：
 * <ul>
 *   <li>按副手鍵（F）切換技能模式；蹲下時按 F 仍是原版的交換主副手。</li>
 *   <li>技能模式中按快捷欄 1 到 8 施放技能列對應的技能。進入時固定選在第 9 格（技能模式物品），
 *       每次按鍵都取消換格，所以同一個鍵可以一直按（舊版選在第 4 格時按 4 沒反應的問題）。</li>
 *   <li>換世界、死亡、下線時回到一般模式並還原背包（見 {@code SkillModeListener}）。</li>
 *   <li>skill-system.ignore-gamemodes 的遊戲模式（預設創造、觀察者）不偵測 F，換到這些模式時回到一般模式。</li>
 * </ul>
 * 這些事件都在玩家所屬的區域執行緒上觸發，技能直接在這裡施放。
 */
public final class SkillListener implements Listener {

    private final SkillService skills;

    public SkillListener(SkillService skills) {
        this.skills = skills;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        skills.onJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        skills.onQuit(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player p = event.getPlayer();
        if (p.isSneaking() || !skills.allowedIn(p)) {
            return;
        }
        event.setCancelled(true);
        skills.toggleMode(p);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        Player p = event.getPlayer();
        int slot = event.getNewSlot();
        if (!skills.inMode(p.getUniqueId())) {
            return;
        }
        // 技能模式中一律取消換格：遊戲端會回到第 9 格，下次按同一個鍵一樣會送出換格
        event.setCancelled(true);
        if (slot >= dev.foila.rpg.core.PlayerProfile.Snapshot.LOADOUT_SLOTS) {
            return;
        }
        SkillService.CastResult r = skills.cast(p, slot);
        String msg = switch (r) {
            case OK, GLOBAL_COOLDOWN -> null;
            case NOT_IN_ALLOWED_WORLD -> "這個世界不能使用技能";
            case NO_CLASS -> "請先選擇職業：/foila class";
            case EMPTY_SLOT -> "技能列第 " + (slot + 1) + " 格是空的：/foila bind " + (slot + 1) + " <技能>";
            case NOT_LEARNED -> "這個技能還沒學會或不能施放";
            case ON_COOLDOWN -> "冷卻中";
            case NOT_ENOUGH_RESOURCE -> "資源不足";
            case DISABLED -> "技能系統未啟用";
        };
        if (msg != null) {
            p.sendActionBar(Component.text(msg, NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (!skills.settings().gameModeAllowed(event.getNewGameMode().name())) {
            skills.exitMode(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        if (!skills.allowedIn(event.getPlayer())) {
            skills.exitMode(event.getPlayer());
        }
    }

    /** 死亡前就應該已經離開（SkillModeListener）；這裡只是保險，清掉技能狀態。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        skills.exitMode(event.getPlayer());
    }

    /** 怒氣：造成或受到傷害時累積。只記錄，不改傷害。不能用技能的世界（例如城市）不累積。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player victim && event.getFinalDamage() > 0 && skills.allowedIn(victim)) {
            skills.onDamageTaken(victim.getUniqueId(), event.getFinalDamage());
        }
        if (event instanceof EntityDamageByEntityEvent byEntity && SkillDamage.current().isEmpty()) {
            Player attacker = byEntity.getDamager() instanceof Player p ? p
                    : byEntity.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player q ? q : null;
            if (attacker != null && !attacker.equals(event.getEntity()) && skills.allowedIn(attacker)) {
                skills.onDamageDealt(attacker.getUniqueId());
            }
        }
    }
}
