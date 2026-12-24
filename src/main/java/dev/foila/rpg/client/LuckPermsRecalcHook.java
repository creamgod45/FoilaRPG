package dev.foila.rpg.client;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * LuckPerms 權限重新計算時（加入或移除群組、改節點）立即重新判斷，不用等定期檢查。
 * 只在確認 LuckPerms 已啟用後才載入這個類別（類別內直接引用 LuckPerms API）。LuckPerms 可能在任何執行緒觸發事件，實際處理交給玩家的 EntityScheduler。
 */
final class LuckPermsRecalcHook {

    private LuckPermsRecalcHook() {
    }

    static void register(Plugin plugin, GameModeSwitcherService service) {
        LuckPerms lp = LuckPermsProvider.get();
        lp.getEventBus().subscribe(plugin, UserDataRecalculateEvent.class, e -> {
            Player p = Bukkit.getPlayer(e.getUser().getUniqueId());
            if (p != null) {
                service.refresh(p, 1L);
            }
        });
    }
}
