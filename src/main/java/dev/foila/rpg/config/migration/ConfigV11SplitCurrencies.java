package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/**
 * config.yml v10 → v11：依世界群組分開貨幣，並讓 FoilaRPG 取代 CMI 成為 Vault 的經濟。
 * <ul>
 *   <li>舊的 {@code economy.currency-singular}、{@code currency-plural}、{@code starting-balance} 搬到
 *       {@code economy.currencies.rpg}（保留使用者的值），再刪掉舊鍵。</li>
 *   <li>新增 {@code economy.currencies.city}（末日城市世界的貨幣）與 {@code economy.default-currency}。</li>
 *   <li>{@code economy.vault-priority} 還是舊預設 LOWEST 時改成 HIGHEST；使用者改過的值（LOW 以上）不動。</li>
 *   <li>新增 {@code economy.pay} 與 {@code economy.cmi-import}。</li>
 * </ul>
 */
public final class ConfigV11SplitCurrencies extends ConfigMigration {

    @Override
    public int version() {
        return 11;
    }

    @Override
    public String description() {
        return "經濟依世界群組分開貨幣（economy.currencies），Vault 優先級預設改為 HIGHEST，新增 /foilapay 與 CMI 匯入設定";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        if (!cfg.contains("economy.currencies", true)) {
            String singular = cfg.getString("economy.currency-singular", "金幣");
            String plural = cfg.getString("economy.currency-plural", singular);
            Object start = cfg.get("economy.starting-balance", 0);
            addIfMissing(cfg, "economy.currencies.rpg.singular", singular,
                    List.of("每個世界群組一種貨幣，代號就是 world-inventories 的群組名稱；不同貨幣不能互換。",
                            "世界群組沒有同名貨幣時使用 default-currency。",
                            "singular／plural 是顯示名稱，starting-balance 是玩家第一次有這種貨幣時的初始餘額。",
                            "rpg：冷兵器 RPG 世界（分貨幣前的餘額都屬於它）"), changes);
            addIfMissing(cfg, "economy.currencies.rpg.plural", plural, List.of(), changes);
            addIfMissing(cfg, "economy.currencies.rpg.starting-balance", start, List.of(), changes);
            addIfMissing(cfg, "economy.currencies.city.singular", "城市幣",
                    List.of("city：末日城市世界"), changes);
            addIfMissing(cfg, "economy.currencies.city.plural", "城市幣", List.of(), changes);
            addIfMissing(cfg, "economy.currencies.city.starting-balance", 0, List.of(), changes);
        } else {
            changes.kept("economy.currencies", "（已有貨幣設定）");
        }
        for (String old : List.of("economy.currency-singular", "economy.currency-plural", "economy.starting-balance")) {
            if (cfg.contains(old, true)) {
                changes.note("搬到 economy.currencies.rpg 後刪除 " + old + "（原值 " + cfg.get(old) + "）");
                cfg.set(old, null);
            }
        }
        addIfMissing(cfg, "economy.default-currency", "rpg",
                List.of("世界群組沒有同名貨幣時用這種貨幣（離線玩家也用它）"), changes);

        String priority = cfg.getString("economy.vault-priority");
        if (priority == null || priority.trim().equalsIgnoreCase("LOWEST")) {
            cfg.set("economy.vault-priority", "HIGHEST");
            cfg.setComments("economy.vault-priority", List.of(
                    "Vault 的提供者優先級：LOWEST / LOW / NORMAL / HIGH / HIGHEST。Vault 會使用優先級最高的提供者。",
                    "HIGHEST：FoilaRPG 取代其他經濟插件（例如 CMI）。切換前請先關閉 CMI 的經濟並匯入餘額（/foilaeco import-cmi）。",
                    "（v11 從舊預設 LOWEST 改為 HIGHEST）"));
            changes.note("economy.vault-priority " + priority + " → HIGHEST（舊預設值改為新預設值）");
        } else {
            changes.kept("economy.vault-priority", priority);
        }

        addIfMissing(cfg, "economy.pay.min-amount", 0.01,
                List.of("/foilapay 轉帳：只能轉給同一種貨幣的世界群組裡的線上玩家，這是最低金額"), changes);

        ConfigurationSection cmi = cfg.getConfigurationSection("economy.cmi-import");
        if (cmi == null) {
            addIfMissing(cfg, "economy.cmi-import.cmi-database-file", "plugins/CMI/dataBaseInfo.yml",
                    List.of("一次性把 CMI 的餘額搬進來（/foilaeco import-cmi，先不加參數看預覽，再加 --apply）。",
                            "連線資訊預設從 CMI 的資料庫設定檔讀（mysql.hostname、database、username、password、tablePrefix）；",
                            "讀不到時直接填下面的 jdbc-url、username、password、table（密碼留空時讀環境變數 FOILA_CMI_DB_PASSWORD）。"),
                    changes);
            addIfMissing(cfg, "economy.cmi-import.jdbc-url", "", List.of(), changes);
            addIfMissing(cfg, "economy.cmi-import.username", "", List.of(), changes);
            addIfMissing(cfg, "economy.cmi-import.password", "", List.of(), changes);
            addIfMissing(cfg, "economy.cmi-import.table", "",
                    List.of("空 = CMI 設定的 tablePrefix + users（預設 CMI_users）"), changes);
            addIfMissing(cfg, "economy.cmi-import.uuid-column", "player_uuid", List.of(), changes);
            addIfMissing(cfg, "economy.cmi-import.name-column", "username", List.of(), changes);
            addIfMissing(cfg, "economy.cmi-import.balance-column", "Balance", List.of(), changes);
            addIfMissing(cfg, "economy.cmi-import.target-currency", "rpg",
                    List.of("CMI 的餘額全部匯入這種貨幣"), changes);
        } else {
            changes.kept("economy.cmi-import", "（已有設定）");
        }
    }
}
