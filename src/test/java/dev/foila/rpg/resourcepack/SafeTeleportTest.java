package dev.foila.rpg.resourcepack;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

class SafeTeleportTest {

    static SafeTeleport load(YamlConfiguration y, List<String> problems) {
        return SafeTeleport.load(y, problems);
    }

    @Test
    void bundledDefaultsUseSpawnAndFiveMinutes() throws Exception {
        PackSettings s = PackSettings.load(PackSettingsTest.bundled());
        SafeTeleport st = s.safety();
        Assertions.assertTrue(st.enabled());
        Assertions.assertFalse(st.onJoin(), "登入時預設不傳送");
        Assertions.assertEquals(300, st.returnSeconds(), "返回期限 5 分鐘");
        Assertions.assertEquals(SafeTeleport.NoPoint.SPAWN, st.noPoint());
        Assertions.assertTrue(st.points().isEmpty());
    }

    @Test
    void picksNearestPointInSameWorldOnly() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("safe-teleport.points.city", List.of("0, 70, 0", "500, 70, 500, 90, 10"));
        y.set("safe-teleport.points.world", List.of("1000, 80, 1000"));
        List<String> problems = new ArrayList<>();
        SafeTeleport st = load(y, problems);
        Assertions.assertEquals(List.of(), problems);
        SafeTeleport.Point p = st.nearest("city", 450, 64, 480).orElseThrow();
        Assertions.assertEquals(500, p.x());
        Assertions.assertEquals(90f, p.yaw());
        Assertions.assertEquals(0, st.nearest("city", 10, 64, -5).orElseThrow().x());
        Assertions.assertTrue(st.nearest("nether", 0, 64, 0).isEmpty(), "沒設定的世界沒有安全點");
    }

    @Test
    void skipRadiusMeansAlreadySafe() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("safe-teleport.skip-radius", 10);
        SafeTeleport st = load(y, new ArrayList<>());
        SafeTeleport.Point p = new SafeTeleport.Point(0, 64, 0, 0, 0);
        Assertions.assertTrue(st.alreadySafe(p, 6, 64, 8));
        Assertions.assertFalse(st.alreadySafe(p, 8, 64, 8));
    }

    @Test
    void badValuesAreReported() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("safe-teleport.points.city", List.of("1, 2", "a, b, c", "1, 99999, 1"));
        y.set("safe-teleport.no-point", "teleport-somewhere");
        y.set("safe-teleport.return-seconds", 1);
        List<String> problems = new ArrayList<>();
        load(y, problems);
        Assertions.assertEquals(5, problems.size(), problems.toString());

        YamlConfiguration bad = new YamlConfiguration();
        bad.set("safe-teleport.no-point", "nope");
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackSettings.load(bad));
    }
}
