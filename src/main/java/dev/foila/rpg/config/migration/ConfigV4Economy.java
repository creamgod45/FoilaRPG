package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v3 → v4（e47f63c）：經濟系統設定。 */
public final class ConfigV4Economy extends ConfigMigration {

    @Override
    public int version() {
        return 4;
    }

    @Override
    public String description() {
        return "新增 economy（貨幣名稱、初始餘額、Vault 註冊與優先級）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "economy.currency-singular", "金幣", List.of("貨幣名稱（Vault 與顯示用）"), changes);
        addIfMissing(cfg, "economy.currency-plural", "金幣", List.of(), changes);
        addIfMissing(cfg, "economy.starting-balance", 0,
                List.of("玩家第一次載入（資料庫沒有帳戶）時的初始餘額，會記入交易紀錄（原因 starting-balance）"), changes);
        addIfMissing(cfg, "economy.register-vault", true,
                List.of("是否向 Vault 註冊經濟提供者（伺服器沒有安裝 Vault 時自動略過）"), changes);
        addIfMissing(cfg, "economy.vault-priority", "LOWEST",
                List.of("Vault 的提供者優先級：LOWEST / LOW / NORMAL / HIGH / HIGHEST。Vault 會使用優先級最高的提供者。",
                        "預設 LOWEST：伺服器上已有其他經濟插件（例如 CMI）時，那個插件仍是 Vault 的主要經濟。"), changes);
    }
}
