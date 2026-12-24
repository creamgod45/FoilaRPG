package dev.foila.rpg.command;

import dev.foila.rpg.storage.Database;
import dev.foila.rpg.storage.migration.DbBackupStore;
import dev.foila.rpg.storage.migration.MigrateRequest;
import dev.foila.rpg.storage.migration.Migration;
import dev.foila.rpg.storage.migration.MigrationException;
import dev.foila.rpg.storage.migration.SchemaMigrator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * /foiladb：資料庫遷移的手動操作（需要 foila.admin.db）。
 * <ul>
 *   <li>{@code status}：目前版本、已執行的步驟（含 checksum）、待執行步驟、版本表檢查與結構驗證。</li>
 *   <li>{@code list}：所有 migration 類別（版本、名稱、說明、checksum、回退是否會丟資料）。</li>
 *   <li>{@code verify}：只做結構驗證。</li>
 *   <li>{@code backups}：列出檔案備份（id、時間、版本、位置）。</li>
 *   <li>{@code migrate [--to <版本> | --step <版本|next> | --only <類別,...>] [--dry-run]}</li>
 *   <li>{@code rollback <版本> [--restore <備份 id>] [--confirm-data-loss] [--dry-run]}</li>
 * </ul>
 * 會寫入資料庫的操作（migrate、rollback，不含 --dry-run）只能在維護模式（RPG 與經濟服務未啟用）下執行，
 * 而且同一時間只能有一個。資料庫操作都在資料庫工作執行緒上進行，不阻塞 tick 執行緒。
 */
public final class DbCommand implements CommandExecutor, TabCompleter {

    public static final String PERMISSION = "foila.admin.db";

    private static final List<String> SUBS = List.of("status", "list", "verify", "backups", "migrate", "rollback", "help");

    private final Database db;
    private final Logger log;
    private final BooleanSupplier servicesRunning;
    private final Runnable onSchemaReady;
    private final AtomicBoolean busy = new AtomicBoolean();

