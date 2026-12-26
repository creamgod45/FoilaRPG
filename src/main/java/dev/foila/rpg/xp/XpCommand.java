package dev.foila.rpg.xp;

import dev.foila.rpg.admin.AdminPlayerService;
import dev.foila.rpg.admin.ProfileAdmin;
import dev.foila.rpg.notify.ProgressNotifier;
import dev.foila.rpg.service.ProfileService;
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
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /foilaxp：給職業經驗、經驗加成（永久、限時）。主控台、zMenu、其他插件都可以呼叫，玩家可在線或離線。
 *
 * <pre>
 * /foilaxp give &lt;玩家&gt; &lt;數量&gt; [boost] [group=&lt;群組&gt;] [-s]
 * /foilaxp boost &lt;玩家&gt; &lt;倍率|+%&gt; &lt;時間|permanent&gt; [id=&lt;名稱&gt;] [group=&lt;群組&gt;] [-s]
 * /foilaxp boost remove &lt;玩家&gt; &lt;名稱&gt;
 * /foilaxp boost list &lt;玩家&gt;
 * </pre>
 * give 預設給剛好這個量；加上 boost 才套用玩家的經驗加成。群組預設是玩家現在所在的進度群組（離線時 rpg）。
 * 權限：foila.admin.xp.give、foila.admin.xp.boost。
 */
public final class XpCommand implements CommandExecutor, TabCompleter {

    public static final String DEFAULT_GROUP = "rpg";
    public static final String DEFAULT_ID = "default";

    private final XpService xp;
    private final AdminPlayerService admin;
    private final ProfileService profiles;
    private volatile ProgressNotifier notices;

    public XpCommand(XpService xp, AdminPlayerService admin, ProfileService profiles) {
        this.xp = xp;
        this.admin = admin;
        this.profiles = profiles;
    }

    public void setNotices(ProgressNotifier notices) {
        this.notices = notices;
    }

    /** 解析後的選項（group=、id=、boost、-s），剩下的是一般參數。 */
    public record Options(List<String> args, String group, String id, boolean boosted, boolean silent) {
        public static Options parse(String[] raw) {
            List<String> args = new ArrayList<>();
            String group = null;
            String id = null;
            boolean boosted = false;
            boolean silent = false;
            for (String a : raw) {
                String l = a.toLowerCase(Locale.ROOT);
                if (l.startsWith("group=")) {
                    group = a.substring(6);
                } else if (l.startsWith("id=")) {
                    id = a.substring(3);
                } else if (l.equals("boost") && !args.isEmpty() && args.get(0).equalsIgnoreCase("give")) {
                    boosted = true;
                } else if (l.equals("-s")) {
                    silent = true;
                } else {
                    args.add(a);
                }
            }
            return new Options(args, group, id, boosted, silent);
        }
    }

