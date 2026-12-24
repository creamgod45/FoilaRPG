package dev.foila.rpg.command;

import dev.foila.rpg.world.WorldGroups;
import dev.foila.rpg.world.WorldGroupsConfig;
import dev.foila.rpg.world.WorldGroupsRef;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * /foilagroups：世界分組（背包群組、錢包）的查詢與重新載入（需要 foila.admin.groups）。
 * <ul>
 *   <li>{@code /foilagroups}：每個已載入的世界歸到哪個背包群組、哪個錢包，以及原因。</li>
 *   <li>{@code /foilagroups check <世界名稱>}：任何名稱（還沒建立的世界也可以）會歸到哪裡。</li>
 *   <li>{@code /foilagroups reload}：重新讀 config.yml 的 world-groups，驗證通過才換上；
 *       背包在下一次安全檢查（world-inventories.safety-check-seconds）時依新分組切換，貨幣立即生效。</li>
 * </ul>
 * 新載入的世界會在 log 寫出它的分組；沒有歸類的世界寫成警告。
 */
public final class WorldGroupsCommand implements CommandExecutor, TabCompleter, Listener {

    public static final String PERMISSION = "foila.admin.groups";

    private final Plugin plugin;
    private final WorldGroupsRef groups;
    private final Set<String> currencies;
    private final Logger log;
    /** 世界模式（world-modes）：和世界分組一起重新載入與顯示。沒有設定時不處理。 */
    private volatile dev.foila.rpg.world.WorldModes modes;

    public void setWorldModes(dev.foila.rpg.world.WorldModes modes) {
        this.modes = modes;
    }

    /** @param currencies 已設定的貨幣代號（新增貨幣要重開，重新載入不能加） */
    public WorldGroupsCommand(Plugin plugin, WorldGroupsRef groups, Set<String> currencies, Logger log) {
        this.plugin = plugin;
        this.groups = groups;
        this.currencies = Set.copyOf(currencies);
        this.log = log;
    }

    /** 把目前已載入的世界與分組寫進 log；沒有歸類的寫成警告。 */
    public void logLoadedWorlds() {
        WorldGroups g = groups.get();
        log.info("世界分組：預設背包群組 " + g.defaultInventory() + "，預設錢包 " + g.defaultWallet()
                + "，背包群組 " + g.inventoryEntries() + "，錢包 " + g.wallets());
        for (World w : Bukkit.getWorlds()) {
            logWorld(g.match(w.getName()));
        }
    }

    private void logWorld(WorldGroups.Match m) {
        String line = "世界 " + m.world() + " → 背包群組 " + m.inventoryGroup() + "、錢包 " + m.wallet() + "（" + m.reason() + "）";
        if (m.unclassified()) {
            log.warning(line + "：沒有歸類，請確認 world-groups.inventories 是否漏了它");
        } else {
            log.info(line);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        logWorld(groups.get().match(event.getWorld().getName()));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
            return true;
        }
        String sub = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> reload(sender);
            case "check" -> {
                if (args.length < 2) {
                    sender.sendMessage(Component.text("用法：/foilagroups check <世界名稱>", NamedTextColor.YELLOW));
                } else {
                    send(sender, List.of(describe(groups.get().match(args[1]))), NamedTextColor.WHITE);
                }
            }
            default -> list(sender);
        }
        return true;
    }

    private void list(CommandSender sender) {
        WorldGroups g = groups.get();
        List<String> lines = new ArrayList<>();
        lines.add("預設背包群組 " + g.defaultInventory() + "，預設錢包 " + g.defaultWallet());
        for (Map.Entry<String, List<String>> e : g.inventoryEntries().entrySet()) {
            dev.foila.rpg.world.WorldModes wm = modes;
            lines.add("背包群組 " + e.getKey() + "：" + e.getValue() + " → 錢包 " + g.walletOfInventoryGroup(e.getKey())
                    + (wm == null ? "" : "，模式 " + wm.rules().modeOfGroup(e.getKey()).id()));
        }
        lines.add("已載入的世界：");
        for (World w : Bukkit.getWorlds()) {
            lines.add("  " + describe(g.match(w.getName())));
        }
        send(sender, lines, NamedTextColor.WHITE);
    }

    private String describe(WorldGroups.Match m) {
        dev.foila.rpg.world.WorldModes wm = modes;
        String mode = wm == null ? "" : "、模式 " + wm.rules().modeOfGroup(m.inventoryGroup()).id();
        return m.world() + " → 背包 " + m.inventoryGroup() + "、錢包 " + m.wallet() + mode + "（" + m.reason() + "）"
                + (m.unclassified() ? " ⚠ 沒有歸類" : "");
    }

    private void reload(CommandSender sender) {
        File file = new File(plugin.getDataFolder(), "config.yml");
        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            WorldGroups next;
            dev.foila.rpg.world.WorldModeRules nextModes = null;
            dev.foila.rpg.world.WorldModes wm = modes;
            try {
                YamlConfiguration cfg = new YamlConfiguration();
                cfg.load(file);
                next = WorldGroupsConfig.load(cfg, currencies);
                if (wm != null) {
                    nextModes = dev.foila.rpg.world.WorldModeConfig.load(cfg, next.inventoryGroups());
                }
            } catch (Exception ex) {
                log.warning("重新載入世界分組失敗，維持原本的分組：" + ex.getMessage());
                send(sender, List.of("重新載入失敗，維持原本的分組：" + ex.getMessage()), NamedTextColor.RED);
                return;
            }
            WorldGroups before = groups.get();
            groups.set(next);
            if (wm != null && nextModes != null) {
                wm.reload(nextModes);
            }
            List<String> lines = new ArrayList<>();
            lines.add("世界分組已重新載入（" + sender.getName() + "）");
            for (World w : Bukkit.getWorlds()) {
                WorldGroups.Match a = before.match(w.getName());
                WorldGroups.Match b = next.match(w.getName());
                if (!a.inventoryGroup().equals(b.inventoryGroup()) || !a.wallet().equals(b.wallet())) {
                    lines.add("  " + w.getName() + "：背包 " + a.inventoryGroup() + " → " + b.inventoryGroup()
                            + "，錢包 " + a.wallet() + " → " + b.wallet());
                }
            }
            if (lines.size() == 1) {
                lines.add("  已載入的世界分組沒有變化");
            }
            lines.forEach(log::info);
            logLoadedWorlds();
            send(sender, lines, NamedTextColor.GREEN);
        });
    }

    private static void send(CommandSender sender, List<String> lines, NamedTextColor color) {
        for (String l : lines) {
            sender.sendMessage(Component.text(l, color));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            return List.of();
        }
        if (args.length == 1) {
            return List.of("list", "check", "reload").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("check")) {
            return Bukkit.getWorlds().stream().map(World::getName).toList();
        }
        return List.of();
    }
}
