package dev.foila.rpg.listener;

import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.service.ProfileService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** 玩家進出與重生：載入／存檔 RPG 狀態與經濟餘額，並重新套用屬性。 */
public final class PlayerListener implements Listener {

    private final ProfileService profiles;
    private final EconomyService economy;
    private final Logger log;
    private final BiConsumer<UUID, String> lastWorld;

    public PlayerListener(ProfileService profiles, EconomyService economy, Logger log) {
        this(profiles, economy, log, (id, world) -> { });
    }

    /** @param lastWorld 玩家離線時呼叫（UUID、最後所在世界），給貨幣判斷離線玩家用 */
    public PlayerListener(ProfileService profiles, EconomyService economy, Logger log, BiConsumer<UUID, String> lastWorld) {
        this.profiles = profiles;
        this.economy = economy;
        this.log = log;
        this.lastWorld = lastWorld;
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        profiles.load(p.getUniqueId(), p.getName())
                .thenAccept(loaded -> loaded.ifPresent(profile -> profiles.applyAttributes(p)))
                .exceptionally(ex -> {
                    log.log(Level.SEVERE, "載入玩家 " + p.getName() + " 的資料失敗", ex);
                    return null;
                });
        economy.load(p.getUniqueId()).exceptionally(ex -> {
            log.log(Level.SEVERE, "載入玩家 " + p.getName() + " 的經濟資料失敗", ex);
            return null;
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        lastWorld.accept(p.getUniqueId(), p.getWorld().getName());
        profiles.unload(p.getUniqueId()).exceptionally(ex -> {
            log.log(Level.SEVERE, "儲存玩家 " + p.getName() + " 的資料失敗", ex);
            return null;
        });
        economy.unload(p.getUniqueId()).exceptionally(ex -> {
            log.log(Level.SEVERE, "儲存玩家 " + p.getName() + " 的經濟資料失敗", ex);
            return null;
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        profiles.applyAttributes(event.getPlayer());
    }
}
