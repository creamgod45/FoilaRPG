package dev.foila.rpg.client;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;

import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * F3+F4 遊戲模式切換器：有 {@link GameModeSwitcherSettings#PERMISSION} 的非 OP 玩家，遊戲端會收到 OP 等級 2，
 * 因此可以開啟切換器。這只是遊戲端的顯示，伺服器不會因此把玩家當成 OP。
 *
 * <p>伺服器端：Folia 26.3 處理切換請求時，要求真的 OP 或 {@code minecraft.command.gamemode}，
 * 通過後以原因 GAMEMODE_SWITCHER 觸發 PlayerGameModeChangeEvent。所以玩家還需要 minecraft.command.gamemode 才能真的切換。
 *
 * <p>重送時機：登入、換世界、重生（原版這三個時候會把等級重送成真正的等級）、LuckPerms 權限重新計算，
 * 以及每隔 resync-seconds 秒的檢查。所有讀權限與送封包的動作都在玩家自己的 EntityScheduler 上執行（Folia 規則）。
 */
public final class GameModeSwitcherService implements Listener {

    /** 等原版在登入、重生、換世界時送完自己的等級後再送，避免被蓋掉。 */
    private static final long AFTER_VANILLA_TICKS = 2L;

    private final Plugin plugin;
    private final GameModeSwitcherSettings settings;
    private final Logger log;
    private final Set<UUID> granted = ConcurrentHashMap.newKeySet();

    public GameModeSwitcherService(Plugin plugin, GameModeSwitcherSettings settings, Logger log) {
        this.plugin = plugin;
        this.settings = settings;
        this.log = log;
    }

    /** 註冊監聽器與定期檢查，並處理目前線上的玩家。在啟動時或全域區域執行緒上呼叫。 */
    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        int every = settings.resyncSeconds();
        if (every > 0) {
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> refreshAll(), every * 20L, every * 20L);
        }
        refreshAll();
    }

    public void refreshAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            refresh(p, 1L);
        }
    }

    /** 任何執行緒都可以呼叫；實際判斷在玩家的 EntityScheduler 上執行。 */
    public void refresh(Player player, long delayTicks) {
        player.getScheduler().runDelayed(plugin, t -> apply(player), null, Math.max(1L, delayTicks));
    }

    /** 只能在玩家自己的執行緒上呼叫。 */
    private void apply(Player player) {
        if (!player.isOnline()) {
            granted.remove(player.getUniqueId());
            return;
        }
        UUID id = player.getUniqueId();
        OpLevelPolicy.Decision d = OpLevelPolicy.decide(settings.enabled(), player.isOp(),
                player.hasPermission(GameModeSwitcherSettings.PERMISSION), granted.contains(id));
        if (d.grantedAfter()) {
            granted.add(id);
        } else {
            granted.remove(id);
        }
        OptionalInt level = d.levelToSend();
        if (level.isPresent()) {
            try {
                player.sendOpLevel((byte) level.getAsInt());
            } catch (RuntimeException ex) {
                log.log(Level.WARNING, "送給 " + player.getName() + " 的 OP 等級失敗", ex);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        refresh(event.getPlayer(), AFTER_VANILLA_TICKS);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        refresh(event.getPlayer(), AFTER_VANILLA_TICKS);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        refresh(event.getPlayer(), AFTER_VANILLA_TICKS);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        granted.remove(event.getPlayer().getUniqueId());
    }
}
