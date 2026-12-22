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

    private BagConfig() {
    }

    public static BagSettings load(ConfigurationSection root) {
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
                Material m = Material.matchMaterial(material);
                if (m == null || !m.isItem() || m.isAir()) {
                    problems.add(p + ".material 不是有效的物品材質：" + material);
                } else if (m == Material.BUNDLE || material.endsWith("_BUNDLE") || material.endsWith("SHULKER_BOX")) {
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
                types.put(id, new BagType(id, name, m == null ? material : m.name(), rows, groups));
            }
        }
        if (enabled && types.isEmpty()) {
            problems.add("bags.types 至少要有一種提袋");
        }

        Set<String> deny = new HashSet<>();
        for (String raw : c.getStringList("deny-materials")) {
            Material m = Material.matchMaterial(raw.trim());
            if (m == null) {
                problems.add("bags.deny-materials 有不認得的材質：" + raw);
            } else {
                deny.add(m.name());
            }
        }

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return new BagSettings(enabled, saveTicks, types, deny);
    }
}
