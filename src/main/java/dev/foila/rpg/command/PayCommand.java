package dev.foila.rpg.command;

import dev.foila.rpg.economy.CurrencyDef;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.TxResult;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * 玩家的經濟指令：
 * <ul>
 *   <li>{@code /foilapay <玩家> <金額>}：轉帳。只能轉給線上、而且與自己在同一種貨幣的世界群組的玩家
 *       （貨幣不能互換，所以在冷兵器世界不能轉給在末日城市的人）。</li>
 *   <li>{@code /foilamoney}：自己每種貨幣的餘額，目前使用的那種排第一。</li>
 * </ul>
 */
public final class PayCommand implements CommandExecutor, TabCompleter {

    public static final String PERMISSION = "foila.pay";

    private final Plugin plugin;
    private final EconomyService economy;
    private final long minCents;

    public PayCommand(Plugin plugin, EconomyService economy, long minCents) {
        this.plugin = plugin;
        this.economy = economy;
        this.minCents = minCents;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("只有玩家可以使用", NamedTextColor.RED));
            return true;
        }
        if (command.getName().equalsIgnoreCase("foilamoney")) {
            money(p);
            return true;
        }
        if (!p.hasPermission(PERMISSION)) {
            p.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return true;
        }
        if (args.length < 2) {
            p.sendMessage(Component.text("用法：/" + label + " <玩家> <金額>", NamedTextColor.YELLOW));
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            p.sendMessage(Component.text("找不到線上玩家 " + args[0], NamedTextColor.RED));
            return true;
        }
        Optional<Long> cents = parseAmount(args[1]);
        if (cents.isEmpty() || cents.get() < minCents) {
            p.sendMessage(Component.text("金額無效（最少 " + BigDecimal.valueOf(minCents, Money.FRACTIONAL_DIGITS)
                    .toPlainString() + "）", NamedTextColor.RED));
            return true;
        }
        TxResult r = pay(economy, p.getUniqueId(), target.getUniqueId(), cents.get());
        String currency = economy.currencyOf(p.getUniqueId());
        CurrencyDef def = economy.currencies().get(currency);
        if (!r.ok()) {
            p.sendMessage(Component.text("轉帳失敗：" + describe(r.status()), NamedTextColor.RED));
            return true;
        }
        p.sendMessage(Component.text("已轉 " + def.format(cents.get()) + " 給 " + target.getName() + "，餘額 "
                + def.format(r.balanceCents()), NamedTextColor.GREEN));
        String from = p.getName();
        // Folia：對方可能在別的區域，訊息排到對方自己的執行緒
        target.getScheduler().run(plugin, t -> target.sendMessage(Component.text(
                from + " 轉給你 " + def.format(cents.get()), NamedTextColor.GREEN)), null);
        return true;
    }

    /** 轉帳規則：付款人與收款人目前的貨幣必須相同。 */
    public static TxResult pay(EconomyService economy, java.util.UUID from, java.util.UUID to, long cents) {
        String currency = economy.currencyOf(from);
        if (!currency.equals(economy.currencyOf(to))) {
            return new TxResult(TxResult.Status.CURRENCY_MISMATCH, economy.balance(from, currency).orElse(0L));
        }
        return economy.transfer(from, to, currency, cents, "FoilaRPG");
    }

    private void money(Player p) {
        String current = economy.currencyOf(p.getUniqueId());
        CurrencyDef def = economy.currencies().get(current);
        p.sendMessage(Component.text(def.singular() + "（這個世界）：" + economy.balance(p.getUniqueId(), current)
                .stream().mapToObj(def::format).findFirst().orElse("載入中"), NamedTextColor.GOLD));
        for (CurrencyDef c : economy.currencies().values()) {
            if (!c.id().equals(current)) {
                p.sendMessage(Component.text(c.singular() + "（只能在它的世界使用）：" + economy.balance(p.getUniqueId(), c.id())
                        .stream().mapToObj(c::format).findFirst().orElse("載入中"), NamedTextColor.GRAY));
            }
        }
    }

    /** 金額字串 → 分；最多兩位小數、正數。 */
    public static Optional<Long> parseAmount(String raw) {
        try {
            BigDecimal d = new BigDecimal(raw.trim());
            if (d.signum() <= 0 || d.scale() > Money.FRACTIONAL_DIGITS) {
                return Optional.empty();
            }
            return Optional.of(d.movePointRight(Money.FRACTIONAL_DIGITS).longValueExact());
        } catch (NumberFormatException | ArithmeticException ex) {
            return Optional.empty();
        }
    }

    static String describe(TxResult.Status s) {
        return switch (s) {
            case OK -> "成功";
            case INSUFFICIENT_FUNDS -> "餘額不足";
            case ACCOUNT_NOT_LOADED -> "帳戶尚未載入（對方或你剛上線，請稍候）";
            case INVALID_AMOUNT -> "金額無效";
            case OVERFLOW -> "餘額超出上限";
            case UNKNOWN_CURRENCY -> "沒有這種貨幣";
            case CURRENCY_MISMATCH -> "對方在另一種貨幣的世界，貨幣不能互轉";
            case SAME_ACCOUNT -> "不能轉給自己";
        };
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1 && command.getName().equalsIgnoreCase("foilapay") ? null : List.of();
    }
}
