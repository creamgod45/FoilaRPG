package dev.foila.rpg.gear;

import dev.foila.rpg.core.gear.GearData;
import dev.foila.rpg.core.gear.GearRarity;
import dev.foila.rpg.core.gear.GearRules;
import dev.foila.rpg.core.gear.GearTemplate;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.TxResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * /foilagear：裝備強化、修理、查看；管理員發裝備。
 * <ul>
 *   <li>{@code /foilagear info}：手上裝備的資料與下一次強化的成功率、費用。</li>
 *   <li>{@code /foilagear enhance [confirm]}：強化手上的裝備。+6 起有失敗率，失敗只扣材料與金幣，裝備不壞也不降級。</li>
 *   <li>{@code /foilagear repair [confirm]}：修理手上的物品（任何有耐久的物品）。</li>
 *   <li>{@code /foilagear give <玩家> <樣板> [稀有度|random]}：發裝備（foila.admin.gear）。</li>
 * </ul>
 * 玩家指令在玩家自己的區域執行緒上執行，直接改手上的物品；發裝備改排到目標玩家的實體排程器。
 */
public final class GearCommand implements CommandExecutor, TabCompleter {

    private final Plugin plugin;
    private final EquipmentService equipment;
    private final EconomyService economy;
    private final Logger log;

    public GearCommand(Plugin plugin, EquipmentService equipment, EconomyService economy, Logger log) {
        this.plugin = plugin;
        this.equipment = equipment;
        this.economy = economy;
        this.log = log;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        boolean confirm = args.length >= 2 && args[args.length - 1].equalsIgnoreCase("confirm");
        switch (sub) {
            case "info" -> asPlayer(sender, this::info);
            case "enhance" -> asPlayer(sender, p -> enhance(p, confirm));
            case "repair" -> asPlayer(sender, p -> repair(p, confirm));
            case "give" -> give(sender, args);
            case "list" -> list(sender);
            default -> sender.sendMessage(Component.text("用法：/foilagear info|enhance|repair|give|list", NamedTextColor.YELLOW));
        }
        return true;
    }

    private static void asPlayer(CommandSender sender, java.util.function.Consumer<Player> action) {
        if (sender instanceof Player p) {
            action.accept(p);
        } else {
            sender.sendMessage(Component.text("此指令只能由玩家執行", NamedTextColor.RED));
        }
    }

    private GearRules rules() {
        return equipment.settings().rules();
    }

    private String money(long cents) {
        var c = economy.currencies().get(equipment.settings().currency());
        return c == null ? Money.toDecimal(cents) + "" : Money.format(cents, c.singular(), c.plural());
    }

