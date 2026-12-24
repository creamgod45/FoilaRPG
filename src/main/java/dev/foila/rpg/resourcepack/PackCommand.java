package dev.foila.rpg.resourcepack;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /foilapack：
 * <ul>
 *   <li>get：重新下載材質包（玩家，foila.use）</li>
 *   <li>back：線上推送前被送到安全點的玩家，回到原位置（foila.use，限時一次）</li>
 *   <li>status：目前設定、清單、各站成功失敗次數（foila.admin.pack）</li>
 *   <li>reload：重讀 resourcepack.yml 與清單</li>
 *   <li>source [auto|auto-backup|primary|backup] [push]：切換下載來源並寫回設定；加 push 立即推給線上玩家</li>
 *   <li>push &lt;all|玩家&gt;：把目前的 build 推給線上玩家</li>
 * </ul>
 */
public final class PackCommand implements TabExecutor {

    public static final String ADMIN = "foila.admin.pack";

    private final ResourcePackService service;

    public PackCommand(ResourcePackService service) {
        this.service = service;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "get" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("get")) {
            if (!(sender instanceof Player p)) {
                service.tell(sender, "只有玩家能用 get", NamedTextColor.RED);
                return true;
            }
            if (!service.settings().enabled()) {
                service.tell(sender, "伺服器目前沒有啟用材質包推送", NamedTextColor.YELLOW);
                return true;
            }
            service.schedule(p, 1L);
            service.tell(sender, "正在重新送出材質包", NamedTextColor.GREEN);
            return true;
        }
        if (sub.equals("back")) {
            if (sender instanceof Player p) {
                service.back(p);
            } else {
                service.tell(sender, "只有玩家能用 back", NamedTextColor.RED);
            }
            return true;
        }
        if (!sender.hasPermission(ADMIN)) {
            service.tell(sender, "沒有權限", NamedTextColor.RED);
            return true;
        }
        switch (sub) {
            case "status" -> service.status(sender);
            case "reload" -> {
                service.tell(sender, "重新讀取 resourcepack.yml 與清單…", NamedTextColor.GRAY);
                service.reload(sender);
            }
            case "source" -> {
                if (args.length < 2) {
                    PackSource cur = service.settings().source();
                    service.tell(sender, "目前來源：" + cur.key() + "（" + service.describe(cur) + "）。可用："
                            + String.join("、", PackSource.keys()), NamedTextColor.AQUA);
                    return true;
                }
                Optional<PackSource> src = PackSource.parse(args[1]);
                if (src.isEmpty()) {
                    service.tell(sender, "來源只能是 " + String.join("、", PackSource.keys()), NamedTextColor.RED);
                    return true;
                }
                service.setSource(src.get(), sender);
                if (args.length >= 3 && args[2].equalsIgnoreCase("push")) {
                    int n = service.pushAll();
                    service.tell(sender, "已依新來源重送給 " + n + " 位線上玩家", NamedTextColor.GREEN);
                } else {
                    service.tell(sender, "之後登入的玩家用新來源；要讓線上玩家馬上改用，執行 /foilapack push all",
                            NamedTextColor.GRAY);
                }
            }
            case "push" -> {
                if (!service.settings().enabled()) {
                    service.tell(sender, "材質包推送未啟用（enabled: false）", NamedTextColor.YELLOW);
                    return true;
                }
                if (args.length < 2 || args[1].equalsIgnoreCase("all")) {
                    int n = service.pushAll();
                    service.tell(sender, "已排入推送給 " + n + " 位線上玩家", NamedTextColor.GREEN);
                } else {
                    Player target = Bukkit.getPlayerExact(args[1]);
                    if (target == null) {
                        service.tell(sender, "找不到線上玩家：" + args[1], NamedTextColor.RED);
                        return true;
                    }
                    service.push(target);
                    service.tell(sender, "已排入推送給 " + target.getName(), NamedTextColor.GREEN);
                }
            }
            default -> service.tell(sender, "用法：/foilapack <get|back|status|reload|source [來源] [push]|push <all|玩家>>",
                    NamedTextColor.RED);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        boolean admin = sender.hasPermission(ADMIN);
        if (args.length == 1) {
            out.add("get");
            out.add("back");
            if (admin) {
                out.addAll(List.of("status", "reload", "source", "push"));
            }
        } else if (admin && args.length == 2 && args[0].equalsIgnoreCase("source")) {
            out.addAll(PackSource.keys());
        } else if (admin && args.length == 3 && args[0].equalsIgnoreCase("source")) {
            out.add("push");
        } else if (admin && args.length == 2 && args[0].equalsIgnoreCase("push")) {
            out.add("all");
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        }
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return out.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(last)).toList();
    }
}
