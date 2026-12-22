package dev.foila.rpg.command;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.economy.CurrencyDef;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.TxResult;
import dev.foila.rpg.economy.cmi.CmiImportPlan;
import dev.foila.rpg.economy.cmi.CmiImporter;
import dev.foila.rpg.economy.cmi.CmiRow;
import dev.foila.rpg.economy.cmi.CmiSource;
import dev.foila.rpg.storage.Database;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * /foilaeco：經濟管理（需要 foila.admin.eco）。
 * <ul>
 *   <li>{@code balance <玩家>}：線上玩家每種貨幣的餘額。</li>
 *   <li>{@code give|take <玩家> <貨幣> <金額>}：入帳／出帳（記入交易紀錄，原因 admin-give／admin-take）。</li>
 *   <li>{@code import-cmi}：預覽 CMI 餘額匯入（不寫入）；{@code import-cmi --apply}：實際匯入。</li>
 * </ul>
 * 匯入只能在沒有玩家在線上、經濟服務閒置時執行，執行期間擋住登入。資料庫與 CMI 的 I/O 都在資料庫工作執行緒上。
 */
public final class EcoCommand implements CommandExecutor, TabCompleter, Listener {

    public static final String PERMISSION = "foila.admin.eco";
    private static final List<String> SUBS = List.of("balance", "give", "take", "import-cmi", "help");

    private final Database db;
    private final Supplier<EconomyService> economy;
    private final Settings.EconomySettings settings;
    private final CmiSource cmi;
    private final Path reportDir;
    private final Logger log;
    private final AtomicBoolean importing = new AtomicBoolean();

    /**
     * @param economy   經濟服務（維護模式下為 null）
     * @param reportDir 匯入報表的資料夾
     */
    public EcoCommand(Database db, Supplier<EconomyService> economy, Settings.EconomySettings settings, CmiSource cmi,
                      Path reportDir, Logger log) {
        this.db = db;
        this.economy = economy;
        this.settings = settings;
        this.cmi = cmi;
        this.reportDir = reportDir;
        this.log = log;
    }

