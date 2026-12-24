package dev.foila.rpg.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 世界分組規則（config.yml 的 {@code world-groups}，讀取見 {@link WorldGroupsConfig}）。不可變；
 * 重新載入時整份換掉（見 {@link WorldGroupsRef}）。
 *
 * <h2>背包群組</h2>
 * 每個背包群組列出它的世界，可以用萬用字元：{@code *} 代表任意長度的字、{@code ?} 代表一個字，不分大小寫。
 * 一個世界的群組依序決定：
 * <ol>
 *   <li>完整名稱（沒有萬用字元）相符的群組。</li>
 *   <li>萬用字元相符的群組；同時有好幾個相符時，固定字最多的那個優先（{@code city_pvp_*} 比 {@code city_*} 優先），
 *       一樣多時以設定檔裡先寫的為準。</li>
 *   <li>{@code include-dimensions} 開啟時，{@code X_nether}、{@code X_the_end} 跟著 {@code X}（{@code X} 要符合 1 或 2）。</li>
 *   <li>都沒有：預設背包群組（並標記為「沒有歸類」，啟動與重新載入時寫進 log）。</li>
 * </ol>
 *
 * <h2>錢包群組</h2>
 * 每個錢包群組列出它涵蓋的背包群組；錢包群組的名稱就是貨幣代號（要在 economy.currencies 有定義）。
 * 沒有列在任何錢包的背包群組用預設錢包。
 */
public final class WorldGroups {

    /** 群組名稱：小寫英數、底線、連字號，1 到 32 字。 */
    public static final Pattern GROUP_ID = Pattern.compile("[a-z0-9_-]{1,32}");

    /** 一條世界規則。 */
    record Rule(String group, String pattern, Pattern regex, int literalChars, int order) {
        boolean wildcard() {
            return regex != null;
        }
    }

    /** 一個世界的歸類結果。 */
    public record Match(String world, String inventoryGroup, String wallet, String reason, boolean unclassified) {
    }

    private final String defaultInventory;
    private final boolean includeDimensions;
    private final Map<String, String> exact;          // 世界（小寫）→ 背包群組
    private final List<Rule> patterns;                // 萬用字元規則（依優先序排好）
    private final Set<String> inventoryGroups;        // 設定檔順序，含預設
    private final Map<String, List<String>> inventoryEntries;
    private final String defaultWallet;
    private final Map<String, String> walletOfInventory; // 背包群組 → 錢包
    private final Map<String, List<String>> wallets;      // 錢包 → 背包群組（設定檔順序）

