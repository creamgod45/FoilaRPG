package dev.foila.rpg.inventory;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

import java.util.logging.Logger;

/**
 * 觸發背包群組檢查的事件：換世界（含 teleportAsync 完成後、傳送門、重生到其他世界）、重生完成、登入。
 * 實際切換一律排到玩家自己的執行緒，由 {@link WorldInventoryService} 合併重複觸發。
 */
public final class WorldInventoryListener implements Listener {

    private final Plugin plugin;
    private final WorldInventoryService service;
    private final Logger log;

    public WorldInventoryListener(Plugin plugin, WorldInventoryService service, Logger log) {
        this.plugin = plugin;
        this.service = service;
        this.log = log;
    }

    public PaperLivePlayer wrap(Player p) {
        return new PaperLivePlayer(plugin, p, log);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        service.onJoin(wrap(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        service.sync(wrap(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPostRespawn(PlayerPostRespawnEvent event) {
        service.sync(wrap(event.getPlayer()));
    }

    /**
     * 跨世界的傳送（/back、/tpa、傳送門以外的插件傳送）：Folia 的 teleportAsync 有時在 PlayerChangedWorldEvent 之前
     * 玩家還沒放進新世界，所以傳送完成後再補一次檢查（重複觸發會被合併）。
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        if (event.getTo() == null || event.getFrom().getWorld() == null
                || event.getFrom().getWorld().equals(event.getTo().getWorld())) {
            return;
        }
        PaperLivePlayer p = wrap(event.getPlayer());
        p.runOnPlayerThreadLater(() -> service.sync(p), () -> {
        }, 5L);
    }
}
