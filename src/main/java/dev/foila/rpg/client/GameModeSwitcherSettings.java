package dev.foila.rpg.client;

import org.bukkit.configuration.ConfigurationSection;

/**
 * config.yml 的 {@code client.gamemode-switcher} 區段。
 *
 * @param enabled       是否依權限讓遊戲端開啟 F3+F4 遊戲模式切換器
 * @param resyncSeconds 每隔幾秒重新確認一次線上玩家（補上被原版覆蓋的 OP 等級，例如被 deop 後）；0 = 關閉
 */
public record GameModeSwitcherSettings(boolean enabled, int resyncSeconds) {

    /** 遊戲端看到這個權限節點才會開啟切換器的 OP 等級。 */
    public static final String PERMISSION = "foila.client.gamemodeswitcher";

    public static final GameModeSwitcherSettings DEFAULTS = new GameModeSwitcherSettings(true, 30);

    public GameModeSwitcherSettings {
        if (resyncSeconds < 0 || resyncSeconds > 3600) {
            throw new IllegalArgumentException(
                    "client.gamemode-switcher.resync-seconds 必須在 0 到 3600 之間：" + resyncSeconds);
        }
    }

    /** 區段不存在時用預設值（開啟）。 */
    public static GameModeSwitcherSettings load(ConfigurationSection root) {
        ConfigurationSection c = root.getConfigurationSection("client.gamemode-switcher");
        if (c == null) {
            return DEFAULTS;
        }
        return new GameModeSwitcherSettings(
                c.getBoolean("enabled", DEFAULTS.enabled()),
                c.getInt("resync-seconds", DEFAULTS.resyncSeconds()));
    }
}
