package dev.foila.rpg.skill;

import dev.foila.rpg.core.ManaRegen;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * /foilamana（補魔力）、/foilahp（補血）共用：給道具、zMenu、MythicMobs 等插件用指令觸發（主控台、指令方塊、有權限的玩家都可以）。
 *
 * <pre>
 * /foilamana full &lt;玩家&gt;                       立刻回滿
 * /foilamana add &lt;玩家&gt; &lt;點數|百分比%&gt;         立刻回一些
 * /foilamana regen &lt;玩家&gt; &lt;總量|百分比%&gt; &lt;秒數&gt; [curve:linear|ease-in|ease-out|ease-in-out] [every:秒] [id:名稱]
 * /foilamana stop &lt;玩家&gt; [名稱]
 * /foilamana info &lt;玩家&gt;
 * 最後加 -s：不回訊息給下指令的人（給插件用，不洗主控台）。
 * </pre>
 */
public final class RestoreCommand implements CommandExecutor, TabCompleter {

    /** 預設每 0.5 秒回一次。 */
    public static final int DEFAULT_INTERVAL_TICKS = 10;

    private final Plugin plugin;
    private final RestoreService mana;
    private final String label;

    /** @param label 指令名稱（foilamana、foilahp），用在說明裡 */
    public RestoreCommand(Plugin plugin, RestoreService service, String label) {
        this.plugin = plugin;
        this.mana = service;
        this.label = label;
    }

    /** 解析好的 regen 參數（純資料，方便測試）。 */
    public record RegenArgs(RestoreService.Amount amount, double seconds, ManaRegen.Curve curve, int intervalTicks,
                            String id) {
    }

