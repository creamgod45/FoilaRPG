package dev.foila.rpg.accessory;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * /foilaacc：打開飾品欄。管理員（foila.admin.accessory）：{@code give <玩家> <飾品>}、{@code list}。
 */
public final class AccessoryCommand implements TabExecutor {

    private static final String ADMIN = "foila.admin.accessory";

    private final Plugin plugin;
    private final AccessoryService service;
    private final AccessoryMenu menu;

    public AccessoryCommand(Plugin plugin, AccessoryService service, AccessoryMenu menu) {
        this.plugin = plugin;
        this.service = service;
        this.menu = menu;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "open" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("give") || sub.equals("list")) {
            if (!sender.hasPermission(ADMIN)) {
                sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
                return true;
            }
            if (sub.equals("list")) {
                for (AccessorySettings.Def d : service.settings().defs().values()) {
                    sender.sendMessage(Component.text(d.id() + "：" + d.name() + "（" + d.type()
                            + (d.mythic().isBlank() ? "" : "，MythicMobs " + d.mythic()) + "）", NamedTextColor.GRAY));
                }
                return true;
            }
            if (args.length < 3) {
                sender.sendMessage(Component.text("用法：/foilaacc give <玩家> <飾品>", NamedTextColor.YELLOW));
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            AccessorySettings.Def d = service.settings().defs().get(args[2]);
            if (target == null || d == null) {
                sender.sendMessage(Component.text(target == null ? "玩家不在線上" : "沒有這個飾品", NamedTextColor.RED));
                return true;
            }
            target.getScheduler().run(plugin, t -> {
                Optional<ItemStack> it = service.items().create(d);
                if (it.isEmpty()) {
                    sender.sendMessage(Component.text("產生不了這個飾品（MythicMobs 物品 " + d.mythic() + " 不存在？）",
                            NamedTextColor.RED));
                    return;
                }
                target.getInventory().addItem(it.get()).values()
                        .forEach(left -> target.getWorld().dropItemNaturally(target.getLocation(), left));
                target.sendMessage(Component.text("獲得飾品：" + d.name(), NamedTextColor.GREEN));
                sender.sendMessage(Component.text("已發給 " + target.getName() + "：" + d.name(), NamedTextColor.GREEN));
                plugin.getLogger().info(sender.getName() + " 發飾品 " + d.id() + " 給 " + target.getName());
            }, null);
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("只有玩家能開飾品欄", NamedTextColor.RED));
            return true;
        }
        p.getScheduler().run(plugin, t -> menu.open(p), null);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.add("open");
            if (sender.hasPermission(ADMIN)) {
                out.addAll(List.of("give", "list"));
            }
        } else if (sender.hasPermission(ADMIN) && args[0].equalsIgnoreCase("give")) {
            if (args.length == 2) {
                Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
            } else if (args.length == 3) {
                out.addAll(service.settings().defs().keySet());
            }
        }
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return out.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(last)).toList();
    }
}
