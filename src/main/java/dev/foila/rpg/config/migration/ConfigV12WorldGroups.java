package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * config.yml v11 → v12：世界分組改成獨立的 {@code world-groups}，背包群組與錢包群組分開定義，支援萬用字元。
 * <ul>
 *   <li>{@code world-inventories.default-group}、{@code groups}、{@code include-dimensions} 搬到
 *       {@code world-groups.default-inventory}、{@code inventories}、{@code include-dimensions}（保留使用者的值），再刪掉舊鍵。</li>
 *   <li>有 {@code city} 背包群組而且還沒有萬用字元時，加上 {@code city_*}（之後新增的 city 世界不用再改設定）。</li>
 *   <li>錢包：每個與貨幣同名的背包群組（含預設群組）自成一個錢包；
 *       {@code economy.default-currency} 搬到 {@code world-groups.default-wallet}。</li>
 * </ul>
 */
public final class ConfigV12WorldGroups extends ConfigMigration {

    @Override
    public int version() {
        return 12;
    }

    @Override
    public String description() {
        return "世界分組改到 world-groups：背包群組與錢包群組分開定義、支援萬用字元（city_*），可用 /foilagroups reload 重新載入";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        if (cfg.contains("world-groups", true)) {
            changes.kept("world-groups", "（已有分組設定）");
            removeOld(cfg, changes);
            return;
        }
        String defInv = cfg.getString("world-inventories.default-group", "rpg");
        boolean dims = cfg.getBoolean("world-inventories.include-dimensions", true);
        Map<String, List<String>> inv = new LinkedHashMap<>();
        ConfigurationSection old = cfg.getConfigurationSection("world-inventories.groups");
        if (old != null) {
            for (String g : old.getKeys(false)) {
                inv.put(g, new ArrayList<>(old.getStringList(g)));
            }
        }
        inv.putIfAbsent(defInv, new ArrayList<>());
        List<String> city = inv.get("city");
        if (city != null && city.stream().noneMatch(w -> w.contains("*") || w.contains("?"))) {
            city.add("city_*");
            changes.note("背包群組 city 加上 city_*（之後新增的 city 世界自動歸入 city）");
        }
        // 預設群組排第一
        Map<String, List<String>> ordered = new LinkedHashMap<>();
        ordered.put(defInv, inv.get(defInv));
        inv.forEach(ordered::putIfAbsent);

        List<String> currencies = new ArrayList<>();
        ConfigurationSection cs = cfg.getConfigurationSection("economy.currencies");
        if (cs != null) {
            currencies.addAll(cs.getKeys(false));
        }
        String defWallet = cfg.getString("economy.default-currency", currencies.isEmpty() ? "rpg" : currencies.get(0));
        Map<String, List<String>> wallets = new LinkedHashMap<>();
        for (String g : ordered.keySet()) {
            if (currencies.contains(g.toLowerCase(Locale.ROOT))) {
                wallets.put(g, List.of(g));
            }
        }

        cfg.set("world-groups.default-inventory", defInv);
        cfg.setComments("world-groups", List.of(
                "世界分組：背包群組決定哪些世界共用一份背包（world-inventories），錢包群組決定哪些背包群組共用一種貨幣。",
                "改完執行 /foilagroups reload 立即生效（不用重開）；/foilagroups 列出每個已載入的世界歸到哪裡。",
                "（v12 新增，從 world-inventories.groups 與 economy.default-currency 搬過來）"));
        cfg.setComments("world-groups.default-inventory", List.of("沒有符合任何規則的世界都歸這個背包群組（啟動時會在 log 列出這些世界）"));
        cfg.set("world-groups.include-dimensions", dims);
        cfg.setComments("world-groups.include-dimensions", List.of("沒有符合規則的 X_nether、X_the_end 跟著 X 的群組"));
        for (Map.Entry<String, List<String>> e : ordered.entrySet()) {
            cfg.set("world-groups.inventories." + e.getKey(), e.getValue());
        }
        cfg.setComments("world-groups.inventories", List.of(
                "背包群組: [世界名稱或規則, ...]。規則可用 * （任意字）與 ? （一個字），不分大小寫。",
                "完整名稱優先；好幾條規則都符合時，固定字最多的那條優先（city_pvp_* 比 city_* 優先）。",
                "同一個名稱或規則不能出現在兩個群組。"));
        cfg.set("world-groups.default-wallet", defWallet);
        cfg.setComments("world-groups.default-wallet", List.of("沒有列在任何錢包的背包群組用這個錢包"));
        for (Map.Entry<String, List<String>> e : wallets.entrySet()) {
            cfg.set("world-groups.wallets." + e.getKey(), e.getValue());
        }
        cfg.setComments("world-groups.wallets", List.of(
                "錢包（= 貨幣代號，要在 economy.currencies 有定義）: [背包群組, ...]。不同錢包的錢不能互換。",
                "例如要讓另一個背包群組（像 city-pvp）和 city 共用城市幣：city: [city, city-pvp]"));
        changes.note("新增 world-groups：預設背包群組 " + defInv + "，背包群組 " + ordered.keySet()
                + "，預設錢包 " + defWallet + "，錢包 " + wallets);
        removeOld(cfg, changes);
    }

    private static void removeOld(YamlConfiguration cfg, Changes changes) {
        for (String k : List.of("world-inventories.default-group", "world-inventories.groups",
                "world-inventories.include-dimensions", "economy.default-currency")) {
            if (cfg.contains(k, true)) {
                changes.note("搬到 world-groups 後刪除 " + k + "（原值 " + cfg.get(k) + "）");
                cfg.set(k, null);
            }
        }
    }
}
