package dev.foila.rpg.migration;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 把遷移紀錄附加寫入獨立的文字檔（預設 {@code plugins/FoilaRPG/logs/migration.log}，UTF-8）。
 * 每一行帶時間與該次操作的編號，方便把同一次操作的行找出來。
 * 檔案超過 {@code maxBytes} 時，先把舊檔改名為 {@code migration-時間.log} 再寫新檔。
 *
 * <p>每次操作的開始與結束也會簡短地寫到伺服器主 log（{@code mirror}），詳細內容只在這個檔案裡。
 * 寫檔失敗只會在主 log 警告，不會影響遷移。
 */
public final class FileMigrationLog implements MigrationLog {

    public static final long DEFAULT_MAX_BYTES = 5L * 1024 * 1024;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
    private static final DateTimeFormatter ROTATE = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);

    private final Path file;
    private final long maxBytes;
    private final Clock clock;
    private final Logger mirror;
    private final Object lock = new Object();
    private boolean warned;

    public FileMigrationLog(Path file, Logger mirror) {
        this(file, DEFAULT_MAX_BYTES, Clock.systemDefaultZone(), mirror);
    }

    FileMigrationLog(Path file, long maxBytes, Clock clock, Logger mirror) {
        this.file = file;
        this.maxBytes = maxBytes;
        this.clock = clock;
        this.mirror = mirror;
    }

    public Path file() {
        return file;
    }

    @Override
    public Run begin(String operation, String actor, String detail) {
        String id = String.format("%06x", ThreadLocalRandom.current().nextInt(0x1000000));
        long started = System.nanoTime();
        String head = "開始 " + operation + "（" + actor + "）" + (detail == null || detail.isBlank() ? "" : "，參數：" + detail);
        write(id, List.of(head));
        mirrorLog(Level.INFO, "[migration #" + id + "] " + head);
        return new Run() {
            @Override
            public void info(String message) {
                write(id, List.of(message.split("\n", -1)));
            }

            @Override
            public void step(String step, boolean ok, long millis, String error) {
                write(id, List.of("  " + step + "：" + (ok ? "成功" : "失敗") + "，" + millis + " ms"
                        + (error == null ? "" : "，錯誤：" + error)));
            }

            @Override
            public void end(boolean ok, String summary, Throwable error) {
                long ms = (System.nanoTime() - started) / 1_000_000;
                String line = "結束：" + (ok ? "成功" : "失敗") + "，" + summary + "，總耗時 " + ms + " ms";
                if (error == null) {
                    write(id, List.of(line));
                } else {
                    StringWriter sw = new StringWriter();
                    error.printStackTrace(new PrintWriter(sw));
                    write(id, List.of((line + "，錯誤：" + error.getMessage() + "\n" + sw).split("\\R")));
                }
                mirrorLog(ok ? Level.INFO : Level.SEVERE, "[migration #" + id + "] " + line
                        + (error == null ? "" : "：" + error.getMessage()) + "（詳見 " + file + "）");
            }
        };
    }

    private void write(String id, List<String> lines) {
        String time = TIME.format(clock.instant().atZone(ZoneId.systemDefault()));
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(time).append(" [#").append(id).append("] ").append(l).append(System.lineSeparator());
        }
        synchronized (lock) {
            try {
                Path dir = file.toAbsolutePath().getParent();
                if (dir != null) {
                    Files.createDirectories(dir);
                }
                rotateIfNeeded();
                try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    w.write(sb.toString());
                }
            } catch (IOException ex) {
                if (!warned) {
                    warned = true;
                    mirrorLog(Level.WARNING, "無法寫入遷移紀錄檔 " + file + "：" + ex.getMessage());
                }
            }
        }
    }

    private void rotateIfNeeded() throws IOException {
        if (maxBytes > 0 && Files.exists(file) && Files.size(file) >= maxBytes) {
            String name = file.getFileName().toString();
            String base = name.endsWith(".log") ? name.substring(0, name.length() - 4) : name;
            Path target = file.resolveSibling(base + "-" + ROTATE.format(clock.instant().atZone(ZoneId.systemDefault())) + ".log");
            Files.move(file, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void mirrorLog(Level level, String message) {
        if (mirror != null) {
            mirror.log(level, message);
        }
    }
}
