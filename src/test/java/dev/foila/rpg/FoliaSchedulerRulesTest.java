package dev.foila.rpg;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 防回歸：Folia 上禁止使用 Bukkit 的傳統排程器（BukkitScheduler / BukkitRunnable），
 * 一律改用 EntityScheduler、RegionScheduler 或 GlobalRegionScheduler。
 */
class FoliaSchedulerRulesTest {

    private static final List<String> FORBIDDEN = List.of(
            "Bukkit.getScheduler()",
            "BukkitRunnable",
            "runTaskLater(",
            "runTaskTimer(",
            "runTaskAsynchronously(",
            "scheduleSyncRepeatingTask("
    );

    @Test
    void mainSourceDoesNotUseBukkitScheduler() throws IOException {
        Path root = Path.of("src", "main", "java");
        Assertions.assertTrue(Files.isDirectory(root), "找不到 " + root.toAbsolutePath());
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                for (String bad : FORBIDDEN) {
                    if (text.contains(bad)) {
                        violations.add(root.relativize(file) + " 使用了 " + bad);
                    }
                }
            }
        }
        Assertions.assertTrue(violations.isEmpty(), String.join("\n", violations));
    }
}
