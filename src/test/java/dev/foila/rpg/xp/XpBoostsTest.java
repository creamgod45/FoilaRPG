package dev.foila.rpg.xp;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

class XpBoostsTest {

    private static final Logger LOG = Logger.getAnonymousLogger();

    @Test
    void boostsAddUpSameIdReplacesAndCapApplies(@TempDir Path dir) {
        XpBoosts b = new XpBoosts(dir.resolve("xp.properties"), LOG);
        UUID a = UUID.randomUUID();
        Assertions.assertEquals(1.0, b.multiplier(a, "rpg", 0, 5), 1e-9, "沒有加成 = x1");
        b.put(a, new XpBoosts.Boost("vip", 0.5, 0, "*"));
        b.put(a, new XpBoosts.Boost("event", 1.0, 10_000, "*"));
        Assertions.assertEquals(2.5, b.multiplier(a, "rpg", 5_000, 5), 1e-9, "x1.5 和 x2 相加 = x2.5");
        Assertions.assertEquals(1.5, b.multiplier(a, "rpg", 10_000, 5), 1e-9, "限時的過了就不算");
        Optional<XpBoosts.Boost> old = b.put(a, new XpBoosts.Boost("vip", 0.2, 0, "*"));
        Assertions.assertTrue(old.isPresent(), "同名取代");
        Assertions.assertEquals(2.2, b.multiplier(a, "rpg", 5_000, 5), 1e-9);
        b.put(a, new XpBoosts.Boost("huge", 50, 0, "*"));
        Assertions.assertEquals(5.0, b.multiplier(a, "rpg", 5_000, 5), 1e-9, "上限");
    }

    @Test
    void groupScopedBoostOnlyAppliesToThatGroup(@TempDir Path dir) {
        XpBoosts b = new XpBoosts(dir.resolve("xp.properties"), LOG);
        UUID a = UUID.randomUUID();
        b.put(a, new XpBoosts.Boost("city", 1.0, 0, "city"));
        Assertions.assertEquals(2.0, b.multiplier(a, "city", 0, 5), 1e-9);
        Assertions.assertEquals(1.0, b.multiplier(a, "rpg", 0, 5), 1e-9);
    }

    @Test
    void survivesReloadAndPurgesExpired(@TempDir Path dir) {
        Path f = dir.resolve("data").resolve("xp.properties");
        UUID a = UUID.randomUUID();
        XpBoosts b = new XpBoosts(f, LOG);
        b.put(a, new XpBoosts.Boost("perm", 0.5, 0, "rpg"));
        b.put(a, new XpBoosts.Boost("timed", 1.0, 1_000, "*"));
        XpBoosts reloaded = new XpBoosts(f, LOG);
        Assertions.assertEquals(2, reloaded.active(a, 500).size());
        List<XpBoosts.Expired> gone = reloaded.purgeExpired(2_000);
        Assertions.assertEquals(1, gone.size());
        Assertions.assertEquals("timed", gone.get(0).boost().id());
        Assertions.assertEquals(1, new XpBoosts(f, LOG).active(a, 2_000).size(), "過期的已從檔案移除");
        Assertions.assertTrue(reloaded.remove(a, "perm").isPresent());
        Assertions.assertTrue(new XpBoosts(f, LOG).active(a, 0).isEmpty());
    }

    @Test
    void parsesBonusAndTime() {
        Assertions.assertEquals(0.5, XpBoosts.parseBonus("1.5").orElseThrow(), 1e-9);
        Assertions.assertEquals(1.0, XpBoosts.parseBonus("x2").orElseThrow(), 1e-9);
        Assertions.assertEquals(0.5, XpBoosts.parseBonus("+50%").orElseThrow(), 1e-9);
        Assertions.assertTrue(XpBoosts.parseBonus("1").isEmpty(), "x1 沒有加成");
        Assertions.assertTrue(XpBoosts.parseBonus("0.5").isEmpty());
        Assertions.assertTrue(XpBoosts.parseBonus("abc").isEmpty());
        Assertions.assertEquals(0L, XpBoosts.parseSeconds("permanent").orElseThrow());
        Assertions.assertEquals(5400L, XpBoosts.parseSeconds("1h30m").orElseThrow());
        Assertions.assertEquals(90L, XpBoosts.parseSeconds("90").orElseThrow());
        Assertions.assertEquals(7 * 86400L, XpBoosts.parseSeconds("7d").orElseThrow());
        Assertions.assertTrue(XpBoosts.parseSeconds("0").isEmpty());
        Assertions.assertTrue(XpBoosts.parseSeconds("1y").isEmpty());
        Assertions.assertEquals("1 小時 30 分", XpBoosts.describeSeconds(5400));
    }

    @Test
    void commandOptionsAndIds() {
        XpCommand.Options o = XpCommand.Options.parse(new String[]{"give", "Steve", "100", "boost", "group=city", "-s"});
        Assertions.assertEquals(List.of("give", "Steve", "100"), o.args());
        Assertions.assertTrue(o.boosted());
        Assertions.assertTrue(o.silent());
        Assertions.assertEquals("city", o.group());
        XpCommand.Options b = XpCommand.Options.parse(new String[]{"boost", "Steve", "x2", "1h", "id=event"});
        Assertions.assertEquals("event", b.id());
        Assertions.assertFalse(b.boosted());
        Assertions.assertEquals(List.of("boost", "Steve", "x2", "1h"), b.args());
        Assertions.assertTrue(XpCommand.validId("vip_2"));
        Assertions.assertFalse(XpCommand.validId("a.b"));
        Assertions.assertFalse(XpCommand.validId(""));
    }
}
