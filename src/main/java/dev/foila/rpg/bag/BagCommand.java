package dev.foila.rpg.bag;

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
import java.util.UUID;
import java.util.logging.Logger;

/**
 * /foilabag（權限 foila.admin.bag，預設 OP）。提袋編號可以打完整 UUID，或物品說明上的前 8 碼。
 * <ul>
 *   <li>{@code give <種類> [玩家]}：建立新提袋（先寫資料庫）再發給玩家。</li>
 *   <li>{@code info}：看手上提袋的編號與種類。</li>
 *   <li>{@code list <玩家>}：列出這位玩家建立過或最後打開過的提袋（最新 20 個）。</li>
 *   <li>{@code view <編號>}：唯讀查看內容（不上鎖，不能拿東西）。</li>
 *   <li>{@code take <編號>}：管理員打開提袋，可以把東西拿出來或放進去。一樣要拿到資料庫鎖，
 *       玩家開著時打不開、管理員開著時玩家也打不開，不會兩邊同時改造成複製。打開與關閉的內容都記日誌。</li>
 *   <li>{@code reissue <編號> [玩家]}：補發。內容在同一個資料庫交易內搬到新編號的提袋，舊提袋作廢，
 *       再把新提袋發給玩家（舊物品就算還在也打不開，不會變成兩把鑰匙）。記日誌。</li>
 *   <li>{@code unlock <編號>}：強制解鎖（持有者已不會再上線時使用；他存檔裡未寫完的內容之後會被擋掉）。記日誌。</li>
 * </ul>
 * 所有會改動資料的操作都寫進 logs/bag-admin.log。
 */
public final class BagCommand implements TabExecutor {

    private final Plugin plugin;
    private final BagService service;
    private final BagStore store;
    private final BagItems items;
    private final Logger log;
    private final BagService.Audit audit;
    private final java.util.function.Function<Player, BagService.Viewer> viewers;

