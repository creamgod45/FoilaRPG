package dev.foila.editor;

import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 編輯器函式庫的入口：開選單、聊天室輸入、確認視窗、從清單選擇、拿手上物品。
 * 一個外掛呼叫一次 {@link #install}。
 */
public final class Editors implements Listener {

    /** 函式庫介面版本（語意化版本）。 */
    public static final String API_VERSION = "1.1.0";
    /** 聊天室輸入的預設逾時秒數。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 60;

    private record Pending(Consumer<String> onText, Runnable onCancel, ScheduledTask timeout) {
    }

    private final Plugin plugin;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    private Editors(Plugin plugin) {
        this.plugin = plugin;
    }

    public static Editors install(Plugin plugin) {
        Editors e = new Editors(plugin);
        plugin.getServer().getPluginManager().registerEvents(e, plugin);
        return e;
    }

    public Plugin plugin() {
        return plugin;
    }

    // ---- 選單 ----

    /** 每位玩家呼叫 {@link #open} 的次數：確認視窗、清單選擇用來判斷按鈕之後有沒有接著開別的選單。 */
    private final Map<UUID, Long> opens = new ConcurrentHashMap<>();

    /**
     * 開啟選單（排在玩家自己的實體排程器上，任何執行緒都可呼叫）。直接換成新的介面，不先關閉，
     * 所以從一個選單切到另一個選單時畫面不會閃一下關掉。
     */
    public void open(Player player, Menu menu) {
        opens.merge(player.getUniqueId(), 1L, Long::sum);
        player.getScheduler().run(plugin, t -> player.openInventory(menu.render()), null);
    }

    private long opens(Player player) {
        return opens.getOrDefault(player.getUniqueId(), 0L);
    }

    /** 按鈕的動作做完後如果沒有接著開別的選單，才關閉目前的介面（不然直接換成下一個，不會閃一下）。 */
    private void runThenCloseIfNothingOpened(Player player, Runnable action) {
        long before = opens(player);
        if (action != null) {
            action.run();
        }
        if (opens(player) == before) {
            player.closeInventory();
        }
    }

    /** 確認視窗：左邊確認、右邊取消。 */
    public void confirm(Player player, String question, Runnable yes, Runnable no) {
        Menu menu = Menu.builder(question, 3).noFill()
                .button(11, Icons.of(Material.LIME_CONCRETE, "確認", Theme.OK, List.of(question)),
                        c -> runThenCloseIfNothingOpened(c.player(), yes))
                .button(15, Icons.of(Material.RED_CONCRETE, "取消", Theme.ERROR, List.of()),
                        c -> runThenCloseIfNothingOpened(c.player(), no))
                .build();
        open(player, menu);
    }

    /** 從清單選一個（GUI，選項多時自動分頁）。 */
    public void choose(Player player, String title, List<String> options, Consumer<String> onPick) {
        open(player, chooseMenu(title, options, onPick, 0));
    }

    private Menu chooseMenu(String title, List<String> options, Consumer<String> onPick, int page) {
        return Menu.builder(title, 6)
                .paged(options, page, o -> Icons.of(Material.NAME_TAG, o),
                        (o, c) -> runThenCloseIfNothingOpened(c.player(), () -> onPick.accept(o)),
                        p -> chooseMenu(title, options, onPick, p))
                .build();
    }

    /** 玩家主手上的物品（複本）；空手時 empty。在玩家的執行緒上呼叫。 */
    public static Optional<ItemStack> heldItem(Player player) {
        ItemStack it = player.getInventory().getItemInMainHand();
        return it.getType().isAir() ? Optional.empty() : Optional.of(it.clone());
    }

    // ---- 聊天室輸入 ----

    /** 聊天室輸入一個欄位（預設 60 秒逾時）。值通過驗證才呼叫 onValue；輸入 cancel 或逾時呼叫 onCancel。 */
    public <T> void prompt(Player player, Field<T> field, Consumer<T> onValue, Runnable onCancel) {
        prompt(player, field, onValue, onCancel, DEFAULT_TIMEOUT_SECONDS);
    }

    public <T> void prompt(Player player, Field<T> field, Consumer<T> onValue, Runnable onCancel, int timeoutSeconds) {
        player.getScheduler().run(plugin, t -> {
            player.closeInventory();
            Theme.info(player, "請在聊天室輸入「" + field.name() + "」：" + field.hint() + "（輸入 cancel 取消，"
                    + timeoutSeconds + " 秒後自動取消）");
            ScheduledTask timeout = player.getScheduler().runDelayed(plugin, x -> {
                Pending p = pending.get(player.getUniqueId());
                if (p != null && p.timeout() == x) {
                    pending.remove(player.getUniqueId());
                    Theme.error(player, "「" + field.name() + "」輸入逾時，已取消");
                    if (onCancel != null) {
                        onCancel.run();
                    }
                }
            }, null, timeoutSeconds * 20L);
            Pending old = pending.put(player.getUniqueId(), new Pending(text -> {
                Field.Parsed<T> r = field.parse(text);
                if (!r.ok()) {
                    Theme.error(player, r.error() + "，請重新輸入（或輸入 cancel 取消）");
                    // 留著等下一次輸入：重新放回（逾時照舊）
                    return;
                }
                pending.remove(player.getUniqueId());
                onValue.accept(r.value());
            }, onCancel, timeout));
            if (old != null && old.timeout() != null) {
                old.timeout().cancel();
            }
        }, null);
    }

    /** 這位玩家是否正在聊天室輸入。 */
    public boolean prompting(UUID player) {
        return pending.containsKey(player);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Pending p = pending.get(player.getUniqueId());
        if (p == null) {
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        // 聊天事件在非同步執行緒：切回玩家的實體排程器再處理
        player.getScheduler().run(plugin, t -> {
            Pending cur = pending.get(player.getUniqueId());
            if (cur != p) {
                return;
            }
            if (text.trim().equalsIgnoreCase("cancel") || text.trim().equals("取消")) {
                pending.remove(player.getUniqueId());
                if (cur.timeout() != null) {
                    cur.timeout().cancel();
                }
                Theme.info(player, "已取消");
                if (cur.onCancel() != null) {
                    cur.onCancel().run();
                }
                return;
            }
            cur.onText().accept(text);
            if (!pending.containsKey(player.getUniqueId()) && cur.timeout() != null) {
                cur.timeout().cancel();
            }
        }, null);
    }

    // ---- 選單點擊 ----

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu.Holder holder)) {
            return;
        }
        // 選單裡不能放入或拿出任何物品（包括從自己背包 shift 點進來）
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() == null) {
            return;
        }
        if (event.getClickedInventory() != event.getView().getTopInventory()) {
            java.util.function.BiConsumer<Click, Integer> inv = holder.menu().inventoryClick();
            if (inv != null && event.getClickedInventory() == event.getView().getBottomInventory()) {
                try {
                    inv.accept(new Click(player, event.getClick(), holder.menu(), this), event.getSlot());
                } catch (RuntimeException ex) {
                    plugin.getLogger().warning("編輯器背包點擊執行失敗（" + holder.menu().title() + "）：" + ex);
                    Theme.error(player, "操作失敗：" + ex.getMessage());
                }
            }
            return;
        }
        Menu.Button b = holder.menu().button(event.getRawSlot());
        if (b == null) {
            return;
        }
        Theme.click(player);
        try {
            b.onClick().accept(new Click(player, event.getClick(), holder.menu(), this));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("編輯器按鈕執行失敗（" + holder.menu().title() + "）：" + ex);
            Theme.error(player, "操作失敗：" + ex.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        opens.remove(event.getPlayer().getUniqueId());
        Pending p = pending.remove(event.getPlayer().getUniqueId());
        if (p != null && p.timeout() != null) {
            p.timeout().cancel();
        }
    }
}
