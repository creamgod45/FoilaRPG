package dev.foila.rpg.admin;

import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /foilaadmin：管理員調整玩家的職業、轉職、屬性、經驗與等級、技能點。玩家可以在線或離線。
 * 每個子指令有自己的權限節點（foila.admin.player.*）。最後可以加 {@code group=<進度群組>} 指定改哪一份進度（預設 rpg）。
 *
 * <pre>
 * /foilaadmin info &lt;玩家&gt;
 * /foilaadmin class &lt;玩家&gt; reset | set &lt;職業&gt; | advance &lt;進階職業&gt; [force] | revert
 * /foilaadmin attr &lt;玩家&gt; &lt;STR|VIT|AGI|DEX|INT|LUK|points&gt; &lt;set|add|take&gt; &lt;數值&gt;
 * /foilaadmin attr &lt;玩家&gt; reset
 * /foilaadmin xp &lt;玩家&gt; &lt;set|add|take&gt; &lt;數值&gt;
 * /foilaadmin level &lt;玩家&gt; &lt;set|add|take&gt; &lt;數值&gt;
 * /foilaadmin skills &lt;玩家&gt; points &lt;set|add|take&gt; &lt;數值&gt; | reset
 * /foilaadmin cooldown &lt;玩家&gt; clear     （清掉玩家重設職業的冷卻）
 * /foilaadmin notify [list] | &lt;種類|all&gt; &lt;on|off|default&gt;   （全服通知開關，權限 foila.admin.notify）
 * </pre>
 */
public final class AdminCommand implements CommandExecutor, TabCompleter {

    public static final String DEFAULT_GROUP = "rpg";
    private static final List<String> SUBS = List.of("info", "class", "attr", "xp", "level", "skills", "cooldown");
    private static final List<String> CHANGES = List.of("set", "add", "take");

    private final AdminPlayerService service;
    private final ClassResetCooldowns cooldowns;
    private final boolean refundAttributesOnReset;

    private dev.foila.rpg.notify.NotifyCommands notify;

    public void setNotify(dev.foila.rpg.notify.NotifyCommands notify) {
        this.notify = notify;
    }

