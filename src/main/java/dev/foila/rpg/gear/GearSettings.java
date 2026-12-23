package dev.foila.rpg.gear;

import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.core.gear.AffixDef;
import dev.foila.rpg.core.gear.GearRarity;
import dev.foila.rpg.core.gear.GearRules;
import dev.foila.rpg.core.gear.GearSlot;
import dev.foila.rpg.core.gear.GearTemplate;
import dev.foila.rpg.economy.Money;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * equipment.yml：稀有度、詞綴池、裝備樣板、強化與修理。
 *
 * @param enabled  是否啟用裝備系統（屬性、強化、修理）
 * @param currency 強化與修理扣哪一種貨幣
 * @param rules    裝備規則
 */
public record GearSettings(boolean enabled, String currency, GearRules rules) {

    /**
     * @param validMaterial 檢查原版材質名稱（伺服器上用 Material.matchMaterial；測試可傳入 m -> true）
     */
    public static GearSettings load(FileConfiguration cfg, Set<String> currencies, Predicate<String> validMaterial,
                                    List<String> problems) {
        boolean enabled = cfg.getBoolean("enabled", true);
        String currency = cfg.getString("currency", "rpg");
        if (!currencies.isEmpty() && !currencies.contains(currency)) {
            problems.add("equipment.yml 的 currency " + currency + " 不在 economy.currencies 裡");
        }

        List<GearRarity> rarities = new ArrayList<>();
        ConfigurationSection rs = cfg.getConfigurationSection("rarities");
        int order = 0;
        if (rs == null) {
            problems.add("equipment.yml 缺少 rarities");
        } else {
            for (String id : rs.getKeys(false)) {
                ConfigurationSection r = rs.getConfigurationSection(id);
                if (r == null) {
                    continue;
                }
                try {
                    List<Integer> range = r.getIntegerList("affixes");
                    int min = range.isEmpty() ? 0 : range.get(0);
                    int max = range.size() < 2 ? min : range.get(1);
                    rarities.add(new GearRarity(id, r.getString("name", id), r.getString("color", "white"),
                            min, max, r.getInt("weight", 0), order++));
                } catch (IllegalArgumentException ex) {
                    problems.add(ex.getMessage());
                }
            }
        }

        Map<String, AffixDef> affixes = new LinkedHashMap<>();
        ConfigurationSection as = cfg.getConfigurationSection("affixes");
        if (as != null) {
            for (String id : as.getKeys(false)) {
                ConfigurationSection a = as.getConfigurationSection(id);
                if (a == null) {
                    continue;
                }
                try {
                    affixes.put(id, new AffixDef(id, a.getString("name", id), a.getString("stat", ""),
                            StatModifier.Operation.parse(a.getString("op", "add")), a.getDouble("min"),
                            a.getDouble("max"), a.getDouble("step", 1), slots(a.getStringList("slots"), id),
                            a.getInt("weight", 10)));
                } catch (IllegalArgumentException ex) {
                    problems.add("詞綴 " + id + "：" + ex.getMessage());
                }
            }
        }

        Map<String, GearTemplate> templates = new LinkedHashMap<>();
        ConfigurationSection ts = cfg.getConfigurationSection("templates");
        if (ts != null) {
            for (String id : ts.getKeys(false)) {
                ConfigurationSection t = ts.getConfigurationSection(id);
                if (t == null) {
                    continue;
                }
                try {
                    String material = t.getString("material", "").toUpperCase(Locale.ROOT);
                    if (!validMaterial.test(material)) {
                        problems.add("裝備樣板 " + id + " 的 material " + material + " 不存在");
                        continue;
                    }
                    GearSlot slot = GearSlot.find(t.getString("slot")).orElseThrow(() ->
                            new IllegalArgumentException("slot 必須是 weapon、helmet、chest、legs、boots 或 offhand"));
                    List<StatModifier> base = new ArrayList<>();
                    for (Map<?, ?> m : t.getMapList("stats")) {
                        base.add(new StatModifier(String.valueOf(m.get("stat")),
                                StatModifier.Operation.parse(String.valueOf(m.get("op") == null ? "add" : m.get("op"))),
                                Double.parseDouble(String.valueOf(m.get("amount")))));
                    }
                    templates.put(id, new GearTemplate(id, t.getString("name", id), material, slot,
                            t.getInt("level", 1), base, t.getInt("model-data", 0)));
                } catch (RuntimeException ex) {
                    problems.add("裝備樣板 " + id + "：" + ex.getMessage());
                }
            }
        }

        ConfigurationSection e = cfg.getConfigurationSection("enhance");
        int maxEnhance = e == null ? 10 : e.getInt("max", 10);
        List<Double> rates = e == null ? List.of() : e.getDoubleList("success-rates");
        List<Long> costs = new ArrayList<>();
        if (e != null) {
            for (double c : e.getDoubleList("costs")) {
                try {
                    costs.add(Money.fromDecimal(c));
                } catch (IllegalArgumentException ex) {
                    problems.add("enhance.costs 金額無效：" + c);
                }
            }
        }
        List<Integer> mats = e == null ? List.of() : e.getIntegerList("material-counts");
        String material = e == null ? "AMETHYST_SHARD" : e.getString("material", "AMETHYST_SHARD").toUpperCase(Locale.ROOT);
        if (!validMaterial.test(material)) {
            problems.add("enhance.material " + material + " 不存在");
        }
        long repairPerPoint = 0;
        try {
            repairPerPoint = Money.fromDecimal(cfg.getDouble("repair.cost-per-durability", 0.5));
        } catch (IllegalArgumentException ex) {
            problems.add("repair.cost-per-durability 無效");
        }
        try {
            return new GearSettings(enabled, currency, new GearRules(rarities, affixes, templates, maxEnhance, rates,
                    costs, material, mats, e == null ? 0.06 : e.getDouble("bonus-per-level", 0.06), repairPerPoint));
        } catch (IllegalArgumentException ex) {
            problems.add("equipment.yml：" + ex.getMessage());
            return null;
        }
    }

    private static Set<GearSlot> slots(List<String> raw, String id) {
        Set<GearSlot> out = EnumSet.noneOf(GearSlot.class);
        for (String s : raw) {
            switch (s.trim().toLowerCase(Locale.ROOT)) {
                case "all" -> out.addAll(EnumSet.allOf(GearSlot.class));
                case "armor" -> out.addAll(EnumSet.of(GearSlot.HELMET, GearSlot.CHEST, GearSlot.LEGS, GearSlot.BOOTS));
                default -> out.add(GearSlot.find(s).orElseThrow(() ->
                        new IllegalArgumentException("未知的部位 " + s)));
            }
        }
        return out;
    }
}
