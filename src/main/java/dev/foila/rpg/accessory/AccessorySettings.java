package dev.foila.rpg.accessory;

import dev.foila.rpg.core.StatModifier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * accessories.yml：飾品欄位與飾品。跟 CityGen 的收納裝備（/cggear）完全分開：自己的欄位、自己的資料表。
 *
 * @param enabled  是否啟用
 * @param groups   能用的進度群組（預設只有 rpg；城市不帶 RPG 的加成）
 * @param slots    飾品欄（依設定順序；同一類有幾格就展開成幾個，例如 ring_1、ring_2）
 * @param types    飾品類別（necklace、ring…）→ 顯示名稱
 * @param defs     飾品
 */
public record AccessorySettings(boolean enabled, Set<String> groups, List<Slot> slots, Map<String, String> types,
                                Map<String, Def> defs) {

    /** 一個飾品欄。 */
    public record Slot(String id, String type, String name, String icon) {
    }

    /** 藥水效果：amplifier 0 = 一級。 */
    public record Effect(String type, int amplifier) {
    }

    /**
     * 一種飾品。
     *
     * @param mythic MythicMobs 物品的內部名稱：設定了就把那種 MythicMobs 物品也當成這個飾品（空白＝只認 FoilaRPG 發的）
     * @param unique 同一個人只能戴一個
     */
    public record Def(String id, String name, String type, String material, int modelData, int level,
                      List<StatModifier> stats, List<Effect> effects, List<String> lore, String mythic,
                      boolean unique) {
    }

    public static final AccessorySettings DISABLED = new AccessorySettings(false, Set.of(), List.of(), Map.of(), Map.of());

    public boolean allowed(String group) {
        return enabled && groups.contains(group);
    }

    public Optional<Slot> slot(String id) {
        return slots.stream().filter(s -> s.id().equals(id)).findFirst();
    }

    /**
     * @param validMaterial 原版材質是否存在
     * @param validEffect   藥水效果名稱是否存在（例如 speed、night_vision）
     */
    public static AccessorySettings load(FileConfiguration cfg, Predicate<String> validMaterial,
                                         Predicate<String> validEffect, List<String> problems) {
        boolean enabled = cfg.getBoolean("enabled", true);
        Set<String> groups = new LinkedHashSet<>(cfg.getStringList("groups"));
        if (!cfg.isSet("groups")) {
            groups.add("rpg");
        }
        List<Slot> slots = new ArrayList<>();
        Map<String, String> types = new LinkedHashMap<>();
        ConfigurationSection ss = cfg.getConfigurationSection("slots");
        if (ss != null) {
            for (String type : ss.getKeys(false)) {
                ConfigurationSection s = ss.getConfigurationSection(type);
                if (s == null) {
                    continue;
                }
                String name = s.getString("name", type);
                int count = Math.max(0, Math.min(6, s.getInt("count", 1)));
                String icon = s.getString("icon", "GRAY_STAINED_GLASS_PANE").toUpperCase(Locale.ROOT);
                if (!validMaterial.test(icon)) {
                    problems.add("accessories.yml 欄位 " + type + " 的 icon " + icon + " 不存在");
                    icon = "GRAY_STAINED_GLASS_PANE";
                }
                types.put(type, name);
                for (int i = 1; i <= count; i++) {
                    slots.add(new Slot(count == 1 ? type : type + "_" + i, type, count == 1 ? name : name + " " + i, icon));
                }
            }
        }
        if (slots.size() > 14) {
            problems.add("accessories.yml 飾品欄最多 14 格，多的不顯示");
            slots = new ArrayList<>(slots.subList(0, 14));
        }
        Map<String, Def> defs = new LinkedHashMap<>();
        ConfigurationSection ds = cfg.getConfigurationSection("accessories");
        if (ds != null) {
            for (String id : ds.getKeys(false)) {
                ConfigurationSection d = ds.getConfigurationSection(id);
                if (d == null) {
                    continue;
                }
                try {
                    String type = d.getString("type", "");
                    if (!types.containsKey(type)) {
                        throw new IllegalArgumentException("type " + type + " 不是 slots 裡的飾品類別");
                    }
                    String material = d.getString("material", "GOLD_NUGGET").toUpperCase(Locale.ROOT);
                    if (!validMaterial.test(material)) {
                        throw new IllegalArgumentException("material " + material + " 不存在");
                    }
                    List<StatModifier> stats = new ArrayList<>();
                    for (Map<?, ?> m : d.getMapList("stats")) {
                        stats.add(new StatModifier(String.valueOf(m.get("stat")),
                                StatModifier.Operation.parse(String.valueOf(m.get("op") == null ? "add" : m.get("op"))),
                                Double.parseDouble(String.valueOf(m.get("amount")))));
                    }
                    List<Effect> effects = new ArrayList<>();
                    for (Map<?, ?> m : d.getMapList("effects")) {
                        String t = String.valueOf(m.get("type")).toLowerCase(Locale.ROOT);
                        if (!validEffect.test(t)) {
                            throw new IllegalArgumentException("藥水效果 " + t + " 不存在");
                        }
                        Object amp = m.get("amplifier");
                        int a = amp == null ? 0 : Integer.parseInt(String.valueOf(amp));
                        effects.add(new Effect(t, Math.max(0, Math.min(9, a))));
                    }
                    defs.put(id, new Def(id, d.getString("name", id), type, material, d.getInt("model-data", 0),
                            Math.max(0, d.getInt("level", 0)), List.copyOf(stats), List.copyOf(effects),
                            List.copyOf(d.getStringList("lore")), d.getString("mythic", ""), d.getBoolean("unique", false)));
                } catch (RuntimeException ex) {
                    problems.add("accessories.yml 飾品 " + id + "：" + ex.getMessage());
                }
            }
        }
        return new AccessorySettings(enabled, Set.copyOf(groups), List.copyOf(slots), Collections.unmodifiableMap(types),
                Collections.unmodifiableMap(defs));
    }
}
