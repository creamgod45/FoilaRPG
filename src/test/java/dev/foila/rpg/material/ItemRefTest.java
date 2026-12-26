package dev.foila.rpg.material;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class ItemRefTest {

    @Test
    void parsesAllKinds() {
        Assertions.assertEquals("mythic:FireCrystal", ItemRef.parse("mythic:FireCrystal").key());
        Assertions.assertEquals("mythic:FireCrystal", ItemRef.parse("mm:FireCrystal").key());
        Assertions.assertEquals("vanilla:IRON_INGOT", ItemRef.parse("iron_ingot").key());
        Assertions.assertEquals("vanilla:IRON_INGOT", ItemRef.parse("minecraft:iron_ingot").key());
        ItemRef g = ItemRef.parse("gear:wild_axe:Epic");
        Assertions.assertEquals(ItemRef.Kind.GEAR, g.kind());
        Assertions.assertEquals("wild_axe", g.id());
        Assertions.assertEquals("epic", g.extra());
        Assertions.assertEquals("accessory:owl_earring", ItemRef.parse("acc:owl_earring").key());
        Assertions.assertTrue(ItemRef.parse("mythic:X").storable());
        Assertions.assertFalse(ItemRef.parse("gear:x").storable());
        Assertions.assertThrows(IllegalArgumentException.class, () -> ItemRef.parse("foo:bar"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> ItemRef.parse(" "));
        Assertions.assertTrue(ItemRef.tryParse("mythic:").isEmpty());
    }

    @Test
    void globMatchesIgnoringCase() {
        Glob g = new Glob("Mat_*");
        Assertions.assertTrue(g.matches("mat_wolf_fang"));
        Assertions.assertFalse(g.matches("Sword_Mat"));
        Assertions.assertTrue(new Glob("*_Ore?").matches("Iron_Ore1"));
        Assertions.assertFalse(new Glob("a.b").matches("axb"), "點要照字面比對");
    }

    @Test
    void affordableUsesTheScarcestMaterial() {
        ExchangeSettings.Recipe r = new ExchangeSettings.Recipe("x", ItemRef.parse("mythic:Sword"), 1, "", 0, "",
                Map.of("mythic:A", 10L, "vanilla:B", 3L), false, 10, List.of(), "");
        Assertions.assertEquals(2, r.affordable(Map.of("mythic:A", 25L, "vanilla:B", 100L), 10));
        Assertions.assertEquals(0, r.affordable(Map.of("mythic:A", 25L), 10));
        Assertions.assertEquals(3, r.affordable(Map.of("mythic:A", 1000L, "vanilla:B", 1000L), 3));
    }
}
