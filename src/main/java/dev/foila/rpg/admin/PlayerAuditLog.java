package dev.foila.rpg.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.logging.Logger;

/**
 * 玩家資料調整的稽核日誌：plugins/FoilaRPG/logs/player-admin.log（每行一筆，同時寫進伺服器主 log）。
 * 記錄管理員的每次調整與玩家自己重設職業：誰、對誰、哪個進度群組、做了什麼、改之前與之後的摘要。
 */
public final class PlayerAuditLog {

    private final Path file;
    private final Logger log;

    public PlayerAuditLog(Path file, Logger log) {
        this.file = file;
        this.log = log;
    }

    public Path file() {
        return file;
    }

    public synchronized void record(String actor, String target, String group, String action, String result,
                                    String before, String after) {
        String line = "actor=" + actor + " target=" + target + " group=" + group + " action=\"" + action + "\" result=\""
                + result + "\" before=[" + before + "] after=[" + after + "]";
        log.info("[玩家資料調整] " + line);
        String stamped = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME) + " " + line
                + System.lineSeparator();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, stamped, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            log.warning("寫入玩家資料調整日誌失敗：" + ex.getMessage());
        }
    }
}
