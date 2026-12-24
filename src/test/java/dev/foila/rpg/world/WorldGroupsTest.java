package dev.foila.rpg.world;

import dev.foila.rpg.inventory.WorldInventoryConfig;
import dev.foila.rpg.inventory.WorldInventorySettings;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

class WorldGroupsTest {

    private static final Set<String> CURRENCIES = Set.of("rpg", "city");

    private static YamlConfiguration bundled() throws Exception {
        try (var in = WorldGroupsTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void bundledDefaultsPutEveryCityWorldIncludingPvpInCity() throws Exception {
        WorldGroups g = WorldGroupsConfig.load(bundled(), CURRENCIES);
        for (String w : List.of("city", "CITY", "city_2", "city_pvp", "city_pvp_arena", "city_nether")) {
            Assertions.assertEquals("city", g.inventoryGroupOf(w), w);
            Assertions.assertEquals("city", g.walletOf(w), w);
        }
        WorldGroups.Match wild = g.match("world");
        Assertions.assertEquals("rpg", wild.inventoryGroup());
        Assertions.assertEquals("rpg", wild.wallet());
        Assertions.assertTrue(wild.unclassified(), "沒有規則符合：標記為沒有歸類（會寫進 log）");
        Assertions.assertFalse(g.match("city_2").unclassified());
        Assertions.assertEquals("rpg", g.inventoryGroupOf("mycity"), "萬用字元要符合整個名稱");
    }

    @Test
    void mostSpecificPatternWinsAndWalletsCanSpanInventoryGroups() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("world-groups.default-inventory", "rpg");
        c.set("world-groups.inventories.rpg", List.of());
        c.set("world-groups.inventories.city", List.of("city", "city_*"));
        c.set("world-groups.inventories.city-pvp", List.of("city_pvp*", "duel_?"));
        c.set("world-groups.inventories.dungeon", List.of("em_*"));
        c.set("world-groups.default-wallet", "rpg");
        c.set("world-groups.wallets.rpg", List.of("rpg", "dungeon"));
        c.set("world-groups.wallets.city", List.of("city", "city-pvp"));
        WorldGroups g = WorldGroupsConfig.load(c, CURRENCIES);

        Assertions.assertEquals("city", g.inventoryGroupOf("city_ruins"));
        Assertions.assertEquals("city-pvp", g.inventoryGroupOf("city_pvp_1"), "city_pvp* 固定字比 city_* 多，優先");
        Assertions.assertEquals("city-pvp", g.inventoryGroupOf("duel_a"));
        Assertions.assertEquals("rpg", g.inventoryGroupOf("duel_ab"), "? 只代表一個字");
        Assertions.assertEquals("city", g.walletOf("city_pvp_1"), "背包分開、錢包共用城市幣");
        Assertions.assertEquals("dungeon", g.inventoryGroupOf("em_sewers"));
        Assertions.assertEquals("rpg", g.walletOf("em_sewers"));
        Assertions.assertEquals("city-pvp", g.inventoryGroupOf("city_pvp_1_the_end"), "維度跟著主世界");
    }

    @Test
    void walletsNotCoveringAGroupFallBackToDefaultWallet() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("world-groups.default-inventory", "rpg");
        c.set("world-groups.inventories.city", List.of("city_*"));
        c.set("world-groups.inventories.arena", List.of("arena"));
        c.set("world-groups.default-wallet", "rpg");
        c.set("world-groups.wallets.city", List.of("city"));
        c.set("world-groups.include-dimensions", false);
        WorldGroups g = WorldGroupsConfig.load(c, CURRENCIES);
        Assertions.assertEquals("rpg", g.walletOf("arena"));
        Assertions.assertEquals("city", g.inventoryGroupOf("city_a_nether"), "city_* 本身就符合 city_a_nether");
    }

    @Test
    void invalidGroupsAreAllReported() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("world-groups.default-inventory", "Bad Name");
        c.set("world-groups.inventories.city", List.of("w1", "x_*"));
        c.set("world-groups.inventories.rpg", List.of("W1"));
        c.set("world-groups.inventories.UPPER", List.of("u"));
        c.set("world-groups.default-wallet", "gold");
        c.set("world-groups.wallets.city", List.of("city", "nope"));
        c.set("world-groups.wallets.rpg", List.of("city"));
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> WorldGroupsConfig.load(c, CURRENCIES));
        String m = ex.getMessage();
        Assertions.assertTrue(m.contains("default-inventory"), m);
        Assertions.assertTrue(m.contains("同時列在群組"), m);
        Assertions.assertTrue(m.contains("UPPER"), m);
        Assertions.assertTrue(m.contains("不存在的背包群組 nope"), m);
        Assertions.assertTrue(m.contains("同時列在錢包"), m);
    }

    @Test
    void walletWithoutCurrencyIsRejected() {
        YamlConfiguration c = new YamlConfiguration();
        c.set("world-groups.default-inventory", "rpg");
        c.set("world-groups.inventories.pvp", List.of("pvp_*"));
        c.set("world-groups.default-wallet", "rpg");
        c.set("world-groups.wallets.pvpcoin", List.of("pvp"));
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> WorldGroupsConfig.load(c, CURRENCIES));
        Assertions.assertTrue(ex.getMessage().contains("pvpcoin"), ex.getMessage());
    }

    @Test
    void inventorySettingsFollowReloadedGroups() throws Exception {
        YamlConfiguration cfg = bundled();
        WorldGroupsRef ref = WorldGroupsRef.of(WorldGroupsConfig.load(cfg, CURRENCIES));
        WorldInventorySettings s = WorldInventoryConfig.load(cfg, ref);
        Assertions.assertEquals("city", s.groupOf("city_pvp"));

        cfg.set("world-groups.inventories.city-pvp", List.of("city_pvp*"));
        cfg.set("world-groups.wallets.city", List.of("city", "city-pvp"));
        ref.set(WorldGroupsConfig.load(cfg, CURRENCIES));
        Assertions.assertEquals("city-pvp", s.groupOf("city_pvp"), "重新載入後背包立即用新分組");
        Assertions.assertEquals("city", ref.get().walletOf("city_pvp"), "錢包仍是城市幣");
    }
}
