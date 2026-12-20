package dev.foila.rpg.migration;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

class FileMigrationLogTest {

    @Test
    void writesOneRunWithStepsDurationAndError(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("logs").resolve("migration.log");
        FileMigrationLog log = new FileMigrationLog(file, null);
        MigrationLog.Run run = log.begin("migrate", "手動：CONSOLE", "--to 4");
        run.info("資料庫目前 v3");
        run.step("v4 V4Economy", true, 12, null);
        run.step("v5 V5RepairRevisionAndTxId", false, 3, "boom");
        run.end(false, "從 v3 升級中止", new IllegalStateException("boom"));

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        String id = lines.get(0).replaceAll(".*\\[#([0-9a-f]{6})\\].*", "$1");
        Assertions.assertTrue(lines.stream().allMatch(l -> l.contains("[#" + id + "]")), "每一行都要帶同一個操作編號");
        String text = String.join("\n", lines);
        Assertions.assertTrue(text.contains("開始 migrate（手動：CONSOLE），參數：--to 4"));
        Assertions.assertTrue(text.contains("v4 V4Economy：成功，12 ms"));
        Assertions.assertTrue(text.contains("v5 V5RepairRevisionAndTxId：失敗，3 ms，錯誤：boom"));
        Assertions.assertTrue(text.contains("結束：失敗，從 v3 升級中止"));
        Assertions.assertTrue(text.contains("IllegalStateException"), "失敗時要附上堆疊");
    }

    @Test
    void rotatesWhenTooLarge(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("migration.log");
        Clock clock = Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneId.of("UTC"));
        FileMigrationLog log = new FileMigrationLog(file, 200, clock, null);
        for (int i = 0; i < 10; i++) {
            log.begin("migrate", "test", "x".repeat(50)).end(true, "ok", null);
        }
        try (Stream<Path> s = Files.list(dir)) {
            Assertions.assertTrue(s.anyMatch(p -> p.getFileName().toString().startsWith("migration-")), "應產生輪替檔");
        }
        Assertions.assertTrue(Files.size(file) < 1000);
    }
}