    /** 匯入期間擋住登入：玩家上線會載入帳戶，與匯入同時寫同一份餘額會讓帳本不連續。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (importing.get()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    Component.text("伺服器正在搬移經濟資料，請稍後再進來。", NamedTextColor.YELLOW));
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return true;
        }
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "balance" -> balance(sender, args);
            case "give", "take" -> adjust(sender, args, sub.equals("give"));
            case "import-cmi" -> importCmi(sender, args.length > 1 && args[1].equalsIgnoreCase("--apply"));
            default -> help(sender);
        }
        return true;
    }

    private void help(CommandSender sender) {
        send(sender, List.of(
                "/foilaeco balance <玩家>：線上玩家每種貨幣的餘額",
                "/foilaeco give|take <玩家> <貨幣> <金額>：入帳／出帳（貨幣：" + String.join("、", ids()) + "）",
                "/foilaeco import-cmi：預覽 CMI 餘額匯入（不寫入）",
                "/foilaeco import-cmi --apply：實際匯入（不能有玩家在線上；重複執行不會重複加錢）"), NamedTextColor.YELLOW);
    }

    private List<String> ids() {
        return settings.currencies().stream().map(CurrencyDef::id).toList();
    }

    private void balance(CommandSender sender, String[] args) {
        EconomyService eco = economy.get();
        if (eco == null || args.length < 2) {
            send(sender, List.of(eco == null ? "經濟服務未啟用（維護模式）" : "用法：/foilaeco balance <玩家>"), NamedTextColor.RED);
            return;
        }
        Player p = Bukkit.getPlayerExact(args[1]);
        if (p == null) {
            send(sender, List.of("找不到線上玩家 " + args[1] + "（只能查線上玩家）"), NamedTextColor.RED);
            return;
        }
        List<String> lines = new ArrayList<>();
        lines.add(p.getName() + " 目前使用 " + eco.currencyOf(p.getUniqueId()) + "：");
        for (CurrencyDef c : eco.currencies().values()) {
            lines.add("  " + c.id() + "：" + eco.balance(p.getUniqueId(), c.id()).stream()
                    .mapToObj(c::format).findFirst().orElse("（尚未載入）"));
        }
        send(sender, lines, NamedTextColor.WHITE);
    }

    private void adjust(CommandSender sender, String[] args, boolean give) {
        EconomyService eco = economy.get();
        if (eco == null || args.length < 4) {
            send(sender, List.of(eco == null ? "經濟服務未啟用（維護模式）"
                    : "用法：/foilaeco " + (give ? "give" : "take") + " <玩家> <貨幣> <金額>"), NamedTextColor.RED);
            return;
        }
        Player p = Bukkit.getPlayerExact(args[1]);
        if (p == null) {
            send(sender, List.of("找不到線上玩家 " + args[1]), NamedTextColor.RED);
            return;
        }
        String currency = args[2].toLowerCase(Locale.ROOT);
        CurrencyDef def = eco.currencies().get(currency);
        if (def == null) {
            send(sender, List.of("沒有貨幣 " + args[2] + "（可用：" + String.join("、", ids()) + "）"), NamedTextColor.RED);
            return;
        }
        Optional<Long> cents = PayCommand.parseAmount(args[3]);
        if (cents.isEmpty()) {
            send(sender, List.of("金額無效：" + args[3]), NamedTextColor.RED);
            return;
        }
        String reason = (give ? "admin-give:" : "admin-take:") + sender.getName();
        TxResult r = give
                ? eco.deposit(p.getUniqueId(), currency, cents.get(), reason, "FoilaRPG")
                : eco.withdraw(p.getUniqueId(), currency, cents.get(), reason, "FoilaRPG");
        log.info(sender.getName() + " " + (give ? "give" : "take") + " " + p.getName() + " " + currency + " "
                + cents.get() + " 分：" + r.status());
        send(sender, List.of(r.ok()
                ? p.getName() + " 的 " + currency + " 餘額現在是 " + def.format(r.balanceCents())
                : "失敗：" + PayCommand.describe(r.status())), r.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);
    }

    private void importCmi(CommandSender sender, boolean apply) {
        String currency = settings.cmiImport().targetCurrency();
        if (apply) {
            if (!Bukkit.getOnlinePlayers().isEmpty()) {
                send(sender, List.of("還有 " + Bukkit.getOnlinePlayers().size() + " 位玩家在線上；請先開白名單、讓所有人離線再匯入"),
                        NamedTextColor.RED);
                return;
            }
            EconomyService eco = economy.get();
            if (eco != null && !eco.idle()) {
                send(sender, List.of("經濟服務還有帳戶在記憶體中或尚未寫完，請稍候幾秒再試"), NamedTextColor.RED);
                return;
            }
        }
        if (!importing.compareAndSet(false, true)) {
            send(sender, List.of("已有匯入正在執行"), NamedTextColor.RED);
            return;
        }
        if (apply) {
            // 再檢查一次：設好旗標之後才上線的人會被擋，旗標之前上線的人在這裡發現
            EconomyService eco = economy.get();
            if (!Bukkit.getOnlinePlayers().isEmpty() || (eco != null && !eco.idle())) {
                importing.set(false);
                send(sender, List.of("剛好有玩家上線，已取消；請再試一次"), NamedTextColor.RED);
                return;
            }
        }
        log.info(sender.getName() + " 執行 /foilaeco import-cmi" + (apply ? " --apply" : "（預覽）"));
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        CompletableFuture<List<String>> f = db.run(conn -> {
            int latest = db.migrator().latest();
            int current = db.migrator().status(conn).current();
            if (current < latest) {
                throw new IllegalStateException("資料庫在 v" + current + "，請先 /foiladb migrate 升到 v" + latest);
            }
            CmiSource.Target target = cmi.target();
            List<CmiRow> rows = cmi.readAll(target);
            CmiImportPlan plan = CmiImportPlan.of(rows);
            List<String> lines = new ArrayList<>();
            lines.add((apply ? "CMI 匯入" : "[預覽，不會寫入] CMI 匯入") + "：來源 " + target);
            lines.add("CMI 共 " + plan.rows() + " 列；要匯入 " + plan.items().size() + " 位，合計 "
                    + CmiImporter.money(plan.totalCents()) + "，匯入到貨幣 " + currency);
            for (Map.Entry<String, Integer> e : plan.skipCounts().entrySet()) {
                lines.add("  略過 " + e.getValue() + " 列：" + e.getKey());
            }
            if (!apply) {
                CmiImporter.Preview p = CmiImporter.preview(conn, plan, currency);
                lines.add("其中 " + p.alreadyImported() + " 位已經匯入過（會略過），實際會新增 " + p.toImport()
                        + " 位，合計 " + CmiImporter.money(p.toImportCents()));
                if (p.playersWithBalance() > 0) {
                    lines.add("注意：其中 " + p.playersWithBalance() + " 位在 " + currency
                            + " 已有餘額，匯入是加上去（不是覆蓋）");
                }
                lines.add("金額最大的 5 位：");
                for (CmiImportPlan.Item it : plan.largest(5)) {
                    lines.add("  " + it.name() + "（" + it.player() + "）：CMI " + it.cmiBalance() + " → "
                            + CmiImporter.money(it.cents()));
                }
                plan.skipped().stream().limit(10).forEach(s ->
                        lines.add("  略過：" + s.name() + "（" + s.rawUuid() + "）：" + s.reason()));
                lines.add("確認無誤後執行 /foilaeco import-cmi --apply");
                return lines;
            }
            Path report = reportDir.resolve("cmi-import-" + stamp + ".tsv");
            CmiImporter.Result r;
            try {
                r = CmiImporter.apply(conn, plan, currency, report);
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException("寫入匯入報表失敗：" + report, ex);
            }
            lines.add("完成：新匯入 " + r.imported() + " 位（" + CmiImporter.money(r.importedCents()) + "），已匯入過略過 "
                    + r.alreadyImported() + " 位，失敗 " + r.failures().size() + " 位");
            r.failures().stream().limit(10).forEach(x -> lines.add("  失敗：" + x));
            lines.add("每位玩家的結果：" + report);
            return lines;
        });
        f.whenComplete((lines, ex) -> {
            importing.set(false);
            if (ex != null) {
                Throwable c = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
                log.severe("CMI 匯入失敗：" + c);
                send(sender, List.of("CMI 匯入失敗：" + c.getMessage()), NamedTextColor.RED);
            } else {
                lines.forEach(l -> log.info("[import-cmi] " + l));
                send(sender, lines, NamedTextColor.WHITE);
            }
        });
    }

    private static void send(CommandSender sender, List<String> lines, NamedTextColor color) {
        for (String l : lines) {
            sender.sendMessage(Component.text(l, color));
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
        if (args.length == 2 && args[0].equalsIgnoreCase("import-cmi")) {
            return List.of("--apply");
        }
        if (args.length == 2) {
            return null; // 玩家名稱
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("take"))) {
            return ids();
        }
        return List.of();
    }
}
