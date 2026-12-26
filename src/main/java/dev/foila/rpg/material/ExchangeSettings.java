package dev.foila.rpg.material;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * exchange.yml：用素材倉庫裡的素材兌換物品（MythicMobs 做的武器、FoilaRPG 裝備與飾品、原版物品）。
 *
 * @param enabled 是否啟用兌換
 * @param recipes 兌換項目（依設定順序顯示）
 */
public record ExchangeSettings(boolean enabled, Map<String, Category> categories, List<Recipe> recipes) {

    /** 有分類時，沒寫分類的項目放這裡。 */
    public static final String OTHER = "_other";

    public static final ExchangeSettings DISABLED = new ExchangeSettings(false, Map.of(), List.of());

    /** 兌換分類（有設定時先選分類再看項目）。 */
    public record Category(String id, String name, String icon) {
    }

    /** 某個分類的項目；category 空字串＝全部。 */
    public List<Recipe> in(String category) {
        return category.isEmpty() ? recipes : recipes.stream().filter(r -> r.category().equals(category)).toList();
    }

    /**
     * 一個兌換項目。
     *
     * @param id         代號
     * @param result     換到的物品
     * @param amount     一次換幾個
     * @param name       選單上的名稱（空白時用物品本身的名稱）
     * @param level      需要的等級（所在進度群組的等級）
     * @param permission 需要的權限（空白＝不用）
     * @param cost       每次要扣的素材：素材代號 → 數量
     * @param confirm    兌換前先跳確認視窗
     * @param maxBatch   Shift+點一次最多換幾次
     * @param lore       選單上多加的說明
     * @param category   分類代號（沒有分類時空字串）
     */
    public record Recipe(String id, ItemRef result, int amount, String name, int level, String permission,
                         Map<String, Long> cost, boolean confirm, int maxBatch, List<String> lore, String category) {

        /** 依倉庫存量最多能換幾次（最多 cap 次）。 */
        public int affordable(Map<String, Long> stock, int cap) {
            long n = cap;
            for (Map.Entry<String, Long> e : cost.entrySet()) {
                long have = stock.getOrDefault(e.getKey(), 0L);
                n = Math.min(n, have / e.getValue());
            }
            return (int) Math.max(0, n);
        }
    }

    public static ExchangeSettings load(FileConfiguration cfg, Predicate<String> validMaterial, List<String> problems) {
        boolean enabled = cfg.getBoolean("enabled", true);
        Map<String, Category> cats = new LinkedHashMap<>();
        ConfigurationSection cs0 = cfg.getConfigurationSection("categories");
        if (cs0 != null) {
            for (String id : cs0.getKeys(false)) {
                ConfigurationSection c = cs0.getConfigurationSection(id);
                String icon = c == null ? "CHEST" : c.getString("icon", "CHEST").toUpperCase(java.util.Locale.ROOT);
                if (!validMaterial.test(icon)) {
                    problems.add("exchange.yml 分類 " + id + " 的 icon " + icon + " 不存在");
                    icon = "CHEST";
                }
                cats.put(id, new Category(id, c == null ? cs0.getString(id, id) : c.getString("name", id), icon));
            }
        }
        List<Recipe> out = new ArrayList<>();
        ConfigurationSection rs = cfg.getConfigurationSection("recipes");
        if (rs != null) {
            for (String id : rs.getKeys(false)) {
                ConfigurationSection r = rs.getConfigurationSection(id);
                if (r == null) {
                    continue;
                }
                try {
                    ItemRef result = ItemRef.parse(r.getString("result", ""));
                    if (result.kind() == ItemRef.Kind.VANILLA && !validMaterial.test(result.id())) {
                        throw new IllegalArgumentException("原版材質 " + result.id() + " 不存在");
                    }
                    Map<String, Long> cost = new LinkedHashMap<>();
                    ConfigurationSection cs = r.getConfigurationSection("cost");
                    if (cs == null || cs.getKeys(false).isEmpty()) {
                        throw new IllegalArgumentException("沒有 cost（要扣哪些素材）");
                    }
                    for (String raw : cs.getKeys(false)) {
                        ItemRef c = ItemRef.parse(raw);
                        if (!c.storable()) {
                            throw new IllegalArgumentException("cost 只能用素材（mythic: 或 vanilla:）：" + raw);
                        }
                        long n = cs.getLong(raw);
                        if (n <= 0) {
                            throw new IllegalArgumentException("cost " + raw + " 的數量要大於 0");
                        }
                        cost.merge(c.key(), n, Long::sum);
                    }
                    int amount = Math.max(1, r.getInt("amount", 1));
                    out.add(new Recipe(id, result, amount, r.getString("name", ""), Math.max(0, r.getInt("level", 0)),
                            r.getString("permission", ""), Collections.unmodifiableMap(cost),
                            r.getBoolean("confirm", false), Math.max(1, r.getInt("max-batch", 10)),
                            List.copyOf(r.getStringList("lore")), category(r.getString("category", ""), cats, id, problems)));
                } catch (IllegalArgumentException ex) {
                    problems.add("exchange.yml 兌換項目 " + id + "：" + ex.getMessage());
                }
            }
        }
        if (!cats.isEmpty() && out.stream().anyMatch(r -> r.category().isEmpty())) {
            cats.put(OTHER, new Category(OTHER, "其他", "CHEST"));
            List<Recipe> fixed = new ArrayList<>();
            for (Recipe r : out) {
                fixed.add(r.category().isEmpty() ? new Recipe(r.id(), r.result(), r.amount(), r.name(), r.level(),
                        r.permission(), r.cost(), r.confirm(), r.maxBatch(), r.lore(), OTHER) : r);
            }
            out = fixed;
        }
        return new ExchangeSettings(enabled, Collections.unmodifiableMap(cats), List.copyOf(out));
    }

    private static String category(String raw, Map<String, Category> cats, String id, List<String> problems) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        if (!cats.containsKey(raw)) {
            problems.add("exchange.yml 兌換項目 " + id + " 的分類 " + raw + " 沒有定義，放到「其他」");
            return "";
        }
        return raw;
    }
}
