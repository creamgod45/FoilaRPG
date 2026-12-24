package dev.foila.rpg.bag;

import dev.foila.rpg.inventory.WorldInventorySettings;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 讀取並驗證 config.yml 的 {@code bags} 區段。錯誤一次列出後拋出 IllegalArgumentException。 */
public final class BagConfig {

    /** item_model 的格式（NamespacedKey）。 */
    static final java.util.regex.Pattern MODEL = java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    /** 伺服器材質包有附圖的種類（assets/foila/items/bag_small.json、bag_large.json）；其他種類預設不設模型。 */
    static String defaultModel(String id) {
        return id.equals("small") || id.equals("large") ? "foila:bag_" + id : "";
    }

    private BagConfig() {
    }

    /** 只檢查材質名稱格式（測試與遷移檢查用；沒有伺服器時無法查材質表）。 */
    public static BagSettings load(ConfigurationSection root) {
        return load(root, name -> name.matches("[A-Z0-9_]+"));
    }

    /** 伺服器上使用：材質必須是存在的物品。 */
    public static boolean isRealItem(String name) {
        Material m = Material.matchMaterial(name);
        return m != null && m.isItem() && !m.isAir();
    }

    /**
     * @param isItem 材質名稱（大寫）是否為有效物品
     */
    public static BagSettings load(ConfigurationSection root, java.util.function.Predicate<String> isItem) {
        ConfigurationSection c = root.getConfigurationSection("bags");
        if (c == null) {
            return BagSettings.DISABLED;
        }
        List<String> problems = new ArrayList<>();
        boolean enabled = c.getBoolean("enabled", false);
        int saveTicks = c.getInt("save-ticks", 20);
        if (saveTicks < 1 || saveTicks > 1200) {
            problems.add("bags.save-ticks 必須介於 1 與 1200 之間");
        }

        Map<String, BagType> types = new LinkedHashMap<>();
        ConfigurationSection ts = c.getConfigurationSection("types");
        if (ts != null) {
            for (String id : ts.getKeys(false)) {
                String p = "bags.types." + id;
                if (!WorldInventorySettings.GROUP_ID.matcher(id).matches()) {
                    problems.add(p + "：種類代號只能用小寫英數、底線、連字號（1 到 32 字）");
                    continue;
                }
                ConfigurationSection t = ts.getConfigurationSection(id);
                if (t == null) {
                    problems.add(p + " 必須是一個區段（name、material、rows、groups）");
                    continue;
                }
                String name = t.getString("name", id);
                String material = String.valueOf(t.getString("material", "LEATHER")).trim().toUpperCase(Locale.ROOT);
                if (material.startsWith("MINECRAFT:")) {
                    material = material.substring("MINECRAFT:".length());
                }
                if (!isItem.test(material)) {
                    problems.add(p + ".material 不是有效的物品材質：" + material);
                } else if (material.equals("BUNDLE") || material.endsWith("_BUNDLE") || material.endsWith("SHULKER_BOX")) {
                    problems.add(p + ".material 不可用 " + material + "（這種物品本身會在物品上存東西）");
                }
                int rows = t.getInt("rows", 1);
                if (rows < 1 || rows > 6) {
                    problems.add(p + ".rows 必須介於 1 與 6 之間（每列 9 格）");
                }
                Set<String> groups = new HashSet<>();
                for (String g : t.getStringList("groups")) {
                    String gid = g.trim();
                    if (!WorldInventorySettings.GROUP_ID.matcher(gid).matches()) {
                        problems.add(p + ".groups 有不合格的群組名稱：" + g);
                    } else {
                        groups.add(gid);
                    }
                }
                String model = t.getString("model", defaultModel(id)).trim().toLowerCase(Locale.ROOT);
                if (model.equals("none")) {
                    model = "";
                }
                if (!model.isEmpty() && !MODEL.matcher(model).matches()) {
                    problems.add(p + ".model 格式要像 foila:bag_small（命名空間:路徑，小寫英數、底線、連字號、點、斜線），"
                            + "或留空不設定：" + model);
                }
                types.put(id, new BagType(id, name, material, rows, groups, model));
            }
        }
        if (enabled && types.isEmpty()) {
            problems.add("bags.types 至少要有一種提袋");
        }

        Set<String> deny = new HashSet<>();
        for (String raw : c.getStringList("deny-materials")) {
            String name = raw.trim().toUpperCase(Locale.ROOT);
            if (name.startsWith("MINECRAFT:")) {
                name = name.substring("MINECRAFT:".length());
            }
            if (!isItem.test(name)) {
                problems.add("bags.deny-materials 有不認得的材質：" + raw);
            } else {
                deny.add(name);
            }
        }

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return new BagSettings(enabled, saveTicks, types, deny);
    }
}
