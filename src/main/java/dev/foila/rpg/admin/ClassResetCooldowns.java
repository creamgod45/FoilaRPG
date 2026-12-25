package dev.foila.rpg.admin;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 玩家上次重設職業的時間（plugins/FoilaRPG/data/class-reset.properties，uuid=毫秒）。重開伺服器後冷卻照算。
 */
public final class ClassResetCooldowns {

    private final Path file;
    private final Logger log;
    private final Map<UUID, Long> last = new ConcurrentHashMap<>();

    public ClassResetCooldowns(Path file, Logger log) {
        this.file = file;
        this.log = log;
        load();
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException ex) {
            log.warning("讀取重設職業冷卻失敗：" + ex.getMessage());
            return;
        }
        for (String k : p.stringPropertyNames()) {
            try {
                last.put(UUID.fromString(k), Long.parseLong(p.getProperty(k).trim()));
            } catch (IllegalArgumentException ignored) {
                // 壞掉的行略過
            }
        }
    }

    /** 還要等幾毫秒（0 = 可以重設）。 */
    public long remainingMillis(UUID uuid, long cooldownSeconds, long now) {
        Long at = last.get(uuid);
        if (at == null || cooldownSeconds <= 0) {
            return 0;
        }
        return Math.max(0, at + cooldownSeconds * 1000L - now);
    }

    public void mark(UUID uuid, long now) {
        last.put(uuid, now);
        save();
    }

    public boolean clear(UUID uuid) {
        boolean had = last.remove(uuid) != null;
        if (had) {
            save();
        }
        return had;
    }

    private synchronized void save() {
        Properties p = new Properties();
        last.forEach((k, v) -> p.setProperty(k.toString(), Long.toString(v)));
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, "FoilaRPG class reset times (uuid=epoch millis)");
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            log.warning("寫入重設職業冷卻失敗：" + ex.getMessage());
        }
    }
}
