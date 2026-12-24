package dev.foila.rpg.bag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Logger;

/** 提袋管理員操作日誌：plugins/FoilaRPG/logs/bag-admin.log（每行一筆，同時寫進伺服器主 log）。 */
public final class BagAuditLog implements BagService.Audit {

    private final Path file;
    private final Logger log;

    public BagAuditLog(Path file, Logger log) {
        this.file = file;
        this.log = log;
    }

    @Override
    public synchronized void record(String line) {
        log.info("[提袋管理] " + line);
        String stamped = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + " " + line
                + System.lineSeparator();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, stamped, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            log.warning("寫入提袋管理日誌失敗：" + ex.getMessage());
        }
    }
}
