package dev.foila.rpg.material;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * /foilamat：
 * <ul>
 *   <li>{@code /foilamat}：素材倉庫；{@code quick}：快速收納；{@code exchange}：兌換；{@code all}：背包素材全部收進去。</li>
 *   <li>管理員（foila.admin.materials）：{@code give|take <玩家> <素材> <數量> [群組]}、{@code info <玩家> [群組]}。
 *       群組沒寫時用 rpg。素材寫法同 materials.yml（mythic:名稱 或 vanilla:材質）。</li>
 * </ul>
 */
public final class MaterialCommand implements TabExecutor {

    private static final String ADMIN = "foila.admin.materials";

    private final MaterialService service;
    private final MaterialMenu menu;

    public MaterialCommand(MaterialService service, MaterialMenu menu) {
        this.service = service;
        this.menu = menu;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "open" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "give", "take", "info" -> admin(sender, sub, args);
            default -> {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage(Component.text("只有玩家能開素材倉庫", NamedTextColor.RED));
                    return true;
                }
                p.getScheduler().run(service.plugin(), t -> {
                    switch (sub) {
                        case "quick", "q" -> menu.openQuick(p);
                        case "exchange", "ex" -> menu.openExchange(p);
                        case "all" -> {
                            if (service.usable(p)) {
                                service.load(p).whenComplete((m, e) ->
                                        p.getScheduler().run(service.plugin(), x -> service.depositAll(p, null), null));
                            } else {
                                p.sendMessage(Component.text("素材倉庫只在 RPG 世界能用", NamedTextColor.RED));
                            }
                        }
                        default -> menu.openStorage(p);
                    }
                }, null);
            }
        }
        return true;
    }

    private void admin(CommandSender sender, String sub, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return;
        }
        boolean info = sub.equals("info");
        if (args.length < (info ? 2 : 4)) {
            sender.sendMessage(Component.text(info ? "用法：/foilamat info <玩家> [群組]"
                    : "用法：/foilamat " + sub + " <玩家> <素材> <數量> [群組]", NamedTextColor.YELLOW));
            return;
        }
        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[1]);
        if (target == null) {
            sender.sendMessage(Component.text("找不到玩家 " + args[1], NamedTextColor.RED));
            return;
        }
        String grp = args.length > (info ? 2 : 4) ? args[info ? 2 : 4] : "rpg";
        if (info) {
            service.adminLoad(target.getUniqueId(), grp).whenComplete((m, err) -> {
                if (err != null) {
                    sender.sendMessage(Component.text("讀取失敗：" + err.getMessage(), NamedTextColor.RED));
                    return;
                }
                sender.sendMessage(Component.text(args[1] + " 在 " + grp + " 的素材倉庫：" + m.size() + " 種",
                        NamedTextColor.AQUA));
                for (Map.Entry<String, Long> e : m.entrySet()) {
                    sender.sendMessage(Component.text("  " + e.getKey() + " ×" + e.getValue(), NamedTextColor.GRAY));
                }
            });
            return;
        }
        ItemRef ref = ItemRef.tryParse(args[2]).orElse(null);
        if (ref == null || !ref.storable()) {
            sender.sendMessage(Component.text("素材寫法不對：用 mythic:名稱 或 vanilla:材質", NamedTextColor.RED));
            return;
        }
        long n;
        try {
            n = Long.parseLong(args[3]);
        } catch (NumberFormatException ex) {
            n = -1;
        }
        if (n <= 0) {
            sender.sendMessage(Component.text("數量要是正整數", NamedTextColor.RED));
            return;
        }
        long amount = n;
        if (sub.equals("give")) {
            service.adminGive(target.getUniqueId(), grp, ref.key(), amount, sender.getName()).whenComplete((t, err) ->
                    sender.sendMessage(err != null
                            ? Component.text("給素材失敗：" + err.getMessage(), NamedTextColor.RED)
                            : Component.text("已給 " + args[1] + " " + ref.key() + " ×" + amount + "（現在 "
                            + t.getOrDefault(ref.key(), amount) + "）", NamedTextColor.GREEN)));
        } else {
            service.adminTake(target.getUniqueId(), grp, ref.key(), amount, sender.getName()).whenComplete((t, err) ->
                    sender.sendMessage(err != null
                            ? Component.text("扣素材失敗：" + err.getMessage(), NamedTextColor.RED)
                            : t.isEmpty() ? Component.text("數量不夠，沒有扣", NamedTextColor.RED)
                            : Component.text("已扣 " + args[1] + " " + ref.key() + " ×" + amount + "（剩 "
                            + t.get().getOrDefault(ref.key(), 0L) + "）", NamedTextColor.GREEN)));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(List.of("open", "quick", "exchange", "all"));
            if (sender.hasPermission(ADMIN)) {
                out.addAll(List.of("give", "take", "info"));
            }
        } else if (sender.hasPermission(ADMIN) && args.length == 2) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (sender.hasPermission(ADMIN) && args.length == 3
                && (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("take"))) {
            out.addAll(service.registry().settings().items().keySet());
            for (String n : service.registry().mythic().names()) {
                out.add("mythic:" + n);
            }
        }
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return out.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(last)).limit(80).toList();
    }
}
