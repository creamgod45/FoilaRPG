package dev.foila.rpg.notify;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 通知開關：系統（全服）與個人兩層，兩層都開著才會送。
 * <ul>
 *   <li>系統預設來自 config.yml 的 {@code notifications}；管理員用指令改的存在 {@code data/notify-system.properties}，
 *       會蓋過 config（不改 config.yml，註解不會被弄亂）。</li>
 *   <li>個人關掉的種類存在 {@code data/notify-players.properties}（uuid=關掉的種類，逗號分隔）。</li>
 * </ul>
 */
public final class NotifyPrefs {

    private final Path systemFile;
    private final Path playerFile;
    private final Logger log;
    private final Set<NotifyType> configOff;
    private final Map<NotifyType, Boolean> systemOverride = new ConcurrentHashMap<>();
    private final Map<UUID, Set<NotifyType>> personalOff = new ConcurrentHashMap<>();

    /** @param configOff config.yml 裡關掉的種類 */
    public NotifyPrefs(Path systemFile, Path playerFile, Set<NotifyType> configOff, Logger log) {
        this.systemFile = systemFile;
        this.playerFile = playerFile;
        this.log = log;
        this.configOff = configOff.isEmpty() ? EnumSet.noneOf(NotifyType.class) : EnumSet.copyOf(configOff);
        load();
    }

    /** 這位玩家會不會收到這種通知。 */
    public boolean enabled(UUID player, NotifyType type) {
        return systemEnabled(type) && personalEnabled(player, type);
    }

    public boolean systemEnabled(NotifyType type) {
        Boolean o = systemOverride.get(type);
        return o != null ? o : !configOff.contains(type);
    }

    /** 管理員用指令設的值（沒有設時 empty，用 config.yml）。 */
    public java.util.Optional<Boolean> systemOverride(NotifyType type) {
        return java.util.Optional.ofNullable(systemOverride.get(type));
    }

    /** config.yml 的值。 */
    public boolean configEnabled(NotifyType type) {
        return !configOff.contains(type);
    }

    public boolean personalEnabled(UUID player, NotifyType type) {
        Set<NotifyType> off = personalOff.get(player);
        return off == null || !off.contains(type);
    }

    public void setSystem(NotifyType type, boolean on) {
        systemOverride.put(type, on);
        saveSystem();
    }

    /** 系統設定回到 config.yml 的值。 */
    public void clearSystemOverride(NotifyType type) {
        if (systemOverride.remove(type) != null) {
            saveSystem();
        }
    }

    public void setPersonal(UUID player, NotifyType type, boolean on) {
        personalOff.compute(player, (k, v) -> {
            Set<NotifyType> s = v == null ? EnumSet.noneOf(NotifyType.class) : EnumSet.copyOf(v);
            if (on) {
                s.remove(type);
            } else {
                s.add(type);
            }
            return s.isEmpty() ? null : s;
        });
        savePlayers();
    }

    private void load() {
        Properties sys = read(systemFile);
        for (String k : sys.stringPropertyNames()) {
            NotifyType.parse(k).ifPresent(t -> systemOverride.put(t, Boolean.parseBoolean(sys.getProperty(k).trim())));
        }
        Properties pl = read(playerFile);
        for (String k : pl.stringPropertyNames()) {
            try {
                Set<NotifyType> off = EnumSet.noneOf(NotifyType.class);
                for (String id : pl.getProperty(k).split(",")) {
                    NotifyType.parse(id.trim()).ifPresent(off::add);
                }
                if (!off.isEmpty()) {
                    personalOff.put(UUID.fromString(k), off);
                }
            } catch (IllegalArgumentException ignored) {
                // 壞掉的行略過
            }
        }
    }

    private Properties read(Path f) {
        Properties p = new Properties();
        if (Files.exists(f)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException ex) {
                log.warning("讀取通知設定失敗（" + f.getFileName() + "）：" + ex.getMessage());
            }
        }
        return p;
    }

    private synchronized void saveSystem() {
        Properties p = new Properties();
        systemOverride.forEach((k, v) -> p.setProperty(k.id(), Boolean.toString(v)));
        write(systemFile, p, "FoilaRPG notifications: system overrides (/foilaadmin notify)");
    }

    private synchronized void savePlayers() {
        Properties p = new Properties();
        personalOff.forEach((k, v) -> p.setProperty(k.toString(),
                String.join(",", v.stream().map(NotifyType::id).toList())));
        write(playerFile, p, "FoilaRPG notifications: types each player turned off (/foila notify)");
    }

    private void write(Path f, Properties p, String comment) {
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, comment);
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            log.warning("寫入通知設定失敗（" + f.getFileName() + "）：" + ex.getMessage());
        }
    }
}