    WorldGroups(String defaultInventory, boolean includeDimensions, Map<String, List<String>> inventoryEntries,
                String defaultWallet, Map<String, List<String>> wallets) {
        this.defaultInventory = defaultInventory;
        this.includeDimensions = includeDimensions;
        Map<String, String> ex = new LinkedHashMap<>();
        List<Rule> pats = new ArrayList<>();
        Set<String> groups = new LinkedHashSet<>();
        groups.add(defaultInventory);
        int order = 0;
        Map<String, List<String>> entries = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : inventoryEntries.entrySet()) {
            groups.add(e.getKey());
            entries.put(e.getKey(), List.copyOf(e.getValue()));
            for (String raw : e.getValue()) {
                String w = raw.trim().toLowerCase(Locale.ROOT);
                if (w.isEmpty()) {
                    continue;
                }
                if (isWildcard(w)) {
                    pats.add(new Rule(e.getKey(), w, toRegex(w), literalChars(w), order++));
                } else {
                    ex.putIfAbsent(w, e.getKey());
                }
            }
        }
        pats.sort((a, b) -> a.literalChars() != b.literalChars()
                ? Integer.compare(b.literalChars(), a.literalChars()) : Integer.compare(a.order(), b.order()));
        this.exact = Collections.unmodifiableMap(ex);
        this.patterns = List.copyOf(pats);
        this.inventoryGroups = Collections.unmodifiableSet(groups);
        this.inventoryEntries = Collections.unmodifiableMap(entries);
        this.defaultWallet = defaultWallet;
        Map<String, String> w2 = new LinkedHashMap<>();
        Map<String, List<String>> ws = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : wallets.entrySet()) {
            ws.put(e.getKey(), List.copyOf(e.getValue()));
            for (String g : e.getValue()) {
                w2.putIfAbsent(g, e.getKey());
            }
        }
        this.walletOfInventory = Collections.unmodifiableMap(w2);
        this.wallets = Collections.unmodifiableMap(ws);
    }

    /**
     * 只用完整世界名稱的簡單規則（舊的 world-inventories.groups 寫法），錢包與背包群組同名。
     * 給測試與舊設定使用。
     */
    public static WorldGroups exact(String defaultGroup, Map<String, String> worldToGroup, boolean includeDimensions) {
        Map<String, List<String>> inv = new LinkedHashMap<>();
        worldToGroup.forEach((w, g) -> inv.computeIfAbsent(g, k -> new ArrayList<>()).add(w));
        Map<String, List<String>> wallets = new LinkedHashMap<>();
        wallets.put(defaultGroup, List.of(defaultGroup));
        for (String g : inv.keySet()) {
            wallets.putIfAbsent(g, List.of(g));
        }
        return new WorldGroups(defaultGroup, includeDimensions, inv, defaultGroup, wallets);
    }

    static boolean isWildcard(String s) {
        return s.indexOf('*') >= 0 || s.indexOf('?') >= 0;
    }

    private static int literalChars(String s) {
        int n = 0;
        for (char c : s.toCharArray()) {
            if (c != '*' && c != '?') {
                n++;
            }
        }
        return n;
    }

    private static Pattern toRegex(String glob) {
        StringBuilder sb = new StringBuilder();
        for (char c : glob.toCharArray()) {
            switch (c) {
                case '*' -> sb.append(".*");
                case '?' -> sb.append('.');
                default -> sb.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(sb.toString());
    }

    /** 世界所屬的背包群組。 */
    public String inventoryGroupOf(String worldName) {
        return match(worldName).inventoryGroup();
    }

    /** 世界所屬的錢包（= 貨幣代號）。 */
    public String walletOf(String worldName) {
        return walletOfInventoryGroup(inventoryGroupOf(worldName));
    }

    /** 背包群組所屬的錢包。 */
    public String walletOfInventoryGroup(String inventoryGroup) {
        return walletOfInventory.getOrDefault(inventoryGroup, defaultWallet);
    }

    /** 完整的歸類結果（含原因），給 log 與 /foilagroups 使用。 */
    public Match match(String worldName) {
        String w = worldName == null ? "" : worldName.toLowerCase(Locale.ROOT);
        Optional<String[]> direct = direct(w);
        if (direct.isPresent()) {
            String g = direct.get()[0];
            return new Match(worldName, g, walletOfInventoryGroup(g), direct.get()[1], false);
        }
        if (includeDimensions) {
            for (String suffix : new String[]{"_nether", "_the_end"}) {
                if (w.endsWith(suffix) && w.length() > suffix.length()) {
                    Optional<String[]> parent = direct(w.substring(0, w.length() - suffix.length()));
                    if (parent.isPresent()) {
                        String g = parent.get()[0];
                        return new Match(worldName, g, walletOfInventoryGroup(g),
                                "跟著主世界（" + parent.get()[1] + "）", false);
                    }
                }
            }
        }
        return new Match(worldName, defaultInventory, walletOfInventoryGroup(defaultInventory), "沒有歸類，用預設", true);
    }

    private Optional<String[]> direct(String w) {
        String g = exact.get(w);
        if (g != null) {
            return Optional.of(new String[]{g, "名稱 " + w});
        }
        for (Rule r : patterns) {
            if (r.regex().matcher(w).matches()) {
                return Optional.of(new String[]{r.group(), "規則 " + r.pattern()});
            }
        }
        return Optional.empty();
    }

    public String defaultInventory() {
        return defaultInventory;
    }

    public String defaultWallet() {
        return defaultWallet;
    }

    public boolean includeDimensions() {
        return includeDimensions;
    }

    /** 所有背包群組（預設群組在最前面，其餘依設定檔順序）。 */
    public Set<String> inventoryGroups() {
        return inventoryGroups;
    }

    /** 背包群組 → 設定檔裡寫的世界與規則。 */
    public Map<String, List<String>> inventoryEntries() {
        return inventoryEntries;
    }

    /** 錢包 → 涵蓋的背包群組（設定檔裡寫的；沒列的背包群組屬於預設錢包）。 */
    public Map<String, List<String>> wallets() {
        return wallets;
    }

    /** 所有用得到的錢包（預設錢包加上設定檔列出的）。 */
    public Set<String> walletIds() {
        Set<String> out = new LinkedHashSet<>();
        out.add(defaultWallet);
        out.addAll(wallets.keySet());
        return out;
    }
}