    /** 解析 regen 的參數（玩家名之後的部分）；錯誤時 error 有訊息。 */
    public static RegenArgs parseRegen(List<String> a, Consumer<String> error) {
        if (a.size() < 2) {
            error.accept("用法：regen <玩家> <總量|百分比%> <秒數> [curve:...] [every:秒] [id:名稱]");
            return null;
        }
        Optional<RestoreService.Amount> amount = RestoreService.Amount.parse(a.get(0));
        if (amount.isEmpty()) {
            error.accept("總量要大於 0（點數最多 1000000，百分比最多 1000%）：" + a.get(0));
            return null;
        }
        double seconds;
        try {
            seconds = Double.parseDouble(a.get(1));
        } catch (NumberFormatException ex) {
            seconds = -1;
        }
        if (!(seconds >= 0.05) || seconds > 3600) {
            error.accept("秒數要介於 0.05 與 3600：" + a.get(1));
            return null;
        }
        ManaRegen.Curve curve = ManaRegen.Curve.LINEAR;
        int interval = DEFAULT_INTERVAL_TICKS;
        String id = "default";
        for (String opt : a.subList(2, a.size())) {
            String o = opt.toLowerCase(Locale.ROOT);
            int c = o.indexOf(':') >= 0 ? o.indexOf(':') : o.indexOf('=');
            String key = c < 0 ? o : o.substring(0, c);
            String val = c < 0 ? "" : opt.substring(c + 1);
            switch (key) {
                case "curve" -> {
                    Optional<ManaRegen.Curve> cv = ManaRegen.Curve.parse(val);
                    if (cv.isEmpty()) {
                        error.accept("曲線只能是 linear、ease-in、ease-out、ease-in-out：" + val);
                        return null;
                    }
                    curve = cv.get();
                }
                case "every", "interval" -> {
                    double s;
                    try {
                        s = Double.parseDouble(val);
                    } catch (NumberFormatException ex) {
                        s = -1;
                    }
                    if (!(s >= 0.05) || s > 60) {
                        error.accept("間隔要介於 0.05 與 60 秒：" + val);
                        return null;
                    }
                    interval = (int) Math.max(1, Math.round(s * 20));
                }
                case "id" -> {
                    if (!val.matches("[A-Za-z0-9_.-]{1,32}")) {
                        error.accept("效果名稱只能用英數字、底線、點、減號，最多 32 字：" + val);
                        return null;
                    }
                    id = val;
                }
                default -> {
                    error.accept("不認得的參數：" + opt + "（可用 curve:、every:、id:）");
                    return null;
                }
            }
        }
        return new RegenArgs(amount.get(), seconds, curve, interval, id);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] raw) {
        List<String> args = new ArrayList<>(Arrays.asList(raw));
        boolean silent = args.removeIf(a -> a.equalsIgnoreCase("-s"));
        if (args.size() < 2) {
            usage(sender);
            return true;
        }
        String sub = args.get(0).toLowerCase(Locale.ROOT);
        Player target = Bukkit.getPlayerExact(args.get(1));
        if (target == null) {
            reply(sender, "玩家不在線：" + args.get(1), false, silent);
            return true;
        }
        List<String> rest = args.subList(2, args.size());
        switch (sub) {
            case "full" -> run(sender, target, silent, p -> mana.full(p));
            case "add" -> {
                Optional<RestoreService.Amount> a = rest.isEmpty() ? Optional.empty() : RestoreService.Amount.parse(rest.get(0));
                if (a.isEmpty()) {
                    reply(sender, "用法：/" + label + " add <玩家> <點數|百分比%>", false, silent);
                    return true;
                }
                run(sender, target, silent, p -> mana.add(p, a.get()));
            }
            case "regen" -> {
                String[] err = new String[1];
                RegenArgs r = parseRegen(rest, e -> err[0] = e);
                if (r == null) {
                    reply(sender, err[0], false, silent);
                    return true;
                }
                run(sender, target, silent, p -> mana.regen(p, r.id(), r.amount(), r.seconds(), r.curve(), r.intervalTicks()));
            }
            case "stop" -> {
                String id = rest.isEmpty() ? null : rest.get(0);
                run(sender, target, silent, p -> new RestoreService.Result(true,
                        p.getName() + " 停止了 " + mana.stop(p, id) + " 個" + mana.name() + "回復"));
            }
            case "info" -> run(sender, target, false, p -> new RestoreService.Result(true, mana.info(p)));
            default -> usage(sender);
        }
        return true;
    }

    /** 排到目標玩家的執行緒上做，再回訊息給下指令的人。 */
    private void run(CommandSender sender, Player target, boolean silent,
                     java.util.function.Function<Player, RestoreService.Result> op) {
        target.getScheduler().run(plugin, t -> {
            RestoreService.Result r = op.apply(target);
            reply(sender, r.message(), r.ok(), silent);
        }, () -> reply(sender, "玩家已離線", false, silent));
    }

    private void reply(CommandSender sender, String msg, boolean ok, boolean silent) {
        if (silent) {
            return;
        }
        Component c = Component.text(msg, ok ? NamedTextColor.GREEN : NamedTextColor.RED);
        if (sender instanceof Player p) {
            p.getScheduler().run(plugin, t -> p.sendMessage(c), null);
        } else {
            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> sender.sendMessage(c));
        }
    }

    private void usage(CommandSender s) {
        String n = mana.name();
        for (String l : List.of(
                "/" + label + " full <玩家>　" + n + "立刻回滿",
                "/" + label + " add <玩家> <點數|百分比%>　立刻回一些",
                "/" + label + " regen <玩家> <總量|百分比%> <秒數> [curve:linear|ease-in|ease-out|ease-in-out] [every:秒] [id:名稱]",
                "/" + label + " stop <玩家> [名稱]　/" + label + " info <玩家>",
                "最後加 -s 不回訊息（給插件用）。同名效果重新觸發會取代，不同名稱同時進行。")) {
            s.sendMessage(Component.text(l, NamedTextColor.YELLOW));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(List.of("full", "add", "regen", "stop", "info"), args[0]);
        }
        if (args.length == 2) {
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
        }
        if (args[0].equalsIgnoreCase("regen") && args.length >= 5) {
            return filter(List.of("curve:linear", "curve:ease-in", "curve:ease-out", "curve:ease-in-out", "every:0.5",
                    "id:", "-s"), args[args.length - 1]);
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }
}
