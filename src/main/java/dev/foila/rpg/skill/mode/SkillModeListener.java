package dev.foila.rpg.skill.mode;

import dev.foila.rpg.config.SkillModeSettings;
import dev.foila.rpg.skill.SkillService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * 技能模式中的限制與保護（背包本身見 {@link SkillModeInventory}）：
 * <ul>
 *   <li>不能撿東西（物品、箭）、丟東西、點或拖背包裡的東西、開任何介面（箱子、交易、插件選單）、
 *       右鍵實體（村民交易、物品展示框、盔甲座）、使用指令（白名單與 /foila skillmode 除外）。</li>
 *   <li>按 F（蹲下也一樣）一律是離開技能模式，不會交換主副手、也不會觸發 Shift+F 選單。</li>
 *   <li>下線、跨世界傳送、換世界、換到不用技能的遊戲模式時先還原背包，再讓其他插件（背包分組等）處理。</li>
 *   <li>受到致命傷害時先還原背包，死亡掉落才會是真正的物品；死亡事件仍在模式中（直接設 0 血）時補做並修正掉落。</li>
 *   <li>技能模式物品在任何其他地方出現（掉在地上、被拿到別的介面）都直接移除。</li>
 * </ul>
 */
public final class SkillModeListener implements Listener {

    private final SkillService skills;
    private final SkillModeInventory inv;
    private final SkillModeSettings settings;

    public SkillModeListener(SkillService skills, SkillModeInventory inv, SkillModeSettings settings) {
        this.skills = skills;
        this.inv = inv;
        this.settings = settings;
    }

    private boolean in(HumanEntity p) {
        return p instanceof Player && inv.active(p.getUniqueId());
    }

    // ---- 登入、下線、換世界 ----

    /** 最早處理：上次沒正常離開的背包先還原，背包分組等其他插件看到的才是真正的背包。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        inv.recover(event.getPlayer(), "登入");
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        skills.exitMode(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!in(event.getPlayer()) || event.getTo() == null || event.getFrom().getWorld() == null
                || event.getFrom().getWorld().equals(event.getTo().getWorld())) {
            return;
        }
        skills.exitMode(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        if (in(event.getPlayer())) {
            skills.exitMode(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent event) {
        if (in(event.getPlayer()) && !skills.settings().gameModeAllowed(event.getNewGameMode().name())) {
            skills.exitMode(event.getPlayer());
        }
    }

    // ---- 死亡 ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLethalDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player p && in(p)
                && event.getFinalDamage() >= p.getHealth() + p.getAbsorptionAmount()) {
            skills.exitMode(p);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        Player p = event.getPlayer();
        if (inv.exitOnDeath(p, event.getDrops(), event.getKeepInventory())) {
            skills.exitMode(p);
        }
    }

    // ---- 模式中的限制 ----

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
            skills.exitMode(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player p && in(p)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAttemptPickup(org.bukkit.event.player.PlayerAttemptPickupItemEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
            event.setFlyAtPlayer(false);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickupArrow(org.bukkit.event.player.PlayerPickupArrowEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
        } else if (inv.items().isMarker(event.getItemDrop().getItemStack())) {
            event.getItemDrop().remove();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (in(event.getWhoClicked())) {
            event.setCancelled(true);
            return;
        }
        // 不在模式中卻拿著技能模式物品（不該發生）：移除
        if (inv.items().isMarker(event.getCurrentItem())) {
            event.setCancelled(true);
            event.setCurrentItem(null);
        }
        if (inv.items().isMarker(event.getCursor())) {
            event.setCancelled(true);
            event.getView().setCursor(null);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (in(event.getWhoClicked())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onOpen(InventoryOpenEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
            if (event.getPlayer() instanceof Player p) {
                p.sendActionBar(Component.text("技能模式中不能開介面，按 F 離開", NamedTextColor.RED));
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (!in(event.getPlayer())) {
            return;
        }
        // 技能模式物品本身不能用（知識之書右鍵會被吃掉）；對方塊右鍵開箱子等由開介面事件擋
        if (inv.items().isMarker(event.getItem())) {
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
            if (event.getAction().isRightClick()) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        if (in(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!in(event.getPlayer()) || settings.allows(event.getMessage())) {
            return;
        }
        event.setCancelled(true);
        event.getPlayer().sendMessage(Component.text("技能模式中不能使用指令，按 F 離開技能模式", NamedTextColor.RED));
    }

    /** 技能模式物品不會出現在地上（死亡掉落、被丟出、被其他方式生成）。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onItemSpawn(ItemSpawnEvent event) {
        Item item = event.getEntity();
        if (inv.items().isMarker(item.getItemStack())) {
            event.setCancelled(true);
        }
    }
}