    /** 名稱只能是英數、底線、減號，最長 32。 */
    public static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_\\-]{1,32}");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] raw) {
        Options o = Options.parse(raw);
        List<String> a = o.args();
        if (a.isEmpty()) {
            usage(sender);
            return true;
        }
        switch (a.get(0).toLowerCase(Locale.ROOT)) {
            case "give" -> {
                if (!perm(sender, "foila.admin.xp.give")) {
                    return true;
                }
                give(sender, o);
            }
            case "boost" -> {
                if (!perm(sender, "foila.admin.xp.boost")) {
                    return true;
                }
                boost(sender, o);
            }
            default -> usage(sender);
        }
        return true;
    }

    private void give(CommandSender sender, Options o) {
        List<String> a = o.args();
        if (a.size() < 3) {
            usage(sender);
            return;
        }
        Optional<OfflinePlayer> t = admin.resolve(a.get(1));
        if (t.isEmpty()) {
            err(sender, "找不到玩家：" + a.get(1) + "（要曾經上線過）");
            return;
        }
        long amount;
        try {
            amount = Long.parseLong(a.get(2));
        } catch (NumberFormatException ex) {
            err(sender, "數量要是整數：" + a.get(2));
            return;
        }
        if (amount <= 0 || amount > ProfileAdmin.MAX_XP) {
            err(sender, "數量要介於 1 與 " + (long) ProfileAdmin.MAX_XP);
            return;
        }
        OfflinePlayer target = t.get();
        String group = o.group() != null ? o.group()
                : profiles.activeGroup(target.getUniqueId()).orElse(DEFAULT_GROUP);
        boolean boosted = o.boosted();
        boolean silent = o.silent();
        String line = "xp give " + amount + (boosted ? " boost" : "");
        // 加成倍率在真正寫入時才算（離線玩家的限時加成照樣以現在時間判斷）
        long[] given = {amount};
        double[] mult = {1.0};
        AdminPlayerService.Op op = (adm, p) -> {
            mult[0] = boosted ? xp.multiplier(target.getUniqueId(), group) : 1.0;
            given[0] = Math.max(1, Math.round(amount * mult[0]));
            ProfileAdmin.Result r = adm.xp(p, ProfileAdmin.Change.ADD, Math.min(given[0], (long) ProfileAdmin.MAX_XP));
            if (r.ok() && mult[0] > 1.0001) {
                return new ProfileAdmin.Result(true, r.message() + "（加成 x" + XpService.fmt(mult[0]) + "）",
                        r.classChanged());
            }
            return r;
        };
        AdminPlayerService.Notice notice = (p, g, msg, before, after) -> {
            ProgressNotifier n = notices;
            if (n == null || silent) {
                return;
            }
            n.xpGained(p, g, amount, given[0], mult[0]);
            n.changed(p, g, before, after, null);
        };
        admin.execute(sender, target, group, line, false, op, notice);
    }

    private void boost(CommandSender sender, Options o) {
        List<String> a = o.args();
        if (a.size() < 3) {
            usage(sender);
            return;
        }
        String second = a.get(1).toLowerCase(Locale.ROOT);
        if (second.equals("list")) {
            withTarget(sender, a.get(2), t -> list(sender, t));
            return;
        }
        if (second.equals("remove")) {
            if (a.size() < 4) {
                usage(sender);
                return;
            }
            withTarget(sender, a.get(2), t -> {
                Optional<XpBoosts.Boost> old = xp.boosts().remove(t.getUniqueId(), a.get(3));
                if (old.isEmpty()) {
                    err(sender, name(t) + " 沒有叫「" + a.get(3) + "」的經驗加成");
                    return;
                }
                ok(sender, "已移除 " + name(t) + " 的經驗加成「" + a.get(3) + "」");
                Player p = Bukkit.getPlayer(t.getUniqueId());
                ProgressNotifier n = notices;
                if (p != null && n != null && !o.silent()) {
                    n.boost(p, "經驗加成「" + a.get(3) + "」被移除了");
                }
            });
            return;
        }
        if (a.size() < 4) {
            usage(sender);
            return;
        }
        Optional<Double> bonus = XpBoosts.parseBonus(a.get(2));
        if (bonus.isEmpty()) {
            err(sender, "倍率寫法：1.5、x2、+50%（要大於 x1，最多 x100）");
            return;
        }
        Optional<Long> secs = XpBoosts.parseSeconds(a.get(3));
        if (secs.isEmpty()) {
            err(sender, "時間寫法：permanent、90、30m、2h、7d、1h30m（最多 3650 天）");
            return;
        }
        String id = o.id() == null ? DEFAULT_ID : o.id();
        if (!validId(id)) {
            err(sender, "名稱只能用英數、底線、減號，最多 32 字");
            return;
        }
        String group = o.group() == null ? XpBoosts.ALL_GROUPS : o.group();
        if (!group.equals(XpBoosts.ALL_GROUPS) && !admin.groups().contains(group)) {
            err(sender, "沒有這個進度群組：" + group + "（可用：" + String.join("、", admin.groups()) + "、*）");
            return;
        }
        withTarget(sender, a.get(1), t -> {
            long now = System.currentTimeMillis();
            long expires = secs.get() == 0 ? 0 : now + secs.get() * 1000;
            XpBoosts.Boost b = new XpBoosts.Boost(id, bonus.get(), expires, group);
            Optional<XpBoosts.Boost> old = xp.boosts().put(t.getUniqueId(), b);
            String desc = describe(b, now);
            double total = xp.boosts().multiplier(t.getUniqueId(),
                    group.equals(XpBoosts.ALL_GROUPS) ? profiles.activeGroup(t.getUniqueId()).orElse(DEFAULT_GROUP)
                            : group, now, xp.cap());
            ok(sender, (old.isPresent() ? "已取代" : "已加上") + " " + name(t) + " 的經驗加成：" + desc
                    + "。目前總倍率 x" + XpService.fmt(total) + "（上限 x" + XpService.fmt(xp.cap()) + "）");
            Player p = Bukkit.getPlayer(t.getUniqueId());
            ProgressNotifier n = notices;
            if (p != null && n != null && !o.silent()) {
                n.boost(p, "你得到經驗加成：" + desc);
            }
        });
    }

    private void list(CommandSender sender, OfflinePlayer t) {
        long now = System.currentTimeMillis();
        List<XpBoosts.Boost> list = xp.boosts().active(t.getUniqueId(), now);
        if (list.isEmpty()) {
            ok(sender, name(t) + " 沒有經驗加成");
            return;
        }
        StringBuilder sb = new StringBuilder(name(t)).append(" 的經驗加成：");
        for (XpBoosts.Boost b : list) {
            sb.append("\n- ").append(describe(b, now));
        }
        for (String g : admin.groups()) {
            sb.append("\n").append(g).append(" 總倍率 x")
                    .append(XpService.fmt(xp.boosts().multiplier(t.getUniqueId(), g, now, xp.cap())));
        }
        ok(sender, sb.toString());
    }

    /** 「default x1.5（全部群組，剩 2 小時）」。 */
    public static String describe(XpBoosts.Boost b, long now) {
        String time = b.permanent() ? "永久" : "剩 " + XpBoosts.describeSeconds((b.expiresAt() - now + 999) / 1000);
        String g = b.group().equals(XpBoosts.ALL_GROUPS) ? "全部群組" : b.group();
        return b.id() + " x" + XpService.fmt(b.multiplier()) + "（" + g + "，" + time + "）";
    }

    private void withTarget(CommandSender sender, String raw, java.util.function.Consumer<OfflinePlayer> action) {
        Optional<OfflinePlayer> t = admin.resolve(raw);
        if (t.isEmpty()) {
            err(sender, "找不到玩家：" + raw + "（要曾經上線過）");
            return;
        }
        action.accept(t.get());
    }

    private static String name(OfflinePlayer t) {
        return t.getName() == null ? t.getUniqueId().toString() : t.getName();
    }

    private static boolean perm(CommandSender s, String node) {
        if (s.hasPermission(node)) {
            return true;
        }
        s.sendMessage(Component.text("沒有權限（" + node + "）", NamedTextColor.RED));
        return false;
    }

    private static void ok(CommandSender s, String msg) {
        s.sendMessage(Component.text(msg, NamedTextColor.GREEN));
    }

    private static void err(CommandSender s, String msg) {
        s.sendMessage(Component.text(msg, NamedTextColor.RED));
    }

    private static void usage(CommandSender s) {
        s.sendMessage(Component.text(String.join("\n",
                "/foilaxp give <玩家> <數量> [boost] [group=<群組>] [-s]",
                "/foilaxp boost <玩家> <倍率|+%> <時間|permanent> [id=<名稱>] [group=<群組>] [-s]",
                "/foilaxp boost remove <玩家> <名稱>",
                "/foilaxp boost list <玩家>"), NamedTextColor.YELLOW));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(List.of("give", "boost"));
        } else if (args.length == 2) {
            if (args[0].equalsIgnoreCase("boost")) {
                out.addAll(List.of("list", "remove"));
            }
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("boost")
                && (args[1].equalsIgnoreCase("list") || args[1].equalsIgnoreCase("remove"))) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (args.length == 3) {
            out.addAll(args[0].equalsIgnoreCase("give") ? List.of("100", "1000") : List.of("1.5", "x2", "+50%"));
        } else if (args.length == 4 && args[0].equalsIgnoreCase("boost")) {
            out.addAll(List.of("30m", "1h", "1d", "permanent"));
        } else {
            out.addAll(List.of("group=", "-s"));
            if (args[0].equalsIgnoreCase("give")) {
                out.add("boost");
            } else {
                out.add("id=");
            }
        }
        return out.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(last)).toList();
    }
}
