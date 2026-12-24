package dev.foila.rpg.client;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.logging.Logger;

/** 啟用 F3+F4 遊戲模式切換器模組的入口（見 {@link GameModeSwitcherService}）。 */
public final class GameModeSwitcher {

    private GameModeSwitcher() {
    }

    public static void start(Plugin plugin, GameModeSwitcherSettings settings, Logger log) {
        if (!settings.enabled()) {
            log.info("F3+F4 遊戲模式切換器權限未啟用（client.gamemode-switcher.enabled: false）");
            return;
        }
        GameModeSwitcherService service = new GameModeSwitcherService(plugin, settings, log);
        service.start();
        boolean lp = hookLuckPerms(plugin, service, log);
        log.info("F3+F4 遊戲模式切換器權限已啟用：節點 " + GameModeSwitcherSettings.PERMISSION
                + "，LuckPerms 即時更新" + (lp ? "已掛上" : "未掛上") + "，定期檢查 "
                + (settings.resyncSeconds() > 0 ? settings.resyncSeconds() + " 秒" : "關閉"));
    }

    /** 有安裝並啟用 LuckPerms 時掛上權限變動事件；這個類別不直接引用 LuckPerms，沒裝也不會載入失敗。 */
    private static boolean hookLuckPerms(Plugin plugin, GameModeSwitcherService service, Logger log) {
        Plugin lp = Bukkit.getPluginManager().getPlugin("LuckPerms");
        if (lp == null || !lp.isEnabled()) {
            return false;
        }
        try {
            LuckPermsRecalcHook.register(plugin, service);
            return true;
        } catch (LinkageError | RuntimeException ex) {
            log.warning("無法掛上 LuckPerms 權限變動事件，改靠定期檢查：" + ex);
            return false;
        }
    }
}
