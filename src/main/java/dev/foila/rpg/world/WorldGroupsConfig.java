package dev.foila.rpg.world;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 讀取並驗證 config.yml 的 {@code world-groups}。錯誤一次列出後拋出 IllegalArgumentException。
 *
 * <pre>
 * world-groups:
 *   default-inventory: rpg
 *   include-dimensions: true
 *   inventories:
 *     rpg: []
 *     city: [city, "city_*"]
 *     city-pvp: [city_pvp, "city_pvp_*"]
 *   default-wallet: rpg
 *   wallets:
 *     rpg: [rpg]
 *     city: [city, city-pvp]
 * </pre>
 * 沒有 {@code world-groups} 區段時（config v11 以前），改讀舊的 {@code world-inventories.default-group}、
 * {@code groups}、{@code include-dimensions}，錢包與背包群組同名。
 */
public final class WorldGroupsConfig {

    private WorldGroupsConfig() {
    }

    /**
     * @param currencies 已設定的貨幣代號；null = 不檢查錢包是否有對應的貨幣
     */
    public static WorldGroups load(ConfigurationSection root, Set<String> currencies) {
        List<String> problems = new ArrayList<>();
        WorldGroups g = load(root, currencies, problems);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return g;
    }

    public static WorldGroups load(ConfigurationSection root, Set<String> currencies, List<String> problems) {
        ConfigurationSection c = root.getConfigurationSection("world-groups");
        WorldGroups groups = c == null ? legacy(root, problems) : modern(c, problems);
        if (groups != null && currencies != null) {
            for (String w : groups.walletIds()) {
                if (!currencies.contains(w)) {
                    problems.add("錢包 " + w + " 在 economy.currencies 沒有對應的貨幣（錢包名稱就是貨幣代號）");
                }
            }
        }
        return groups;
    }

    private static WorldGroups modern(ConfigurationSection c, List<String> problems) {
        String defInv = id(c.getString("default-inventory", "rpg"), "world-groups.default-inventory", problems);
        Map<String, List<String>> inv = new LinkedHashMap<>();
        ConfigurationSection is = c.getConfigurationSection("inventories");
        if (is != null) {
            for (String g : is.getKeys(false)) {
                if (!WorldGroups.GROUP_ID.matcher(g).matches()) {
                    problems.add("world-groups.inventories 的群組名稱只能用小寫英數、底線、連字號（1 到 32 字）：" + g);
                    continue;
                }
                if (!is.isList(g)) {
                    problems.add("world-groups.inventories." + g + " 必須是世界名稱或規則的清單（可以是空清單 []）");
                    continue;
                }
                inv.put(g, is.getStringList(g));
            }
        }
        checkEntries(inv, "world-groups.inventories", problems);

        String defWallet = id(c.getString("default-wallet", "rpg"), "world-groups.default-wallet", problems);
        Map<String, List<String>> wallets = new LinkedHashMap<>();
        ConfigurationSection ws = c.getConfigurationSection("wallets");
        Set<String> known = new java.util.HashSet<>(inv.keySet());
        known.add(defInv);
        Map<String, String> owner = new LinkedHashMap<>();
        if (ws != null) {
            for (String w : ws.getKeys(false)) {
                if (!WorldGroups.GROUP_ID.matcher(w).matches()) {
                    problems.add("world-groups.wallets 的錢包名稱只能用小寫英數、底線、連字號（1 到 32 字）：" + w);
                    continue;
                }
                if (!ws.isList(w)) {
                    problems.add("world-groups.wallets." + w + " 必須是背包群組名稱的清單");
                    continue;
                }
                List<String> list = new ArrayList<>();
                for (String raw : ws.getStringList(w)) {
                    String g = raw.trim().toLowerCase(Locale.ROOT);
                    if (!known.contains(g)) {
                        problems.add("world-groups.wallets." + w + " 列了不存在的背包群組 " + raw
                                + "（錢包列的是背包群組，不是世界名稱）");
                        continue;
                    }
                    String prev = owner.putIfAbsent(g, w);
                    if (prev != null && !prev.equals(w)) {
                        problems.add("背包群組 " + g + " 同時列在錢包 " + prev + " 與 " + w);
                    }
                    list.add(g);
                }
                wallets.put(w, list);
            }
        }
        if (defInv == null || defWallet == null) {
            return null;
        }
        return new WorldGroups(defInv, c.getBoolean("include-dimensions", true), inv, defWallet, wallets);
    }

    /** config v11 以前的寫法：world-inventories 的群組（只有完整世界名稱），錢包與背包群組同名。 */
    private static WorldGroups legacy(ConfigurationSection root, List<String> problems) {
        ConfigurationSection c = root.getConfigurationSection("world-inventories");
        if (c == null) {
            return WorldGroups.exact("default", Map.of(), true);
        }
        String def = id(c.getString("default-group", "default"), "world-inventories.default-group", problems);
        Map<String, List<String>> inv = new LinkedHashMap<>();
        ConfigurationSection groups = c.getConfigurationSection("groups");
        if (groups != null) {
            for (String group : groups.getKeys(false)) {
                if (!WorldGroups.GROUP_ID.matcher(group).matches()) {
                    problems.add("world-inventories.groups 的群組名稱只能用小寫英數、底線、連字號（1 到 32 字）：" + group);
                    continue;
                }
                List<String> worlds = groups.getStringList(group);
                if (worlds.isEmpty() && !groups.isList(group)) {
                    problems.add("world-inventories.groups." + group + " 必須是世界名稱清單");
                }
                inv.put(group, worlds);
            }
        }
        checkEntries(inv, "world-inventories.groups", problems);
        if (def == null) {
            return null;
        }
        Map<String, List<String>> wallets = new LinkedHashMap<>();
        wallets.put(def, List.of(def));
        inv.keySet().forEach(g -> wallets.putIfAbsent(g, List.of(g)));
        return new WorldGroups(def, c.getBoolean("include-dimensions", true), inv, def, wallets);
    }

    /** 同一個世界名稱或規則不可出現在兩個群組。 */
    private static void checkEntries(Map<String, List<String>> inv, String path, List<String> problems) {
        Map<String, String> seen = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : inv.entrySet()) {
            for (String raw : e.getValue()) {
                String w = raw.trim().toLowerCase(Locale.ROOT);
                if (w.isEmpty()) {
                    continue;
                }
                String prev = seen.putIfAbsent(w, e.getKey());
                if (prev != null && !prev.equals(e.getKey())) {
                    problems.add("世界 " + raw + " 同時列在群組 " + prev + " 與 " + e.getKey() + "（" + path + "）");
                }
            }
        }
    }

    private static String id(String raw, String path, List<String> problems) {
        String v = raw == null ? "" : raw.trim();
        if (!WorldGroups.GROUP_ID.matcher(v).matches()) {
            problems.add(path + " 只能用小寫英數、底線、連字號（1 到 32 字）：" + raw);
            return null;
        }
        return v;
    }
}
