package dev.foila.rpg.config.migration;

import dev.foila.rpg.migration.BackupIndex;
import dev.foila.rpg.migration.MigrationLog;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 設定檔版本遷移，做法與資料庫遷移一致：
 * <ol>
 *   <li>直接讀檔（不套用 jar 內的預設值，否則缺少的版本號會被當成最新版）。版本號高於插件支援的版本時拒絕。</li>
 *   <li>需要升級時，先把原檔複製到 {@code backups/config/}，並在 {@code backups/config/backup-index.tsv}
 *       記錄時間、檔名、起訖版本、位置與 SHA-256。</li>
 *   <li>在記憶體中一版一版套用步驟（每一步後更新版本號），記錄每一步的類別名稱、結果、耗時與改動。</li>
 *   <li>全部成功才寫檔：先寫暫存檔，再整檔替換。任何一步失敗都不改原檔。</li>
 * </ol>
 * 紀錄寫在 {@link MigrationLog}（插件資料夾下的 logs/config-migration.log）。
 */
public final class ConfigFileMigrator {

    public static final List<String> INDEX_COLUMNS = List.of(
            "created_at", "file", "from_version", "to_version", "backup_path", "sha256", "actor");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT);

    /** 一次遷移的結果；不需要升級時 backup 為 null、steps 為空。 */
    public record Result(String file, int from, int to, Path backup, List<String> steps) {
        public boolean changed() {
            return from != to;
        }
    }

    private final Path dataFolder;
    private final Path backupDir;
    private final BackupIndex index;
    private final MigrationLog log;
    private final Clock clock;

    public ConfigFileMigrator(Path dataFolder, MigrationLog log) {
        this(dataFolder, log, Clock.systemDefaultZone());
    }

    ConfigFileMigrator(Path dataFolder, MigrationLog log, Clock clock) {
        this.dataFolder = dataFolder;
        this.backupDir = dataFolder.resolve("backups").resolve("config");
        this.index = new BackupIndex(backupDir.resolve("backup-index.tsv"), INDEX_COLUMNS);
        this.log = log;
        this.clock = clock;
    }

    public Path backupDir() {
        return backupDir;
    }

    /** 依序遷移所有受管理的設定檔；任何一個失敗就拋出例外（已完成的檔案保留新版）。 */
    public List<Result> migrateAll(List<ConfigFileSpec> specs, String actor) throws ConfigMigrationException {
        List<Result> out = new ArrayList<>();
        for (ConfigFileSpec spec : specs) {
            out.add(migrate(spec, actor));
        }
        return out;
    }

    /** 遷移一個設定檔。檔案不存在時什麼都不做（全新安裝由 saveResource 寫出最新版）。 */
    public Result migrate(ConfigFileSpec spec, String actor) throws ConfigMigrationException {
        Path file = dataFolder.resolve(spec.fileName());
        if (!Files.exists(file)) {
            return new Result(spec.fileName(), spec.latest(), spec.latest(), null, List.of());
        }
        YamlConfiguration cfg = new YamlConfiguration();
        int from;
        try {
            cfg.load(file.toFile());
            from = readVersion(cfg, spec);
        } catch (IOException | InvalidConfigurationException | ConfigMigrationException ex) {
            MigrationLog.Run run = log.begin("config-migrate", actor, spec.fileName());
            ConfigMigrationException e = ex instanceof ConfigMigrationException c ? c
                    : new ConfigMigrationException(spec.fileName() + " 無法讀取：" + ex.getMessage(), ex);
            run.end(false, spec.fileName() + " 讀取失敗，未變更", e);
            throw e;
        }
        if (from > spec.latest()) {
            MigrationLog.Run run = log.begin("config-migrate", actor, spec.fileName());
            ConfigMigrationException e = new ConfigMigrationException(spec.fileName() + " 的 " + spec.versionKey() + " 是 "
                    + from + "，高於插件支援的 " + spec.latest() + "，請勿降版");
            run.end(false, spec.fileName() + " 版本過新，拒絕載入", e);
            throw e;
        }
        if (from == spec.latest()) {
            return new Result(spec.fileName(), from, from, null, List.of());
        }

        MigrationLog.Run run = log.begin("config-migrate", actor,
                spec.fileName() + " v" + from + " → v" + spec.latest());
        try {
            Path backup = backup(file, spec, from, actor, run);
            List<String> done = new ArrayList<>();
            int current = from;
            for (ConfigMigration step : spec.steps()) {
                if (step.version() <= current) {
                    continue;
                }
                if (step.version() != current + 1) {
                    throw new ConfigMigrationException("版本不連續：目前 v" + current + "，下一步是 " + step);
                }
                long t0 = System.nanoTime();
                ConfigMigration.Changes changes = new ConfigMigration.Changes();
                try {
                    step.apply(cfg, changes);
                    cfg.set(spec.versionKey(), step.version());
                } catch (RuntimeException ex) {
                    run.step(step + "：" + step.description(), false, (System.nanoTime() - t0) / 1_000_000, ex.getMessage());
                    throw new ConfigMigrationException(spec.fileName() + " 套用 " + step + " 失敗：" + ex.getMessage(), ex);
                }
                run.step(step + "：" + step.description(), true, (System.nanoTime() - t0) / 1_000_000, null);
                changes.lines().forEach(l -> run.info("    " + l));
                done.add(step.toString());
                current = step.version();
            }
            if (!cfg.contains(spec.versionKey(), true) || cfg.getInt(spec.versionKey()) != spec.latest()) {
                cfg.set(spec.versionKey(), spec.latest());
            }
            if (cfg.getComments(spec.versionKey()).isEmpty()) {
                cfg.setComments(spec.versionKey(), List.of("設定檔版本，由插件管理，請勿手動修改"));
            }
            writeAtomically(cfg, file);
            run.end(true, spec.fileName() + " v" + from + " → v" + current + "，原檔備份於 " + backup, null);
            return new Result(spec.fileName(), from, current, backup, done);
        } catch (ConfigMigrationException ex) {
            run.end(false, spec.fileName() + " 遷移失敗，原檔未變更", ex);
            throw ex;
        } catch (IOException | RuntimeException ex) {
            ConfigMigrationException e = new ConfigMigrationException(spec.fileName() + " 遷移失敗：" + ex.getMessage(), ex);
            run.end(false, spec.fileName() + " 遷移失敗，原檔未變更", e);
            throw e;
        }
    }

    private static int readVersion(YamlConfiguration cfg, ConfigFileSpec spec) throws ConfigMigrationException {
        if (!cfg.contains(spec.versionKey(), true)) {
            return spec.missingVersion();
        }
        Object raw = cfg.get(spec.versionKey());
        if (raw instanceof Number n && n.doubleValue() == n.intValue()) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            throw new ConfigMigrationException(spec.fileName() + " 的 " + spec.versionKey() + " 不是整數：" + raw);
        }
    }

    private Path backup(Path file, ConfigFileSpec spec, int from, String actor, MigrationLog.Run run) throws IOException {
        long t0 = System.nanoTime();
        Instant now = clock.instant();
        Files.createDirectories(backupDir);
        Path target = backupDir.resolve(spec.fileName() + ".v" + from + "-" + STAMP.format(now.atZone(ZoneId.systemDefault())) + ".bak");
        Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
        String sha = BackupIndex.sha256(target);
        index.append(List.of(now.toString(), spec.fileName(), String.valueOf(from), String.valueOf(spec.latest()),
                target.toAbsolutePath().toString(), sha, actor));
        run.step("備份原檔", true, (System.nanoTime() - t0) / 1_000_000, null);
        run.info("備份紀錄：時間=" + now + "，檔案=" + spec.fileName() + "，版本=v" + from + "，位置=" + target.toAbsolutePath()
                + "，SHA-256=" + sha + "，清單=" + index.file().toAbsolutePath());
        return target;
    }

    private static void writeAtomically(YamlConfiguration cfg, Path file) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".migrating.tmp");
        cfg.save(tmp.toFile());
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
