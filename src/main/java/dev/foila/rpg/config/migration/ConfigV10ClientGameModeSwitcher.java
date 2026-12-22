package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v9 → v10：F3+F4 遊戲模式切換器權限（預設開啟）。 */
public final class ConfigV10ClientGameModeSwitcher extends ConfigMigration {

    @Override
    public int version() {
        return 10;
    }

    @Override
    public String description() {
        return "新增 client.gamemode-switcher：依 foila.client.gamemodeswitcher 權限讓遊戲端開啟 F3+F4 切換器（預設開啟）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "client.gamemode-switcher.enabled", true,
                List.of("F3+F4 遊戲模式切換器：有 foila.client.gamemodeswitcher 權限的非 OP 玩家，遊戲端會收到 OP 等級 2，",
                        "所以能開啟切換器（伺服器不會把玩家當成 OP）。真的切換時伺服器仍檢查 minecraft.command.gamemode。"),
                changes);
        addIfMissing(cfg, "client.gamemode-switcher.resync-seconds", 30,
                List.of("每隔幾秒重新確認一次線上玩家（例如被 deop 後補送）；0 = 關閉。LuckPerms 權限變動會立即處理"),
                changes);
    }
}