    private void info(Player p) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        Optional<GearData> data = equipment.items().read(hand);
        if (data.isEmpty()) {
            p.sendMessage(Component.text("手上拿的不是 FoilaRPG 裝備", NamedTextColor.YELLOW));
            return;
        }
        GearData d = data.get();
        GearTemplate t = rules().templates().get(d.template());
        p.sendMessage(Component.text("裝備：" + (t == null ? d.template() : t.name()) + "　稀有度 " + d.rarity()
                + "　強化 +" + d.enhance() + "　序號 " + d.serial(), NamedTextColor.AQUA));
        if (d.enhance() < rules().maxEnhance()) {
            p.sendMessage(Component.text(String.format(Locale.ROOT, "下一次強化：成功率 %.0f%%，費用 %s 與 %s × %d",
                    rules().successRate(d.enhance()) * 100, money(rules().enhanceCost(d.enhance())),
                    rules().enhanceMaterial(), rules().materialCount(d.enhance())), NamedTextColor.GRAY));
        }
    }

    private void enhance(Player p, boolean confirm) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        Optional<GearData> data = equipment.items().read(hand);
        GearTemplate t = data.map(d -> rules().templates().get(d.template())).orElse(null);
        if (data.isEmpty() || t == null) {
            p.sendMessage(Component.text("手上拿的不是可強化的裝備", NamedTextColor.RED));
            return;
        }
        GearData d = data.get();
        if (d.enhance() >= rules().maxEnhance()) {
            p.sendMessage(Component.text("已經強化到上限 +" + rules().maxEnhance(), NamedTextColor.YELLOW));
            return;
        }
        long cost = rules().enhanceCost(d.enhance());
        int matCount = rules().materialCount(d.enhance());
        Material mat = Material.matchMaterial(rules().enhanceMaterial());
        double rate = rules().successRate(d.enhance());
        String price = money(cost) + "、" + rules().enhanceMaterial() + " × " + matCount;
        if (!confirm) {
            p.sendMessage(Component.text(String.format(Locale.ROOT,
                    "強化到 +%d：成功率 %.0f%%，花費 %s。失敗只扣材料與金幣，裝備不會壞也不會降級。確定請輸入 /foilagear enhance confirm",
                    d.enhance() + 1, rate * 100, price), NamedTextColor.YELLOW));
            return;
        }
        if (mat == null || (matCount > 0 && !p.getInventory().containsAtLeast(new ItemStack(mat), matCount))) {
            p.sendMessage(Component.text("材料不足：需要 " + rules().enhanceMaterial() + " × " + matCount, NamedTextColor.RED));
            return;
        }
        if (cost > 0) {
            TxResult tx = economy.withdraw(p.getUniqueId(), equipment.settings().currency(), cost,
                    "gear-enhance:" + d.template() + "+" + (d.enhance() + 1), "FoilaRPG");
            if (!tx.ok()) {
                p.sendMessage(Component.text(tx.status() == TxResult.Status.INSUFFICIENT_FUNDS ? "金額不足，需要 " + money(cost)
                        : "扣款失敗：" + tx.status(), NamedTextColor.RED));
                return;
            }
        }
        if (matCount > 0) {
            p.getInventory().removeItem(new ItemStack(mat, matCount));
        }
        GearRules.EnhanceOutcome out = rules().enhance(d.enhance(), ThreadLocalRandom.current().nextDouble());
        if (out == GearRules.EnhanceOutcome.SUCCESS) {
            equipment.items().write(hand, t, d.withEnhance(d.enhance() + 1), rules());
            p.getInventory().setItemInMainHand(hand);
            p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_USE, 1f, 1.4f);
            p.sendMessage(Component.text("強化成功！" + t.name() + " +" + (d.enhance() + 1), NamedTextColor.GREEN));
            if (d.enhance() + 1 >= 8) {
                Component msg = Component.text(p.getName() + " 把 " + t.name() + " 強化到 +" + (d.enhance() + 1) + "！",
                        NamedTextColor.GOLD);
                for (Player other : Bukkit.getOnlinePlayers()) {
                    other.getScheduler().run(plugin, task -> other.sendMessage(msg), null);
                }
            }
            log.info(p.getName() + " 強化 " + d.serial() + "（" + d.template() + "）到 +" + (d.enhance() + 1));
        } else {
            p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_LAND, 1f, 0.8f);
            p.sendMessage(Component.text("強化失敗，材料與金幣已消耗，裝備維持 +" + d.enhance(), NamedTextColor.RED));
        }
        equipment.check(p);
    }

    private void repair(Player p, boolean confirm) {
        ItemStack hand = p.getInventory().getItemInMainHand();
        ItemMeta meta = hand.getType().isAir() ? null : hand.getItemMeta();
        if (!(meta instanceof Damageable dmg) || !dmg.hasDamage() || dmg.getDamage() <= 0) {
            p.sendMessage(Component.text("手上的物品不需要修理", NamedTextColor.YELLOW));
            return;
        }
        int level = equipment.items().read(hand).map(d -> rules().templates().get(d.template()))
                .map(GearTemplate::level).orElse(1);
        long cost = rules().repairCost(dmg.getDamage(), level);
        if (!confirm) {
            p.sendMessage(Component.text("修理費用 " + money(cost) + "。確定請輸入 /foilagear repair confirm",
                    NamedTextColor.YELLOW));
            return;
        }
        if (cost > 0) {
            TxResult tx = economy.withdraw(p.getUniqueId(), equipment.settings().currency(), cost, "gear-repair",
                    "FoilaRPG");
            if (!tx.ok()) {
                p.sendMessage(Component.text(tx.status() == TxResult.Status.INSUFFICIENT_FUNDS ? "金額不足，需要 " + money(cost)
                        : "扣款失敗：" + tx.status(), NamedTextColor.RED));
                return;
            }
        }
        dmg.setDamage(0);
        hand.setItemMeta(dmg);
        p.getInventory().setItemInMainHand(hand);
        p.sendMessage(Component.text("已修理，花費 " + money(cost), NamedTextColor.GREEN));
    }

    private void give(CommandSender sender, String[] args) {
        if (!sender.hasPermission("foila.admin.gear")) {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return;
        }
        if (args.length < 3) {
            sender.sendMessage(Component.text("用法：/foilagear give <玩家> <樣板> [稀有度|random]", NamedTextColor.YELLOW));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        GearTemplate t = rules().templates().get(args[2]);
        if (target == null || t == null) {
            sender.sendMessage(Component.text(target == null ? "玩家不在線上" : "沒有這個樣板", NamedTextColor.RED));
            return;
        }
        String rarityArg = args.length >= 4 ? args[3].toLowerCase(Locale.ROOT) : "random";
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        GearRarity rarity = rarityArg.equals("random") ? rules().rollRarity(rnd) : rules().rarity(rarityArg).orElse(null);
        if (rarity == null) {
            sender.sendMessage(Component.text("沒有這個稀有度：" + rarityArg, NamedTextColor.RED));
            return;
        }
        GearData data = rules().generate(t, rarity, rnd);
        target.getScheduler().run(plugin, task -> {
            ItemStack item = equipment.items().create(t, data, rules());
            target.getInventory().addItem(item).values()
                    .forEach(left -> target.getWorld().dropItemNaturally(target.getLocation(), left));
            target.sendMessage(Component.text("獲得裝備：" + t.name() + "（" + rarity.name() + "）", NamedTextColor.GREEN));
        }, null);
        sender.sendMessage(Component.text("已發給 " + target.getName() + "：" + t.name() + "（" + rarity.name()
                + "，" + data.affixes().size() + " 條詞綴，序號 " + data.serial() + "）", NamedTextColor.GREEN));
        log.info(sender.getName() + " 發裝備 " + data.serial() + "（" + t.id() + "，" + rarity.id() + "）給 " + target.getName());
    }

    private void list(CommandSender sender) {
        for (GearTemplate t : rules().templates().values()) {
            sender.sendMessage(Component.text(t.id() + "　" + t.name() + "　" + t.slot().displayName() + "　"
                    + t.level() + " 級　" + t.material(), NamedTextColor.GRAY));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            out.addAll(List.of("info", "enhance", "repair", "list"));
            if (sender.hasPermission("foila.admin.gear")) {
                out.add("give");
            }
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("enhance") || args[0].equalsIgnoreCase("repair"))) {
            out.add("confirm");
        } else if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            out.addAll(rules().templates().keySet());
        } else if (args.length == 4 && args[0].equalsIgnoreCase("give")) {
            out.add("random");
            rules().rarities().forEach(r -> out.add(r.id()));
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return out.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