    /**
     * @param servicesRunning RPG 與經濟服務是否已啟用（啟用中不可變更資料庫結構）
     * @param onSchemaReady   升到最新版本且結構驗證通過後呼叫（由插件決定是否啟用服務）
     */
    public DbCommand(Database db, Logger log, BooleanSupplier servicesRunning, Runnable onSchemaReady) {
        this.db = db;
        this.log = log;
        this.servicesRunning = servicesRunning;
        this.onSchemaReady = onSchemaReady;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return true;
        }
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        List<String> rest = Arrays.asList(args).subList(Math.min(1, args.length), args.length);
        String actor = "手動：" + sender.getName();
        if (!sub.equals("help") && !sub.equals("list")) {
            log.info(sender.getName() + " 執行 /" + label + " " + String.join(" ", args));
        }
        SchemaMigrator m = db.migrator();
        switch (sub) {
            case "status" -> async(sender, db.run(conn -> statusLines(m, m.status(conn), conn)));
            case "verify" -> async(sender, db.run(conn -> {
                List<String> problems = m.verify(conn);
                return problems.isEmpty() ? List.of("結構驗證：通過（符合 v" + m.latest() + "）")
                        : prefixed("結構驗證失敗：", problems);
            }));
            case "list" -> send(sender, listLines(m), NamedTextColor.WHITE);
            case "backups" -> async(sender, db.run(conn -> backupLines(m)));
            case "migrate" -> migrate(sender, rest, actor, m);
            case "rollback" -> rollback(sender, rest, actor, m);
            default -> send(sender, help(), NamedTextColor.YELLOW);
        }
        return true;
    }

    private void migrate(CommandSender sender, List<String> args, String actor, SchemaMigrator m) {
        MigrateRequest req;
        try {
            req = MigrateRequest.parse(args);
        } catch (MigrationException ex) {
            send(sender, List.of(ex.getMessage()), NamedTextColor.RED);
            return;
        }
        if (!req.dryRun() && !writable(sender)) {
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            send(sender, List.of("已有遷移或回退正在執行，請稍候"), NamedTextColor.RED);
            return;
        }
        CompletableFuture<List<String>> f = db.runMaintenance(conn -> {
            SchemaMigrator.MigrateOutcome out = m.migrate(conn, req, actor);
            if (req.dryRun()) {
                List<String> lines = new ArrayList<>(List.of("[dry run] 不會寫入資料庫："));
                lines.addAll(out.dryRunLines());
                return lines;
            }
            List<String> lines = new ArrayList<>();
            if (out.applied().isEmpty()) {
                lines.add("沒有要執行的步驟（資料庫在 v" + out.plan().from() + "）");
            } else {
                lines.add("已從 v" + out.plan().from() + " 升級到 v" + out.plan().to() + "："
                        + String.join("、", out.applied().stream().map(Migration::toString).toList()));
            }
            if (out.verifyProblems() != null) {
                if (out.verifyProblems().isEmpty()) {
                    lines.add("結構驗證：通過");
                    onSchemaReady.run();
                } else {
                    lines.addAll(prefixed("結構驗證失敗（RPG 與經濟功能不會啟用）：", out.verifyProblems()));
                }
            } else {
                lines.add("尚未到最新版本 v" + m.latest() + "，RPG 與經濟功能維持停用");
            }
            return lines;
        });
        f.whenComplete((v, ex) -> busy.set(false));
        async(sender, f);
    }

    private void rollback(CommandSender sender, List<String> args, String actor, SchemaMigrator m) {
        Integer target = null;
        String restore = null;
        boolean confirm = false;
        boolean dryRun = false;
        try {
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i).toLowerCase(Locale.ROOT);
                switch (a) {
                    case "--confirm-data-loss" -> confirm = true;
                    case "--dry-run" -> dryRun = true;
                    case "--restore" -> {
                        if (i + 1 >= args.size()) {
                            throw new MigrationException("--restore 後面需要備份 id（用 /foiladb backups 查詢）");
                        }
                        restore = args.get(++i);
                    }
                    default -> {
                        if (a.startsWith("--") || target != null) {
                            throw new MigrationException("未知參數：" + args.get(i));
                        }
                        target = Integer.parseInt(a.replaceFirst("^v", ""));
                    }
                }
            }
            if (target == null) {
                throw new MigrationException("用法：/foiladb rollback <版本> [--restore <備份 id>] [--confirm-data-loss] [--dry-run]");
            }
        } catch (NumberFormatException ex) {
            send(sender, List.of("版本號無效"), NamedTextColor.RED);
            return;
        } catch (MigrationException ex) {
            send(sender, List.of(ex.getMessage()), NamedTextColor.RED);
            return;
        }
        if (!dryRun && !writable(sender)) {
            return;
        }
        if (!busy.compareAndSet(false, true)) {
            send(sender, List.of("已有遷移或回退正在執行，請稍候"), NamedTextColor.RED);
            return;
        }
        int t = target;
        String r = restore;
        boolean c = confirm;
        boolean d = dryRun;
        CompletableFuture<List<String>> f = db.runMaintenance(conn -> {
            SchemaMigrator.RollbackOutcome out = m.rollback(conn, t, c, d, r, actor);
            if (d) {
                List<String> lines = new ArrayList<>(List.of("[dry run] 不會寫入資料庫："));
                lines.addAll(out.dryRunLines());
                return lines;
            }
            List<String> lines = new ArrayList<>();
            lines.add("已從 v" + out.plan().from() + " 回退到 v" + out.plan().target()
                    + (out.plan().restore() == null ? "" : "，並用備份 " + out.plan().restore().id() + " 還原資料"));
            lines.add("執行前備份：" + out.backup().id() + "（" + out.backup().dir() + "）");
            if (out.plan().target() < m.latest()) {
                lines.add("資料庫低於 v" + m.latest() + "，RPG 與經濟功能維持停用；要回到最新版請執行 /foiladb migrate");
            }
            return lines;
        });
        f.whenComplete((v, ex) -> busy.set(false));
        async(sender, f);
    }

    private boolean writable(CommandSender sender) {
        if (servicesRunning.getAsBoolean()) {
            send(sender, List.of("RPG 與經濟服務執行中，不能變更資料庫結構。",
                    "請把 config.yml 的 database.migration.maintenance 設為 true 並重啟，進入維護模式後再操作。",
                    "（可以先用 --dry-run 查看會執行的內容）"), NamedTextColor.RED);
            return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- 輸出

    private static List<String> statusLines(SchemaMigrator m, SchemaMigrator.Status s, java.sql.Connection conn)
            throws java.sql.SQLException {
        List<String> out = new ArrayList<>();
        out.add("資料庫版本：" + (s.versionTableExists() ? "v" + s.current() : "（全新，尚未建立版本表）")
                + "，插件最新：v" + m.latest());
        for (SchemaMigrator.Applied a : s.applied()) {
            out.add("  已執行 v" + a.version() + " " + (a.name() == null ? "（未記錄名稱）" : a.name())
                    + "，checksum " + (a.checksum() == null ? "（未記錄，下次升級補記 baseline）" : a.checksum().substring(0, 12) + "…")
                    + (a.baseline() ? "（baseline）" : "")
                    + (a.appliedAt() == null ? "" : "，" + a.appliedAt())
                    + (a.executionMs() == null ? "" : "，" + a.executionMs() + " ms"));
        }
        if (s.pending().isEmpty()) {
            out.add("待執行：無");
        } else {
            out.add("待執行 " + s.pending().size() + " 步：");
            s.pending().forEach(p -> out.add("  v" + p.version() + " " + p.name() + "：" + p.description()));
        }
        if (!s.problems().isEmpty()) {
            out.addAll(prefixed("版本表檢查不通過（拒絕升級與回退）：", s.problems()));
        } else if (s.pending().isEmpty()) {
            List<String> problems = m.verify(conn);
            out.add(problems.isEmpty() ? "結構驗證：通過" : "結構驗證失敗：" + String.join("；", problems));
        }
        return out;
    }

    private static List<String> listLines(SchemaMigrator m) {
        List<String> out = new ArrayList<>(List.of("migration 類別（--only 可用類別名稱指定）："));
        for (Migration x : m.migrations()) {
            out.add("  v" + x.version() + " " + x.name() + "：" + x.description()
                    + "（checksum " + x.checksum().substring(0, 12) + "…"
                    + (x.downLosesData() ? "，回退會刪除資料" : "") + "）");
        }
        return out;
    }

    private static List<String> backupLines(SchemaMigrator m) throws java.sql.SQLException {
        List<DbBackupStore.BackupInfo> all = m.listBackups();
        List<String> out = new ArrayList<>();
        out.add("資料庫備份（最新在前，共 " + all.size() + " 份；清單：" + m.backupStore().indexFile() + "）：");
        for (DbBackupStore.BackupInfo b : all.stream().limit(20).toList()) {
            out.add("  " + b.id() + "：" + b.createdAt() + "，" + b.operation() + "（" + b.actor() + "），"
                    + b.summary() + "，schema checksum " + b.schemaChecksum().substring(0, 12) + "…");
        }
        return out;
    }

    private static List<String> help() {
        return List.of(
                "/foiladb status  目前版本、已執行與待執行的步驟、檢查結果",
                "/foiladb list  所有 migration 類別",
                "/foiladb verify  結構驗證",
                "/foiladb backups  檔案備份清單",
                "/foiladb migrate [--to <版本> | --step <版本|next> | --only <類別,...>] [--dry-run]",
                "/foiladb rollback <版本> [--restore <備份 id>] [--confirm-data-loss] [--dry-run]");
    }

    private static List<String> prefixed(String head, List<String> items) {
        List<String> out = new ArrayList<>(List.of(head));
        items.forEach(i -> out.add("  - " + i));
        return out;
    }

    private static void async(CommandSender sender, CompletableFuture<List<String>> f) {
        f.whenComplete((lines, ex) -> {
            if (ex == null) {
                send(sender, lines, NamedTextColor.WHITE);
            } else {
                Throwable cause = ex;
                while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
                    cause = cause.getCause();
                }
                send(sender, List.of("失敗：" + cause.getMessage(), "（詳見 plugins/FoilaRPG/logs/migration.log）"),
                        NamedTextColor.RED);
            }
        });
    }

    private static void send(CommandSender sender, List<String> lines, NamedTextColor color) {
        for (String l : lines) {
            sender.sendMessage(Component.text(l, l.startsWith("!!") ? NamedTextColor.RED : color));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }
        if (args.length == 1) {
            return SUBS.stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String prev = args[args.length - 2].toLowerCase(Locale.ROOT);
        if (sub.equals("migrate")) {
            if (prev.equals("--only")) {
                return db.migrator().migrations().stream().map(Migration::name).toList();
            }
            if (prev.equals("--step")) {
                return List.of("next");
            }
            return List.of("--to", "--step", "--only", "--dry-run");
        }
        if (sub.equals("rollback") && args.length > 2) {
            return List.of("--restore", "--confirm-data-loss", "--dry-run");
        }
        return List.of();
    }
}
