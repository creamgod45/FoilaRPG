package dev.foila.rpg.skill.mode;

import dev.foila.rpg.config.SkillModeSettings;
import dev.foila.rpg.skill.SkillService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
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

    private final org.bukkit.plugin.Plugin plugin;
    private final SkillService skills;
    private final SkillModeInventory inv;
    private final SkillModeSettings settings;

    public SkillModeListener(org.bukkit.plugin.Plugin plugin, SkillService skills, SkillModeInventory inv,
                             SkillModeSettings settings) {
        this.plugin = plugin;
        this.skills = skills;
        this.inv = inv;
        this.settings = settings;
    }

    /** 在技能模式中，或在致命傷害到死亡之間（鎖住）：一律擋下所有動作。 */
    private boolean in(HumanEntity p) {
        return p instanceof Player && (inv.active(p.getUniqueId()) || locked.contains(p.getUniqueId()));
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

    /**
     * 技能模式中受到致命傷害：在這次傷害事件裡（原版處理死亡之前、同一個 tick）先結束技能模式、還原背包，
     * 接著原版才判定死亡，死亡掉落、墓碑插件、PvP／PvE 掉落規則看到的都是真正的背包，技能模式物品不會進墓碑或掉落。
     * 還原是同步做完的，中間沒有空檔讓玩家行動；保險起見從這裡到死亡事件結束（或撐過這一下，例如不死圖騰）
     * 期間玩家仍視為「鎖住」：不能下指令、用物品、移動、開介面、丟、撿、交易、換格。
     * 用 HIGHEST：在 MONITOR 之前，但其他插件已算好最後傷害（EliteMobs、MythicMobs 橋接）。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLethalDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player p && in(p)
                && DeathDrops.lethal(event.getFinalDamage(), p.getHealth(), p.getAbsorptionAmount())) {
            lock(p);
            skills.exitMode(p);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        Player p = event.getPlayer();
        DeathDrops<ItemStack> plan = inv.exitOnDeath(p, event.getDrops(), event.getKeepInventory());
        if (plan != null) {
            pendingDeaths.put(p.getUniqueId(), plan);
            skills.exitMode(p);
        }
    }

    /** 其他插件（墓碑、掉落規則）改過「保留背包」時補正掉落；死亡處理完，解除鎖定。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeathDone(PlayerDeathEvent event) {
        Player p = event.getPlayer();
        DeathDrops<ItemStack> plan = pendingDeaths.remove(p.getUniqueId());
        if (plan != null) {
            plan.last(event.getDrops(), inv.items()::isMarker, event.getKeepInventory());
        } else {
            event.getDrops().removeIf(inv.items()::isMarker);
        }
        locked.remove(p.getUniqueId());
    }

    private final java.util.Map<java.util.UUID, DeathDrops<ItemStack>> pendingDeaths =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 致命傷害到死亡之間的玩家（正常是同一個 tick 內，保險用）。 */
    private final java.util.Set<java.util.UUID> locked = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void lock(Player p) {
        java.util.UUID id = p.getUniqueId();
        locked.add(id);
        // 撐過這一下（不死圖騰、其他插件取消死亡）：下一個 tick 解鎖
        p.getScheduler().runDelayed(plugin, t -> locked.remove(id), () -> locked.remove(id), 2L);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMoveWhileLocked(org.bukkit.event.player.PlayerMoveEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId()) && event.hasChangedPosition()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHeldWhileLocked(org.bukkit.event.player.PlayerItemHeldEvent event) {
        if (locked.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuitUnlock(PlayerQuitEvent event) {
        locked.remove(event.getPlayer().getUniqueId());
        pendingDeaths.remove(event.getPlayer().getUniqueId());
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
        if (!in(event.getPlayer())) {
            return;
        }
        if (!locked.contains(event.getPlayer().getUniqueId()) && settings.allows(event.getMessage())) {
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
