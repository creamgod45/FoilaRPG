package dev.foila.rpg.config.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 設定檔遷移步驟用的固定預設內容（src/main/resources/migration/ 下的檔案）。
 * 這些檔案跟著遷移步驟一起「發布」，之後不可修改，所以步驟的結果不會因為日後改了插件內附的預設檔而變動。
 */
final class FrozenDefaults {

    private FrozenDefaults() {
    }

    static YamlConfiguration load(String resource) {
        try (InputStream in = FrozenDefaults.class.getResourceAsStream("/migration/" + resource)) {
            if (in == null) {
                throw new IllegalStateException("插件內缺少遷移用的預設檔 migration/" + resource);
            }
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("讀取 migration/" + resource + " 失敗：" + ex.getMessage(), ex);
        }
    }

    /** 區段轉成巢狀 Map（給 {@code set(path, map)} 建立新區段用）。 */
    static Map<String, Object> toMap(ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : section.getKeys(false)) {
            Object v = section.get(k);
            out.put(k, v instanceof ConfigurationSection s ? toMap(s) : v);
        }
        return out;
    }
}