    public AdminCommand(AdminPlayerService service, ClassResetCooldowns cooldowns, boolean refundAttributesOnReset) {
        this.service = service;
        this.cooldowns = cooldowns;
        this.refundAttributesOnReset = refundAttributesOnReset;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] raw) {
        String group = DEFAULT_GROUP;
        List<String> args = new ArrayList<>();
        for (String a : raw) {
            if (a.toLowerCase(Locale.ROOT).startsWith("group=")) {
                group = a.substring("group=".length());
            } else {
                args.add(a);
            }
        }
        if (!args.isEmpty() && args.get(0).equalsIgnoreCase("notify")) {
            if (!sender.hasPermission("foila.admin.notify")) {
                sender.sendMessage(Component.text("沒有權限（foila.admin.notify）", NamedTextColor.RED));
            } else if (notify != null) {
                notify.system(sender, args.subList(1, args.size()));
            }
            return true;
        }
        if (args.size() < 2) {
            usage(sender);
            return true;
        }
        String sub = args.get(0).toLowerCase(Locale.ROOT);
        if (!SUBS.contains(sub)) {
            usage(sender);
            return true;
        }
        if (!sender.hasPermission("foila.admin.player." + sub)) {
            sender.sendMessage(Component.text("沒有權限（foila.admin.player." + sub + "）", NamedTextColor.RED));
            return true;
        }
        Optional<OfflinePlayer> target = service.resolve(args.get(1));
        if (target.isEmpty()) {
            sender.sendMessage(Component.text("找不到玩家：" + args.get(1) + "（要曾經上線過）", NamedTextColor.RED));
            return true;
        }
        OfflinePlayer t = target.get();
        List<String> rest = args.subList(2, args.size());
        String line = String.join(" ", args);
        switch (sub) {
            case "info" -> service.info(sender, t, group);
            case "class" -> classCmd(sender, t, group, rest, line);
            case "attr" -> attrCmd(sender, t, group, rest, line);
            case "xp", "level" -> {
                Num n = num(sender, rest, 0);
                if (n != null) {
                    service.execute(sender, t, group, line, false, sub.equals("xp")
                            ? (a, p) -> a.xp(p, n.change(), n.amount())
                            : (a, p) -> a.level(p, n.change(), n.amount()));
                }
            }
            case "skills" -> skillsCmd(sender, t, group, rest, line);
            case "cooldown" -> {
                if (!rest.isEmpty() && rest.get(0).equalsIgnoreCase("clear")) {
                    boolean had = cooldowns.clear(t.getUniqueId());
                    sender.sendMessage(Component.text(had ? "已清掉重設職業冷卻" : "這位玩家沒有重設職業冷卻",
                            NamedTextColor.GREEN));
                } else {
                    usage(sender);
                }
            }
            default -> usage(sender);
        }
        return true;
    }

    private void classCmd(CommandSender s, OfflinePlayer t, String group, List<String> rest, String line) {
        if (rest.isEmpty()) {
            usage(s);
            return;
        }
        switch (rest.get(0).toLowerCase(Locale.ROOT)) {
            case "reset" -> service.execute(s, t, group, line, true, (a, p) -> a.resetClass(p, refundAttributesOnReset));
            case "set" -> {
                if (rest.size() < 2) {
                    usage(s);
                    return;
                }
                String cls = rest.get(1).toLowerCase(Locale.ROOT);
                service.execute(s, t, group, line, true, (a, p) -> a.setClass(p, cls));
            }
            case "advance" -> {
                if (rest.size() < 2) {
                    usage(s);
                    return;
                }
                String cls = rest.get(1).toLowerCase(Locale.ROOT);
                boolean force = rest.size() > 2 && rest.get(2).equalsIgnoreCase("force");
                service.execute(s, t, group, line, true, (a, p) -> a.advance(p, cls, force));
            }
            case "revert" -> service.execute(s, t, group, line, true, (a, p) -> a.revertAdvance(p));
            default -> usage(s);
        }
    }

    private void attrCmd(CommandSender s, OfflinePlayer t, String group, List<String> rest, String line) {
        if (rest.isEmpty()) {
            usage(s);
            return;
        }
        String what = rest.get(0);
        if (what.equalsIgnoreCase("reset")) {
            service.execute(s, t, group, line, false, (a, p) -> a.refundAttributes(p));
            return;
        }
        Num n = num(s, rest, 1);
        if (n == null) {
            return;
        }
        if (what.equalsIgnoreCase("points")) {
            service.execute(s, t, group, line, false, (a, p) -> a.attributePoints(p, n.change(), n.amount()));
            return;
        }
        Optional<PrimaryAttribute> attr = PrimaryAttribute.find(what);
        if (attr.isEmpty()) {
            s.sendMessage(Component.text("未知的屬性：" + what + "（STR VIT AGI DEX INT LUK 或 points）", NamedTextColor.RED));
            return;
        }
        service.execute(s, t, group, line, false, (a, p) -> a.allocated(p, attr.get(), n.change(), n.amount()));
    }

    private void skillsCmd(CommandSender s, OfflinePlayer t, String group, List<String> rest, String line) {
        if (rest.isEmpty()) {
            usage(s);
            return;
        }
        if (rest.get(0).equalsIgnoreCase("reset")) {
            service.execute(s, t, group, line, true, (a, p) -> a.resetSkills(p));
            return;
        }
        if (!rest.get(0).equalsIgnoreCase("points")) {
            usage(s);
            return;
        }
        Num n = num(s, rest, 1);
        if (n != null) {
            service.execute(s, t, group, line, true, (a, p) -> a.skillPoints(p, n.change(), n.amount()));
        }
    }

    private record Num(ProfileAdmin.Change change, long amount) {
    }

    /** 從 rest[from] 讀「set|add|take 數值」。 */
    private Num num(CommandSender s, List<String> rest, int from) {
        if (rest.size() < from + 2) {
            usage(s);
            return null;
        }
        ProfileAdmin.Change c = ProfileAdmin.Change.parse(rest.get(from));
        if (c == null) {
            s.sendMessage(Component.text("要寫 set、add 或 take：" + rest.get(from), NamedTextColor.RED));
            return null;
        }
        try {
            long v = Long.parseLong(rest.get(from + 1));
            if (v < 0) {
                throw new NumberFormatException();
            }
            return new Num(c, v);
        } catch (NumberFormatException ex) {
            s.sendMessage(Component.text("數值要是 0 以上的整數：" + rest.get(from + 1), NamedTextColor.RED));
            return null;
        }
    }

    private static void usage(CommandSender s) {
        for (String l : List.of(
                "/foilaadmin info <玩家>",
                "/foilaadmin class <玩家> reset | set <職業> | advance <進階職業> [force] | revert",
                "/foilaadmin attr <玩家> <STR|VIT|AGI|DEX|INT|LUK|points> <set|add|take> <數值>　或　attr <玩家> reset",
                "/foilaadmin xp <玩家> <set|add|take> <數值>",
                "/foilaadmin level <玩家> <set|add|take> <數值>",
                "/foilaadmin skills <玩家> points <set|add|take> <數值>　或　skills <玩家> reset",
                "/foilaadmin cooldown <玩家> clear",
                "/foilaadmin notify [list] | <種類|all> <on|off|default>（全服通知開關）",
                "每個指令最後可加 group=<進度群組>（預設 rpg）；玩家離線也可以改")) {
            s.sendMessage(Component.text(l, NamedTextColor.YELLOW));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(SUBS);
            subs.add("notify");
            return filter(subs, args[0]);
        }
        if (args[0].equalsIgnoreCase("notify")) {
            return filter(dev.foila.rpg.notify.NotifyCommands.completions(args.length - 2, true), args[args.length - 1]);
        }
        if (args.length == 2) {
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String last = args[args.length - 1];
        if (last.toLowerCase(Locale.ROOT).startsWith("group=")) {
            return filter(service.groups().stream().map(g -> "group=" + g).toList(), last);
        }
        List<RpgClass> classes = service.admin().context().classes().all();
        return switch (sub) {
            case "class" -> switch (args.length) {
                case 3 -> filter(List.of("reset", "set", "advance", "revert"), last);
                case 4 -> args[2].equalsIgnoreCase("set") ? filter(classes.stream().map(RpgClass::id).toList(), last)
                        : args[2].equalsIgnoreCase("advance")
                        ? filter(classes.stream().filter(RpgClass::advanced).map(RpgClass::id).toList(), last) : List.of();
                case 5 -> args[2].equalsIgnoreCase("advance") ? filter(List.of("force"), last) : List.of();
                default -> List.of();
            };
            case "attr" -> switch (args.length) {
                case 3 -> {
                    List<String> o = new ArrayList<>(Arrays.stream(PrimaryAttribute.values()).map(Enum::name).toList());
                    o.add("points");
                    o.add("reset");
                    yield filter(o, last);
                }
                case 4 -> args[2].equalsIgnoreCase("reset") ? List.of() : filter(CHANGES, last);
                default -> List.of();
            };
            case "xp", "level" -> args.length == 3 ? filter(CHANGES, last) : List.of();
            case "skills" -> switch (args.length) {
                case 3 -> filter(List.of("points", "reset"), last);
                case 4 -> args[2].equalsIgnoreCase("points") ? filter(CHANGES, last) : List.of();
                default -> List.of();
            };
            case "cooldown" -> args.length == 3 ? filter(List.of("clear"), last) : List.of();
            default -> List.of();
        };
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).distinct().toList();
    }
}
