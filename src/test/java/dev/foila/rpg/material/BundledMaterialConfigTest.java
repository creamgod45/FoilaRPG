package dev.foila.rpg.material;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 插件內建的 materials.yml、exchange.yml 讀得進來，兌換表扣的素材都在素材清單裡。 */
class BundledMaterialConfigTest {

    private static YamlConfiguration load(String name) throws Exception {
        try (var in = BundledMaterialConfigTest.class.getClassLoader().getResourceAsStream(name)) {
            Assertions.assertNotNull(in, name);
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void bundledDefaultsLoadCleanly() throws Exception {
        List<String> problems = new ArrayList<>();
        MaterialSettings m = MaterialSettings.load(load("materials.yml"), x -> true, problems);
        ExchangeSettings e = ExchangeSettings.load(load("exchange.yml"), x -> true, problems);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertEquals(2, load("materials.yml").getInt("config-version"));
        Assertions.assertEquals(2, load("exchange.yml").getInt("config-version"));
        Assertions.assertTrue(m.items().size() >= 300, "怪物素材與信物 300 種：" + m.items().size());
        Assertions.assertEquals(152, e.recipes().size());
        Assertions.assertEquals(16, e.categories().size());
        for (ExchangeSettings.Recipe r : e.recipes()) {
            Assertions.assertTrue(e.categories().containsKey(r.category()), r.id());
            for (Map.Entry<String, Long> c : r.cost().entrySet()) {
                Assertions.assertTrue(m.items().containsKey(c.getKey()), r.id() + " 扣的 " + c.getKey() + " 不在素材清單");
            }
        }
        ExchangeSettings.Recipe first = e.recipes().get(0);
        Assertions.assertEquals("mythic:WPN_CrimsonSwordsman", first.result().key());
        Assertions.assertEquals(Map.of("mythic:MAT_CrimsonSwordsman", 4L, "mythic:TOKEN_CrimsonSwordsman", 1L), first.cost());
        Assertions.assertEquals(10, e.in("cw_crimson_legion").size(), "每個地區 10 把");
        Assertions.assertTrue(m.autoPatterns().stream().anyMatch(g -> g.matches("EXP_MAT_NewMob")));
    }
}
