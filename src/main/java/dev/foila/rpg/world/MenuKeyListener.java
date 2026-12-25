package dev.foila.rpg.world;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.plugin.Plugin;

import java.util.logging.Logger;

/**
 * Shift+F（蹲下按副手鍵）開玩家選單，依世界模式開不同選單（{@link MenuKey}）：城市開 /cm，RPG 世界開 player_main。
 * 事件會被取消，主副手不會交換。不蹲下的 F 照舊是技能模式（{@code SkillListener}）。
 *
 * <p>事件在玩家所屬的區域執行緒觸發：以玩家身分的指令直接在這裡執行；主控台指令排到全域區域執行緒（Folia 規定）。
 */
public final class MenuKeyListener implements Listener {

    private final Plugin plugin;
    private final WorldModes modes;
    private final Logger log;

    public MenuKeyListener(Plugin plugin, WorldModes modes, Logger log) {
        this.plugin = plugin;
        this.modes = modes;
        this.log = log;
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player p = event.getPlayer();
        if (!p.isSneaking()) {
            return;
        }
        MenuKey key = modes.rules().menuKey();
        if (!key.enabled() || !key.gameModeAllowed(p.getGameMode().name())) {
            return;
        }
        key.commandFor(modes.modeOf(p.getWorld().getName())).ifPresent(cmd -> {
            event.setCancelled(true);
            dispatch(plugin, log, p, cmd);
        });
    }

    /**
     * 執行選單指令（Shift+F、角色選單的「返回主選單」）：以玩家身分的指令直接在玩家的執行緒上執行，
     * 主控台指令排到全域區域執行緒（Folia 規定）。在玩家的執行緒上呼叫。
     */
    public static void dispatch(Plugin plugin, Logger log, Player p, MenuKey.Command cmd) {
        String line = cmd.forPlayer(p.getName());
        if (cmd.console()) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line)) {
                    log.warning("選單指令沒有執行成功（主控台）：" + line);
                }
            });
        } else if (!p.performCommand(line)) {
            log.warning("選單指令沒有執行成功（" + p.getName() + "）：" + line);
        }
    }
}
