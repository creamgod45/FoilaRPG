package dev.foila.rpg.inventory;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

class WorldInventoryConfigTest {

    private static YamlConfiguration bundled() throws Exception {
        try (var in = WorldInventoryConfigTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void bundledDefaultsAreDisabledAndValid() throws Exception {
        WorldInventorySettings s = WorldInventoryConfig.load(bundled());
        Assertions.assertFalse(s.enabled(), "預設關閉，裝上去不會動到任何人的背包");
        Assertions.assertEquals("rpg", s.defaultGroup());
        Assertions.assertEquals("city", s.groupOf("city"));
        Assertions.assertEquals("rpg", s.groupOf("world"));
        Assertions.assertEquals(EnumSet.allOf(InventoryAspect.class), s.separate());
        Assertions.assertTrue(s.savePlayerFileAfterSwitch());
        Assertions.assertEquals(5, s.safetyCheckSeconds());
    }

    @Test
    void missingSectionMeansDisabled() {
        Assertions.assertFalse(WorldInventoryConfig.load(new YamlConfiguration()).enabled());
    }

    @Test
    void customGroupsAndSharedAspects() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("world-inventories.enabled", true);
        c.set("world-inventories.default-group", "wild");
        c.set("world-inventories.groups.city", List.of("City_A", "city_b"));
        c.set("world-inventories.groups.arena", List.of("duel"));
        c.set("world-inventories.separate", List.of("inventory", "ender_chest"));
        c.set("world-inventories.include-dimensions", false);
        WorldInventorySettings s = WorldInventoryConfig.load(c);
        Assertions.assertEquals("city", s.groupOf("city_a"));
        Assertions.assertEquals("wild", s.groupOf("city_a_nether"), "關閉 include-dimensions 時不跟");
        Assertions.assertEquals("arena", s.groupOf("duel"));
        Assertions.assertEquals("wild", s.groupOf("anything"));
        Assertions.assertEquals(Set.of(InventoryAspect.INVENTORY, InventoryAspect.ENDER_CHEST), s.separate());
    }

    @Test
    void badValuesAreAllReported() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("world-inventories.enabled", true);
        c.set("world-inventories.default-group", "Bad Name");
        c.set("world-inventories.groups.city", List.of("w1"));
        c.set("world-inventories.groups.rpg", List.of("W1"));
        c.set("world-inventories.groups.UPPER", List.of("x"));
        c.set("world-inventories.separate", List.of("inventory", "armor"));
        c.set("world-inventories.safety-check-seconds", 999);
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> WorldInventoryConfig.load(c));
        String m = ex.getMessage();
        Assertions.assertTrue(m.contains("default-group"), m);
        Assertions.assertTrue(m.contains("同時列在群組"), m);
        Assertions.assertTrue(m.contains("UPPER"), m);
        Assertions.assertTrue(m.contains("armor"), m);
        Assertions.assertTrue(m.contains("safety-check-seconds"), m);

        YamlConfiguration none = new YamlConfiguration();
        none.set("world-inventories.enabled", true);
        none.set("world-inventories.separate", List.of());
        Assertions.assertThrows(IllegalArgumentException.class, () -> WorldInventoryConfig.load(none));
    }
}
