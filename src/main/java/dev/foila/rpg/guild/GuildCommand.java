package dev.foila.rpg.guild;

import dev.foila.rpg.core.guild.Guild;
import dev.foila.rpg.core.guild.GuildPerm;
import dev.foila.rpg.core.guild.GuildRank;
import dev.foila.rpg.economy.Money;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** /foilaguild：公會基礎指令。結果在資料庫寫完後，排回指令發送者自己的執行緒回覆。 */
public final class GuildCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBS = List.of("create", "info", "list", "invite", "accept", "leave", "kick",
            "rank", "leader", "perm", "deposit", "withdraw", "upgrade", "disband", "ledger");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private final Plugin plugin;
    private final GuildService guilds;

    public GuildCommand(Plugin plugin, GuildService guilds) {
        this.plugin = plugin;
        this.guilds = guilds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            list(sender);
            return true;
        }
        if (sub.equals("disband") && args.length >= 3 && args[2].equalsIgnoreCase("--admin")) {
            adminDisband(sender, args[1]);
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("此指令只能由玩家執行（管理員解散：/foilaguild disband <公會> --admin）",
                    NamedTextColor.RED));
            return true;
        }
        UUID me = p.getUniqueId();
        switch (sub) {
            case "info" -> info(p, args.length >= 2 ? guilds.byName(args[1]) : guilds.guildOf(me));
            case "create" -> {
                if (args.length < 3) {
                    usage(p, "/foilaguild create <名稱> <簡稱>（費用 " + Money.toDecimal(guilds.rules().createCostCents()) + "）");
                } else {
                    reply(p, guilds.create(me, p.getName(), args[1], args[2]));
                }
            }
            case "invite" -> {
                Player target = args.length >= 2 ? Bukkit.getPlayerExact(args[1]) : null;
                if (target == null) {
                    usage(p, "/foilaguild invite <線上玩家>");
                } else {
                    reply(p, guilds.invite(me, target.getUniqueId(), target.getName()));
                }
            }
            case "accept" -> reply(p, guilds.accept(me, p.getName()));
            case "leave" -> reply(p, guilds.leave(me, p.getName()));
            case "kick" -> {
                if (args.length < 2) {
                    usage(p, "/foilaguild kick <成員>");
                } else {
                    reply(p, guilds.kick(me, args[1]));
                }
            }
            case "rank" -> {
                Optional<GuildRank> rank = args.length >= 3 ? GuildRank.find(args[2]) : Optional.empty();
                if (rank.isEmpty()) {
                    usage(p, "/foilaguild rank <成員> <vice|officer|member|recruit>");
                } else {
                    reply(p, guilds.setRank(me, args[1], rank.get()));
                }
            }
            case "leader" -> {
                if (args.length < 3 || !args[2].equalsIgnoreCase("confirm")) {
                    usage(p, "/foilaguild leader <成員> confirm（轉讓後你會變成副會長）");
                } else {
                    reply(p, guilds.transferLeader(me, args[1]));
                }
            }
            case "perm" -> perm(p, args);
            case "deposit", "withdraw" -> {
                long cents = args.length >= 2 ? parseMoney(args[1]) : -1;
                if (cents <= 0) {
                    usage(p, "/foilaguild " + sub + " <金額>");
                } else {
                    reply(p, sub.equals("deposit") ? guilds.deposit(me, cents) : guilds.withdraw(me, cents));
                }
            }
            case "upgrade" -> reply(p, guilds.upgrade(me));
            case "disband" -> {
                Optional<Guild> g = guilds.guildOf(me);
                if (g.isEmpty()) {
                    p.sendMessage(Component.text("你不在公會裡", NamedTextColor.RED));
                } else if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
                    usage(p, "/foilaguild disband confirm（成員全部移除，剩餘資金退給會長，無法復原）");
                } else {
                    reply(p, guilds.disband(me, false, g.get().id()));
                }
            }
            case "ledger" -> ledger(p);
            default -> usage(p, "/foilaguild " + String.join("|", SUBS));
        }
        return true;
    }

    private static long parseMoney(String raw) {
        try {
            return Money.fromDecimal(Double.parseDouble(raw));
        } catch (IllegalArgumentException ex) {
            return -1;
        }
    }

    private void usage(Player p, String text) {
        p.sendMessage(Component.text("用法：" + text, NamedTextColor.YELLOW));
    }

    /** 等資料庫寫完，再回到玩家自己的執行緒送訊息。 */
    private void reply(Player p, CompletableFuture<GuildService.Msg> future) {
        future.thenAccept(m -> p.getScheduler().run(plugin, t -> p.sendMessage(Component.text(m.text(),
                m.ok() ? NamedTextColor.GREEN : NamedTextColor.RED)), null));
    }

    private void info(Player p, Optional<Guild> guild) {
        if (guild.isEmpty()) {
            p.sendMessage(Component.text("沒有公會。建立：/foilaguild create <名稱> <簡稱>，或等別人邀請", NamedTextColor.YELLOW));
            return;
        }
        Guild g = guild.get();
        p.sendMessage(Component.text("［" + g.tag() + "］" + g.name() + "　等級 " + g.level() + "　成員 " + g.members().size()
                + "/" + guilds.rules().maxMembers(g.level()) + "　資金 " + guilds.money(g.fundsCents())
                + "　貢獻總和 " + g.totalContribution(), NamedTextColor.GOLD));
        long nextCost = guilds.rules().upgradeCost(g.level());
        if (nextCost >= 0) {
            long need = guilds.rules().upgradeContributionNeeded(g.level());
            p.sendMessage(Component.text("升到 " + (g.level() + 1) + " 級：公會資金 " + guilds.money(nextCost)
                    + "（升級時扣除），貢獻總和 " + need + "（不扣除）", NamedTextColor.GRAY));
            if (guilds.rules().upgradeReady(g.level(), g.fundsCents(), g.totalContribution())) {
                p.sendMessage(Component.text(g.can(p.getUniqueId(), GuildPerm.UPGRADE)
                        ? "已達標，輸入 /fg upgrade 升級"
                        : "已達標，請會長或有升級權限的人輸入 /fg upgrade 升級", NamedTextColor.GREEN));
            } else {
                List<String> missing = new ArrayList<>();
                if (g.fundsCents() < nextCost) {
                    missing.add("資金差 " + guilds.money(nextCost - g.fundsCents()));
                }
                if (g.totalContribution() < need) {
                    missing.add("貢獻差 " + (need - g.totalContribution()));
                }
                p.sendMessage(Component.text("還沒達標：" + String.join("，", missing), NamedTextColor.GRAY));
            }
        } else {
            p.sendMessage(Component.text("已是最高等級", NamedTextColor.GRAY));
        }
        List<Guild.Member> members = new ArrayList<>(g.members().values());
        members.sort(Comparator.comparing(Guild.Member::rank).thenComparing(Guild.Member::name));
        for (Guild.Member m : members) {
            boolean online = Bukkit.getPlayer(m.uuid()) != null;
            p.sendMessage(Component.text((online ? "● " : "○ ") + m.rank().displayName() + "　" + m.name()
                    + "　貢獻 " + m.contribution(), online ? NamedTextColor.GREEN : NamedTextColor.GRAY));
        }
    }

    private void list(CommandSender sender) {
        List<Guild> all = new ArrayList<>(guilds.all());
        all.sort(Comparator.comparingInt(Guild::level).reversed().thenComparing(Guild::name));
        if (all.isEmpty()) {
            sender.sendMessage(Component.text("目前沒有公會", NamedTextColor.YELLOW));
        }
        for (Guild g : all) {
            sender.sendMessage(Component.text("［" + g.tag() + "］" + g.name() + "　Lv" + g.level() + "　"
                    + g.members().size() + " 人", NamedTextColor.AQUA));
        }
    }

    private void perm(Player p, String[] args) {
        Optional<Guild> g = guilds.guildOf(p.getUniqueId());
        if (args.length < 4) {
            if (g.isPresent()) {
                for (GuildRank r : GuildRank.values()) {
                    p.sendMessage(Component.text(r.displayName() + "：" + String.join("、",
                            g.get().rankPerms().get(r).stream().sorted().map(GuildPerm::displayName).toList()),
                            NamedTextColor.GRAY));
                }
            }
            usage(p, "/foilaguild perm <階級> <" + String.join("|", Arrays.stream(GuildPerm.values())
                    .map(GuildPerm::key).toList()) + "> <on|off>");
            return;
        }
        Optional<GuildRank> rank = GuildRank.find(args[1]);
        Optional<GuildPerm> perm = GuildPerm.find(args[2]);
        if (rank.isEmpty() || perm.isEmpty() || !(args[3].equalsIgnoreCase("on") || args[3].equalsIgnoreCase("off"))) {
            usage(p, "/foilaguild perm <階級> <權限> <on|off>");
            return;
        }
        reply(p, guilds.setPerm(p.getUniqueId(), rank.get(), perm.get(), args[3].equalsIgnoreCase("on")));
    }

    private void ledger(Player p) {
        Optional<Guild> g = guilds.guildOf(p.getUniqueId());
        if (g.isEmpty()) {
            p.sendMessage(Component.text("你不在公會裡", NamedTextColor.RED));
            return;
        }
        Guild guild = g.get();
        GuildRank rank = guild.member(p.getUniqueId()).map(Guild.Member::rank).orElse(GuildRank.RECRUIT);
        if (rank.ordinal() > GuildRank.OFFICER.ordinal()) {
            p.sendMessage(Component.text("幹部以上才能看公會流水帳", NamedTextColor.RED));
            return;
        }
        guilds.ledger(guild.id(), 15).thenAccept(rows -> p.getScheduler().run(plugin, t -> {
            p.sendMessage(Component.text("公會流水帳（最近 " + rows.size() + " 筆）", NamedTextColor.GOLD));
            for (GuildRepository.LedgerRow r : rows) {
                String who = r.actor() == null ? "－" : guild.member(r.actor()).map(Guild.Member::name)
                        .orElse(r.actor().toString().substring(0, 8));
                p.sendMessage(Component.text(TIME.format(r.at().toInstant()) + "　" + who + "　" + r.kind() + "　"
                        + Money.toDecimal(r.amountCents()) + "　餘額 " + Money.toDecimal(r.balanceAfterCents())
                        + (r.note().isEmpty() ? "" : "　" + r.note()), NamedTextColor.GRAY));
            }
        }, null));
    }

    private void adminDisband(CommandSender sender, String name) {
        if (!sender.hasPermission("foila.admin.guild")) {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return;
        }
        Optional<Guild> g = guilds.byName(name);
        if (g.isEmpty()) {
            sender.sendMessage(Component.text("沒有這個公會", NamedTextColor.RED));
            return;
        }
        UUID actor = sender instanceof Player p ? p.getUniqueId() : null;
        guilds.disband(actor, true, g.get().id()).thenAccept(m -> {
            if (sender instanceof Player p) {
                p.getScheduler().run(plugin, t -> p.sendMessage(Component.text(m.text())), null);
            } else {
                Bukkit.getGlobalRegionScheduler().execute(plugin, () -> sender.sendMessage(Component.text(m.text())));
            }
        });
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(SUBS);
        } else if (args.length == 2) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "invite" -> Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                case "kick", "rank", "leader" -> {
                    if (sender instanceof Player p) {
                        guilds.guildOf(p.getUniqueId()).ifPresent(g -> g.members().values().forEach(m -> out.add(m.name())));
                    }
                }
                case "perm" -> Arrays.stream(GuildRank.values()).filter(r -> r != GuildRank.LEADER)
                        .forEach(r -> out.add(r.key()));
                case "info" -> guilds.all().forEach(g -> out.add(g.name()));
                case "disband" -> out.add("confirm");
                default -> {
                }
            }
        } else if (args.length == 3) {
            switch (args[0].toLowerCase(Locale.ROOT)) {
                case "rank" -> Arrays.stream(GuildRank.values()).filter(r -> r != GuildRank.LEADER)
                        .forEach(r -> out.add(r.key()));
                case "perm" -> Arrays.stream(GuildPerm.values()).forEach(pm -> out.add(pm.key()));
                case "leader" -> out.add("confirm");
                default -> {
                }
            }
        } else if (args.length == 4 && args[0].equalsIgnoreCase("perm")) {
            out.addAll(List.of("on", "off"));
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return out.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
