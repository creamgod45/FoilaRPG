package dev.foila.rpg.bag;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

class BagConfigTest {

    private static YamlConfiguration bundled() throws Exception {
        try (var in = BagConfigTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void bundledDefaultsAreDisabledWithTwoTypes() throws Exception {
        BagSettings s = BagConfig.load(bundled());
        Assertions.assertFalse(s.enabled());
        Assertions.assertEquals(Set.of("small", "large"), s.types().keySet());
        Assertions.assertEquals(18, s.type("small").orElseThrow().size());
        Assertions.assertEquals(36, s.type("large").orElseThrow().size());
        Assertions.assertTrue(s.type("small").orElseThrow().allowedIn("city"), "groups 空 = 任何群組");
        Assertions.assertEquals(20, s.saveTicks());
    }

    @Test
    void materialNamesAreNormalized() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("bags.types.a.material", "minecraft:leather");
        c.set("bags.deny-materials", List.of("shulker_box"));
        BagSettings s = BagConfig.load(c, n -> Set.of("LEATHER", "SHULKER_BOX").contains(n));
        Assertions.assertEquals("LEATHER", s.type("a").orElseThrow().material());
        Assertions.assertEquals(Set.of("SHULKER_BOX"), s.denyMaterials());
    }

    @Test
    void groupsLimitWhereABagOpens() {
        BagType t = new BagType("x", "X", "LEATHER", 1, Set.of("rpg"));
        Assertions.assertTrue(t.allowedIn("rpg"));
        Assertions.assertFalse(t.allowedIn("city"));
    }

    @Test
    void badValuesAreAllReported() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("bags.enabled", true);
        c.set("bags.save-ticks", 0);
        c.set("bags.types.Big.rows", 2);
        c.set("bags.types.small.rows", 7);
        c.set("bags.types.small.material", "BUNDLE");
        c.set("bags.types.small.groups", List.of("Bad Group"));
        c.set("bags.types.odd.material", "NOT_A_THING");
        c.set("bags.deny-materials", List.of("NOPE"));
        java.util.function.Predicate<String> known = n -> Set.of("LEATHER", "BUNDLE", "SHULKER_BOX").contains(n);
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> BagConfig.load(c, known));
        String m = ex.getMessage();
        for (String part : List.of("save-ticks", "Big", "rows", "BUNDLE", "Bad Group", "NOT_A_THING", "NOPE")) {
            Assertions.assertTrue(m.contains(part), part + " 沒有被回報：" + m);
        }
    }

    @Test
    void defaultTypesGetPackModelsOthersNone() throws Exception {
        BagSettings s = BagConfig.load(bundled());
        Assertions.assertEquals("foila:bag_small", s.type("small").orElseThrow().model());
        Assertions.assertEquals("foila:bag_large", s.type("large").orElseThrow().model());
        YamlConfiguration c = new YamlConfiguration();
        c.set("bags.types.city-bag.material", "LEATHER");
        c.set("bags.types.small.material", "LEATHER");
        c.set("bags.types.small.model", "none");
        BagSettings t = BagConfig.load(c);
        Assertions.assertEquals("", t.type("city-bag").orElseThrow().model(), "材質包沒附圖的種類不設模型");
        Assertions.assertEquals("", t.type("small").orElseThrow().model(), "none = 不設模型");
    }

    @Test
    void customModelIsValidated() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("bags.types.a.material", "LEATHER");
        c.set("bags.types.a.model", "Foila:Bag A");
        Assertions.assertThrows(IllegalArgumentException.class, () -> BagConfig.load(c));
        c.set("bags.types.a.model", "mypack:bags/a");
        Assertions.assertEquals("mypack:bags/a", BagConfig.load(c).type("a").orElseThrow().model());
    }
}
