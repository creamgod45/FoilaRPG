package dev.foila.rpg.admin;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

class ClassResetCooldownsTest {

    @Test
    void cooldownSurvivesReloadAndCanBeCleared(@TempDir Path dir) {
        Path f = dir.resolve("data").resolve("class-reset.properties");
        UUID a = UUID.randomUUID();
        ClassResetCooldowns c = new ClassResetCooldowns(f, Logger.getAnonymousLogger());
        Assertions.assertEquals(0, c.remainingMillis(a, 3600, 1_000));
        c.mark(a, 1_000);
        Assertions.assertEquals(3_600_000 - 500, c.remainingMillis(a, 3600, 1_500));
        Assertions.assertEquals(0, c.remainingMillis(a, 0, 1_500), "冷卻 0 = 不限制");
        ClassResetCooldowns reloaded = new ClassResetCooldowns(f, Logger.getAnonymousLogger());
        Assertions.assertEquals(3_600_000 - 500, reloaded.remainingMillis(a, 3600, 1_500), "重開後照算");
        Assertions.assertTrue(reloaded.clear(a));
        Assertions.assertEquals(0, new ClassResetCooldowns(f, Logger.getAnonymousLogger()).remainingMillis(a, 3600, 1_500));
    }
}
