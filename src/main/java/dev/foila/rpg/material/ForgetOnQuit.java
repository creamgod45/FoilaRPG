package dev.foila.rpg.material;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** 玩家下線時清掉飾品欄與素材倉庫的快取。 */
public final class ForgetOnQuit implements Listener {

    private final List<Consumer<UUID>> forget;

    public ForgetOnQuit(List<Consumer<UUID>> forget) {
        this.forget = List.copyOf(forget);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        forget.forEach(f -> f.accept(id));
    }
}
