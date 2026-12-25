package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

/**
 * 玩家模式紀錄：換世界事件漏掉（Folia 的跨世界傳送、死亡重生）時，用實際所在的世界再比對一次就會補回來，
 * 屬性選單、殺怪經驗讀到的是城市那份。
 */
class PlayerModeTrackerTest {

    private static PlayerModeTracker bundled() throws Exception {
        YamlConfiguration cfg;
        try (var in = PlayerModeTrackerTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            Assertions.assertNotNull(in);
            cfg = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        WorldGroups groups = WorldGroupsConfig.load(cfg, Set.of("rpg", "city"));
        WorldModeRules rules = WorldModeConfig.load(cfg, groups.inventoryGroups());
        return new PlayerModeTracker(w -> rules.modeOfGroup(groups.inventoryGroupOf(w)),
                w -> rules.progressionOfGroup(groups.inventoryGroupOf(w)));
    }

    @Test
    void missedWorldChangeIsCaughtByTheNextObservation() throws Exception {
        PlayerModeTracker t = bundled();
        UUID id = UUID.randomUUID();

        PlayerModeTracker.Change join = t.observe(id, "world");
        Assertions.assertNull(join.modeBefore(), "第一次紀錄");
        Assertions.assertFalse(join.modeChanged(), "進服不算模式切換");
        Assertions.assertEquals(WorldMode.RPG, t.mode(id).orElseThrow());
        Assertions.assertEquals("rpg", t.progression(id).orElseThrow());

        // 傳到 city 但沒有換世界事件：紀錄還停在 RPG 世界（這就是 city 開屬性選單看到 RPG 屬性的原因）
        Assertions.assertEquals(WorldMode.RPG, t.mode(id).orElseThrow());

        // 補比對（定時、開選單、下指令）用實際所在的世界：切到城市模式與城市那份進度
        PlayerModeTracker.Change c = t.observe(id, "city");
        Assertions.assertTrue(c.modeChanged());
        Assertions.assertTrue(c.progressionChanged());
        Assertions.assertTrue(c.worldChanged());
        Assertions.assertEquals("world", c.fromWorld());
        Assertions.assertEquals(WorldMode.RPG, c.modeBefore());
        Assertions.assertEquals(WorldMode.CITY, c.modeNow());
        Assertions.assertEquals("rpg", c.progBefore());
        Assertions.assertEquals("city", c.progNow());
        Assertions.assertEquals(WorldMode.CITY, t.mode(id).orElseThrow());
        Assertions.assertEquals("city", t.progression(id).orElseThrow());
    }

    @Test
    void repeatedObservationsChangeNothing() throws Exception {
        PlayerModeTracker t = bundled();
        UUID id = UUID.randomUUID();
        t.observe(id, "city");
        for (int i = 0; i < 3; i++) {
            PlayerModeTracker.Change c = t.observe(id, "city");
            Assertions.assertFalse(c.modeChanged());
            Assertions.assertFalse(c.progressionChanged());
            Assertions.assertFalse(c.worldChanged());
        }
        // 同一個群組裡換世界（city → city_pvp）：模式與進度群組都不變
        PlayerModeTracker.Change pvp = t.observe(id, "city_pvp");
        Assertions.assertTrue(pvp.worldChanged());
        Assertions.assertFalse(pvp.modeChanged());
        Assertions.assertFalse(pvp.progressionChanged());
    }

    @Test
    void eventFiredBeforeThePlayerIsMovedIsHarmless() throws Exception {
        PlayerModeTracker t = bundled();
        UUID id = UUID.randomUUID();
        t.observe(id, "world");
        // Folia 有時在玩家放進新世界之前就觸發換世界事件：當下還看到舊世界，不能誤判
        Assertions.assertFalse(t.observe(id, "world").modeChanged());
        // 幾 tick 後再比對就看到新世界
        Assertions.assertTrue(t.observe(id, "city").modeChanged());
        // 回 RPG 世界
        PlayerModeTracker.Change back = t.observe(id, "world_nether");
        Assertions.assertEquals(WorldMode.RPG, back.modeNow());
        Assertions.assertEquals("rpg", back.progNow());
    }

    @Test
    void forgottenPlayersStartOver() throws Exception {
        PlayerModeTracker t = bundled();
        UUID id = UUID.randomUUID();
        t.observe(id, "city");
        t.forget(id);
        Assertions.assertTrue(t.mode(id).isEmpty());
        Assertions.assertTrue(t.progression(id).isEmpty());
        PlayerModeTracker.Change again = t.observe(id, "city");
        Assertions.assertFalse(again.modeChanged(), "重新進服不算模式切換");
        Assertions.assertTrue(again.progressionChanged(), "第一次紀錄要讓處理端確認生效的那份資料");
    }
}