    public BagCommand(Plugin plugin, BagService service, BagStore store, BagItems items, Logger log,
                      BagService.Audit audit, java.util.function.Function<Player, BagService.Viewer> viewers) {
        this.plugin = plugin;
        this.service = service;
        this.store = store;
        this.items = items;
        this.log = log;
        this.audit = audit;
        this.viewers = viewers;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(Component.text("用法：/" + label + " give <種類> [玩家] | info | list <玩家> | "
                    + "view <編號> | take <編號> | reissue <編號> [玩家] | unlock <編號>", NamedTextColor.GRAY));
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "give" -> give(sender, args);
            case "info" -> info(sender);
            case "list" -> list(sender, args);
            case "view" -> withBag(sender, args, id -> view(sender, id));
            case "take" -> withBag(sender, args, id -> take(sender, id));
            case "reissue" -> withBag(sender, args, id -> reissue(sender, args, id));
            case "unlock" -> withBag(sender, args, id -> unlock(sender, id));
            default -> sender.sendMessage(Component.text("未知的子指令：" + args[0], NamedTextColor.RED));
        }
        return true;
    }

    private void give(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(Component.text("用法：give <種類> [玩家]", NamedTextColor.RED));
            return;
        }
        BagType type = service.settings().type(args[1]).orElse(null);
        if (type == null) {
            sender.sendMessage(Component.text("沒有這種提袋：" + args[1] + "（可用：" + String.join("、",
                    service.settings().types().keySet()) + "）", NamedTextColor.RED));
            return;
        }
        Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2])
                : sender instanceof Player p ? p : null;
        if (target == null) {
            sender.sendMessage(Component.text("找不到玩家", NamedTextColor.RED));
            return;
        }
        UUID bagId = UUID.randomUUID();
        UUID creator = sender instanceof Player p ? p.getUniqueId() : target.getUniqueId();
        service.create(bagId, type.id(), creator).whenComplete((ok, err) -> {
            if (err != null) {
                log.warning("建立提袋失敗：" + err.getMessage());
                sender.sendMessage(Component.text("建立提袋失敗，請看伺服器紀錄", NamedTextColor.RED));
                return;
            }
            target.getScheduler().run(plugin, t -> {
                ItemStack item = items.create(type, bagId);
                for (ItemStack left : target.getInventory().addItem(item).values()) {
                    target.getWorld().dropItemNaturally(target.getLocation(), left);
                }
                target.sendMessage(Component.text("你獲得了 " + type.name(), NamedTextColor.GOLD));
            }, () -> log.warning("玩家已離線，提袋 " + bagId + " 已建立但未發出"));
            audit.record("管理員 " + sender.getName() + " 發給 " + target.getName() + " 新提袋 " + bagId + "（" + type.id() + "）");
            sender.sendMessage(Component.text("已發給 " + target.getName() + " 一個 " + type.name()
                    + "（編號 " + bagId + "）", NamedTextColor.GREEN));
        });
    }

    private void info(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("只有玩家可以用", NamedTextColor.RED));
            return;
        }
        items.read(p.getInventory().getItemInMainHand()).ifPresentOrElse(
                b -> sender.sendMessage(Component.text("提袋編號 " + b.bagId() + "，種類 " + b.type(), NamedTextColor.GRAY)),
                () -> sender.sendMessage(Component.text("主手沒有拿提袋", NamedTextColor.RED)));
    }

    /** 解析提袋編號（完整 UUID 或至少 4 碼開頭），找到唯一一個才執行。 */
    private void withBag(CommandSender sender, String[] args, java.util.function.Consumer<UUID> action) {
        if (args.length < 2) {
            sender.sendMessage(Component.text("請給提袋編號（完整 UUID 或物品說明上的前 8 碼）", NamedTextColor.RED));
            return;
        }
        String raw = args[1].trim().toLowerCase(Locale.ROOT);
        if (raw.length() == 36) {
            try {
                action.accept(UUID.fromString(raw));
            } catch (IllegalArgumentException ex) {
                sender.sendMessage(Component.text("編號格式不對", NamedTextColor.RED));
            }
            return;
        }
        if (!raw.matches("[0-9a-f-]{4,35}")) {
            sender.sendMessage(Component.text("編號格式不對（要 UUID 或至少 4 碼開頭）", NamedTextColor.RED));
            return;
        }
        store.findByPrefix(raw).whenComplete((found, err) -> {
            if (err != null) {
                sender.sendMessage(Component.text("查詢失敗：" + err.getMessage(), NamedTextColor.RED));
            } else if (found.isEmpty()) {
                sender.sendMessage(Component.text("找不到編號開頭為 " + raw + " 的提袋", NamedTextColor.RED));
            } else if (found.size() > 1) {
                sender.sendMessage(Component.text("有 " + found.size() + " 個提袋符合，請多打幾碼：" + found, NamedTextColor.RED));
            } else {
                action.accept(found.get(0));
            }
        });
    }

    private void list(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(Component.text("用法：list <玩家>", NamedTextColor.RED));
            return;
        }
        Player online = Bukkit.getPlayerExact(args[1]);
        org.bukkit.OfflinePlayer target = online != null ? online : Bukkit.getOfflinePlayerIfCached(args[1]);
        if (target == null) {
            sender.sendMessage(Component.text("找不到玩家 " + args[1] + "（沒有進過這台伺服器）", NamedTextColor.RED));
            return;
        }
        store.listFor(target.getUniqueId(), 20).whenComplete((bags, err) -> {
            if (err != null) {
                sender.sendMessage(Component.text("查詢失敗：" + err.getMessage(), NamedTextColor.RED));
                return;
            }
            if (bags.isEmpty()) {
                sender.sendMessage(Component.text(args[1] + " 沒有提袋紀錄", NamedTextColor.GRAY));
                return;
            }
            sender.sendMessage(Component.text(args[1] + " 的提袋（" + bags.size() + " 個，新的在前）：", NamedTextColor.GOLD));
            for (BagStore.Info b : bags) {
                String role = target.getUniqueId().equals(b.lastOpenedBy()) ? "最後打開" : "建立";
                String lock = b.lockedBy() == null ? "" : "，使用中（" + b.lockedBy() + "）";
                sender.sendMessage(Component.text("- " + b.bagId() + " " + b.type() + "，" + role
                        + "，更新於 " + b.updatedAt() + lock, NamedTextColor.GRAY));
            }
        });
    }

    private void view(CommandSender sender, UUID bagId) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("只有玩家可以用", NamedTextColor.RED));
            return;
        }
        store.find(bagId).whenComplete((info, err) -> {
            if (err != null || info.isEmpty()) {
                sender.sendMessage(Component.text(err != null ? "查詢失敗：" + err.getMessage() : "沒有這個提袋",
                        NamedTextColor.RED));
                return;
            }
            BagStore.Info b = info.get();
            List<byte[]> contents = b.data().isPresent()
                    ? dev.foila.rpg.inventory.SnapshotCodec.decode(b.data().get()).inventory() : List.of();
            p.getScheduler().run(plugin, t -> {
                int size = Math.max(9, Math.min(54, (contents.size() + 8) / 9 * 9));
                BagViewOnlyHolder holder = new BagViewOnlyHolder();
                org.bukkit.inventory.Inventory inv = Bukkit.createInventory(holder, size,
                        Component.text("查看提袋 " + bagId.toString().substring(0, 8) + "（唯讀）", NamedTextColor.DARK_GRAY));
                holder.bind(inv);
                for (int i = 0; i < contents.size() && i < size; i++) {
                    byte[] bytes = contents.get(i);
                    if (bytes.length > 0) {
                        inv.setItem(i, ItemStack.deserializeBytes(bytes));
                    }
                }
                p.openInventory(inv);
                p.sendMessage(Component.text("種類 " + b.type() + "，建立者 " + b.createdBy() + "，最後打開 "
                        + b.lastOpenedBy() + (b.lockedBy() == null ? "" : "，使用中（" + b.lockedBy() + "）"),
                        NamedTextColor.GRAY));
            }, null);
        });
    }

    private void take(CommandSender sender, UUID bagId) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("只有玩家可以用", NamedTextColor.RED));
            return;
        }
        p.getScheduler().run(plugin, t -> service.openAsAdmin(viewers.apply(p), bagId), null);
    }

    private void reissue(CommandSender sender, String[] args, UUID oldId) {
        Player target = args.length >= 3 ? Bukkit.getPlayerExact(args[2])
                : sender instanceof Player p ? p : null;
        if (target == null) {
            sender.sendMessage(Component.text("找不到玩家（要在線上）", NamedTextColor.RED));
            return;
        }
        UUID newId = UUID.randomUUID();
        store.reissue(oldId, newId).whenComplete((r, err) -> {
            if (err != null) {
                sender.sendMessage(Component.text("補發失敗：" + err.getMessage(), NamedTextColor.RED));
                return;
            }
            if (!r.ok()) {
                sender.sendMessage(Component.text("不能補發：" + r.reason(), NamedTextColor.RED));
                return;
            }
            audit.record("管理員 " + sender.getName() + " 補發提袋 " + oldId + " → " + newId + "（" + r.type()
                    + "）給 " + target.getName() + "，舊提袋作廢；內容：" + PaperBagViewer.describeItems(
                    r.data().isPresent() ? dev.foila.rpg.inventory.SnapshotCodec.decode(r.data().get()).inventory()
                            : List.of()));
            BagType type = service.settings().type(r.type()).orElse(null);
            if (type == null) {
                sender.sendMessage(Component.text("內容已搬到新提袋 " + newId + "，但種類 " + r.type()
                        + " 不在設定裡，無法做出物品；請先把種類加回 config", NamedTextColor.RED));
                return;
            }
            target.getScheduler().run(plugin, t -> {
                ItemStack item = items.create(type, newId);
                for (ItemStack left : target.getInventory().addItem(item).values()) {
                    target.getWorld().dropItemNaturally(target.getLocation(), left);
                }
                target.sendMessage(Component.text("管理員補發了你的 " + type.name(), NamedTextColor.GOLD));
            }, () -> log.warning("玩家已離線，補發的提袋 " + newId + " 已建立但未發出（用 reissue " + newId + " 再補一次）"));
            sender.sendMessage(Component.text("已補發 " + newId + " 給 " + target.getName() + "，舊提袋 "
                    + oldId.toString().substring(0, 8) + " 已作廢", NamedTextColor.GREEN));
        });
    }

    private void unlock(CommandSender sender, UUID bagId) {
        store.forceUnlock(bagId).whenComplete((holder, err) -> {
            if (err != null) {
                sender.sendMessage(Component.text("解鎖失敗：" + err.getMessage(), NamedTextColor.RED));
            } else if (holder.isEmpty()) {
                sender.sendMessage(Component.text("這個提袋沒有被鎖住", NamedTextColor.GRAY));
            } else {
                audit.record("管理員 " + sender.getName() + " 強制解鎖提袋 " + bagId + "（原持有者 " + holder.get() + "）");
                sender.sendMessage(Component.text("已解鎖（原持有者 " + holder.get() + "）", NamedTextColor.GREEN));
            }
        });
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("give", "info", "list", "view", "take", "reissue", "unlock")) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) {
                    out.add(s);
                }
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            for (String id : service.settings().types().keySet()) {
                if (id.startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    out.add(id);
                }
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("list")) {
            return null; // 玩家名稱
        } else if (args.length == 3 && (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("reissue"))) {
            return null; // 玩家名稱
        }
        return out;
    }
}
