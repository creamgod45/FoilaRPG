package dev.foila.rpg.material;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * materials.yml：素材倉庫認得哪些素材、分類、哪些世界群組能用。
 *
 * @param enabled         是否啟用素材倉庫
 * @param groups          能用的進度群組（預設只有 rpg）
 * @param clickDeposit    角色選單、素材倉庫、快速收納、兌換介面開著時，點自己背包的素材就收進倉庫
 * @param categories      分類（依設定順序）
 * @param defaultCategory 沒寫分類的素材放哪一類
 * @param items           明確列出的素材：代號 → 設定
 * @param autoGroups      MythicMobs 物品的 Group 在這裡面就自動當素材
 * @param autoPatterns    MythicMobs 物品的內部名稱符合這些萬用字元就自動當素材
 * @param autoCategory    自動認得的 MythicMobs 素材放哪一類
 */
public record MaterialSettings(boolean enabled, Set<String> groups, boolean clickDeposit,
                               Map<String, Category> categories, String defaultCategory,
                               Map<String, Entry> items, Set<String> autoGroups, List<Glob> autoPatterns,
                               String autoCategory) {

    public record Category(String id, String name, String icon) {
    }

    /** 一種明確列出的素材：name 空白時用物品本身的名稱。 */
    public record Entry(ItemRef ref, String category, String name) {
    }

    public static final MaterialSettings DISABLED = new MaterialSettings(false, Set.of(), false, Map.of(), "other",
            Map.of(), Set.of(), List.of(), "other");

    public Category category(String id) {
        Category c = categories.get(id);
        return c != null ? c : new Category(id, id, "CHEST");
    }

    public boolean allowed(String group) {
        return enabled && groups.contains(group);
    }

    /**
     * @param validMaterial 原版材質名稱是否存在（伺服器上用 Material.matchMaterial，測試傳 m -> true）
     */
    public static MaterialSettings load(FileConfiguration cfg, Predicate<String> validMaterial, List<String> problems) {
        boolean enabled = cfg.getBoolean("enabled", true);
        Set<String> groups = new LinkedHashSet<>(cfg.getStringList("groups"));
        if (!cfg.isSet("groups")) {
            groups.add("rpg");
        }
        Map<String, Category> cats = new LinkedHashMap<>();
        ConfigurationSection cs = cfg.getConfigurationSection("categories");
        if (cs != null) {
            for (String id : cs.getKeys(false)) {
                ConfigurationSection c = cs.getConfigurationSection(id);
                String name = c == null ? cs.getString(id, id) : c.getString("name", id);
                String icon = c == null ? "CHEST" : c.getString("icon", "CHEST").toUpperCase(java.util.Locale.ROOT);
                if (!validMaterial.test(icon)) {
                    problems.add("materials.yml 分類 " + id + " 的 icon " + icon + " 不存在");
                    icon = "CHEST";
                }
                cats.put(id, new Category(id, name, icon));
            }
        }
        String def = cfg.getString("default-category", "other");
        if (!cats.containsKey(def)) {
            cats.put(def, new Category(def, "其他", "CHEST"));
        }
        Map<String, Entry> items = new LinkedHashMap<>();
        ConfigurationSection is = cfg.getConfigurationSection("items");
        if (is != null) {
            for (String raw : is.getKeys(false)) {
                ItemRef ref;
                try {
                    ref = ItemRef.parse(raw);
                } catch (IllegalArgumentException ex) {
                    problems.add("materials.yml items：" + ex.getMessage());
                    continue;
                }
                if (!ref.storable()) {
                    problems.add("materials.yml items：" + raw + " 不能放進素材倉庫（只能用 mythic: 或 vanilla:）");
                    continue;
                }
                if (ref.kind() == ItemRef.Kind.VANILLA && !validMaterial.test(ref.id())) {
                    problems.add("materials.yml items：原版材質 " + ref.id() + " 不存在");
                    continue;
                }
                String cat;
                String name = "";
                ConfigurationSection e = is.getConfigurationSection(raw);
                if (e != null) {
                    cat = e.getString("category", def);
                    name = e.getString("name", "");
                } else {
                    cat = is.getString(raw, def);
                }
                if (!cats.containsKey(cat)) {
                    problems.add("materials.yml items：" + raw + " 的分類 " + cat + " 沒有定義，改放 " + def);
                    cat = def;
                }
                items.put(ref.key(), new Entry(ref, cat, name == null ? "" : name));
            }
        }
        ConfigurationSection auto = cfg.getConfigurationSection("mythic-auto");
        Set<String> autoGroups = new LinkedHashSet<>();
        List<Glob> patterns = new ArrayList<>();
        String autoCat = def;
        if (auto != null) {
            for (String g : auto.getStringList("groups")) {
                autoGroups.add(g.toLowerCase(java.util.Locale.ROOT));
            }
            for (String p : auto.getStringList("patterns")) {
                if (!p.isBlank()) {
                    patterns.add(new Glob(p.trim()));
                }
            }
            autoCat = auto.getString("category", def);
            if (!cats.containsKey(autoCat)) {
                problems.add("materials.yml mythic-auto.category " + autoCat + " 沒有定義，改用 " + def);
                autoCat = def;
            }
        }
        return new MaterialSettings(enabled, Set.copyOf(groups), cfg.getBoolean("click-deposit", true),
                java.util.Collections.unmodifiableMap(cats), def,
                java.util.Collections.unmodifiableMap(items), Set.copyOf(autoGroups), List.copyOf(patterns), autoCat);
    }
}
