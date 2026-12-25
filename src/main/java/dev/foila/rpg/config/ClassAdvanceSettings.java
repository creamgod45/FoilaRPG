package dev.foila.rpg.config;

import dev.foila.rpg.economy.Money;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 進階轉職的費用（config.yml 的 {@code class-advance}）。等級與來源職業的條件在 classes（parent、advance-level）。
 *
 * <pre>
 * class-advance:
 *   cost: 0            # 從 currency 的錢包扣，0 = 免費
 *   currency: rpg
 *   items: []          # 轉職時收走的物品：材質:數量
 *   per-class:         # 個別進階職業覆寫
 *     sniper: {cost: 500, items: ["ARROW:64"]}
 * </pre>
 */
public record ClassAdvanceSettings(Cost defaults, Map<String, Cost> perClass) {

    /** 一種物品與數量。 */
    public record ItemCost(String material, int amount) {
        public ItemCost {
            material = material.toUpperCase(Locale.ROOT);
            if (amount < 1) {
                throw new IllegalArgumentException("數量至少 1");
            }
        }

        /** 「材質:數量」或「材質」（數量 1）。 */
        static ItemCost parse(String raw) {
            String s = raw.trim();
            int i = s.lastIndexOf(':');
            if (i < 0) {
                return new ItemCost(s, 1);
            }
            return new ItemCost(s.substring(0, i).trim(), Integer.parseInt(s.substring(i + 1).trim()));
        }

        @Override
        public String toString() {
            return material + " ×" + amount;
        }
    }

    /** 一次轉職的費用。 */
    public record Cost(long cents, String currency, List<ItemCost> items) {
        public Cost {
            items = List.copyOf(items);
        }

        public boolean free() {
            return cents <= 0 && items.isEmpty();
        }
    }

    public static final ClassAdvanceSettings DEFAULTS = new ClassAdvanceSettings(new Cost(0, "rpg", List.of()), Map.of());

    public ClassAdvanceSettings {
        perClass = Map.copyOf(perClass);
    }

    /** 轉成某個進階職業的費用。 */
    public Cost costOf(String classId) {
        return perClass.getOrDefault(classId, defaults);
    }

    public static ClassAdvanceSettings load(FileConfiguration cfg, Set<String> currencies, Set<String> classIds,
                                            Predicate<String> knownMaterial, List<String> problems) {
        ConfigurationSection s = cfg.getConfigurationSection("class-advance");
        if (s == null) {
            return DEFAULTS;
        }
        Cost def = cost(s, "class-advance", DEFAULTS.defaults(), currencies, knownMaterial, problems);
        Map<String, Cost> per = new LinkedHashMap<>();
        ConfigurationSection pc = s.getConfigurationSection("per-class");
        if (pc != null) {
            for (String id : pc.getKeys(false)) {
                ConfigurationSection c = pc.getConfigurationSection(id);
                if (c == null) {
                    problems.add("class-advance.per-class." + id + " 必須是區段（cost、currency、items）");
                    continue;
                }
                if (!classIds.isEmpty() && !classIds.contains(id)) {
                    problems.add("class-advance.per-class 的職業 " + id + " 不存在");
                    continue;
                }
                per.put(id, cost(c, "class-advance.per-class." + id, def, currencies, knownMaterial, problems));
            }
        }
        return new ClassAdvanceSettings(def, per);
    }

    private static Cost cost(ConfigurationSection s, String path, Cost d, Set<String> currencies,
                             Predicate<String> knownMaterial, List<String> problems) {
        long cents = d.cents();
        if (s.contains("cost")) {
            try {
                cents = Money.fromDecimal(s.getDouble("cost"));
            } catch (IllegalArgumentException ex) {
                problems.add(path + ".cost 無效：" + ex.getMessage());
            }
            if (cents < 0) {
                problems.add(path + ".cost 不可為負數");
                cents = 0;
            }
        }
        String currency = s.getString("currency", d.currency());
        if (!currencies.isEmpty() && !currencies.contains(currency)) {
            problems.add(path + ".currency 的 " + currency + " 不在 economy.currencies 裡");
        }
        List<ItemCost> items = d.items();
        if (s.isList("items")) {
            items = new ArrayList<>();
            for (String raw : s.getStringList("items")) {
                try {
                    ItemCost it = ItemCost.parse(raw);
                    if (!knownMaterial.test(it.material())) {
                        problems.add(path + ".items：未知的物品材質 " + it.material());
                        continue;
                    }
                    items.add(it);
                } catch (IllegalArgumentException ex) {
                    problems.add(path + ".items 的「" + raw + "」要寫成 材質:數量（例如 DIAMOND:5）");
                }
            }
        }
        return new Cost(cents, currency, items);
    }
}
