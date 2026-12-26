package dev.foila.rpg.material;

import dev.foila.rpg.storage.KeyedSequencer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * 素材倉庫：存入、取出、兌換。
 *
 * <p>防複製的順序：存入時先在玩家的執行緒上把物品從背包拿掉，再寫資料庫（失敗就還給玩家）；
 * 取出與兌換時先在資料庫用「夠才扣」扣掉，成功後才在玩家的執行緒上給物品（玩家已下線或換了世界群組就退回倉庫）。
 * 同一位玩家的資料庫工作依序執行（{@link KeyedSequencer}）。
 *
 * <p>倉庫依進度群組分開（預設只有 rpg 能用，見 materials.yml 的 groups）。
 */
public final class MaterialService {

    /** 背包裡會被收納的格子：主背包與快捷欄（0～35），不含盔甲與副手。 */
    private static final int STORAGE_SLOTS = 36;

    /** 兌換結果的產生方式（MythicMobs 物品、原版、FoilaRPG 裝備與飾品），回傳要給的物品；產生不了時 empty。 */
    @FunctionalInterface
    public interface ResultFactory {
        Optional<List<ItemStack>> create(ItemRef ref, int amount);
    }

    private record Stock(String group, Map<String, Long> amounts) {
    }

    private final Plugin plugin;
    private final Logger log;
    private final MaterialRegistry registry;
    private final MaterialRepository repo;
    private final Function<UUID, String> groupOf;
    private final Function<UUID, Integer> levelOf;
    private volatile ExchangeSettings exchange;
    private volatile ResultFactory results = (ref, n) -> Optional.empty();
    private final KeyedSequencer<UUID> seq = new KeyedSequencer<>();
    private final Map<UUID, Stock> cache = new ConcurrentHashMap<>();

    public MaterialService(Plugin plugin, Logger log, MaterialRegistry registry, MaterialRepository repo,
                           ExchangeSettings exchange, Function<UUID, String> groupOf, Function<UUID, Integer> levelOf) {
        this.plugin = plugin;
        this.log = log;
        this.registry = registry;
        this.repo = repo;
        this.exchange = exchange;
        this.groupOf = groupOf;
        this.levelOf = levelOf;
    }

    public Plugin plugin() {
        return plugin;
    }

    public MaterialRegistry registry() {
        return registry;
    }

    public ExchangeSettings exchange() {
        return exchange;
    }

    public void setExchange(ExchangeSettings next) {
        this.exchange = next;
    }

    public void setResults(ResultFactory f) {
        this.results = f == null ? (ref, n) -> Optional.empty() : f;
    }

    public String groupOf(Player p) {
        return groupOf.apply(p.getUniqueId());
    }

    /** 玩家現在所在的地方能不能用素材倉庫。 */
    public boolean usable(Player p) {
        return registry.settings().allowed(groupOf(p));
    }

    public void forget(UUID uuid) {
        cache.remove(uuid);
    }

    /** 快取中的存量（這個群組的）；沒載入過時 empty。 */
    public Optional<Map<String, Long>> cached(Player p) {
        Stock s = cache.get(p.getUniqueId());
        return s != null && s.group().equals(groupOf(p)) ? Optional.of(Map.copyOf(s.amounts())) : Optional.empty();
    }

    /** 從資料庫讀存量（任何執行緒）。 */
    public CompletableFuture<Map<String, Long>> load(Player p) {
        UUID id = p.getUniqueId();
        String grp = groupOf(p);
        return seq.submit(id, () -> repo.load(id, grp)).thenApply(m -> {
            cache.put(id, new Stock(grp, new ConcurrentHashMap<>(m)));
            return m;
        });
    }

    private void updateCache(UUID id, String grp, Map<String, Long> totals) {
        cache.compute(id, (k, old) -> {
            Stock s = old != null && old.group().equals(grp) ? old : null;
            if (s == null) {
                return old; // 不是同一份：下次開選單會重讀
            }
            totals.forEach((key, v) -> {
                if (v <= 0) {
                    s.amounts().remove(key);
                } else {
                    s.amounts().put(key, v);
                }
            });
            return s;
        });
    }

    private void onPlayer(Player p, Runnable r) {
        p.getScheduler().run(plugin, t -> r.run(), null);
    }

    // ------------------------------------------------------------------ 存入

    /** 把背包某一格的素材整疊存進倉庫（在玩家的執行緒上呼叫）。after 在完成後於玩家的執行緒上執行。 */
    public void depositSlot(Player p, int slot, Runnable after) {
        if (!usable(p)) {
            p.sendMessage(Component.text("這裡不能用素材倉庫（只在 RPG 世界）", NamedTextColor.RED));
            return;
        }
        if (slot < 0 || slot >= STORAGE_SLOTS) {
            return;
        }
        PlayerInventory inv = p.getInventory();
        ItemStack it = inv.getItem(slot);
        if (it == null || it.getType().isAir()) {
            return;
        }
        Optional<String> key = registry.match(it);
        if (key.isEmpty()) {
            p.sendMessage(Component.text("這不是倉庫收的素材", NamedTextColor.RED));
            return;
        }
        ItemStack taken = it.clone();
        inv.setItem(slot, null);
        Map<String, Long> amounts = Map.of(key.get(), (long) taken.getAmount());
        store(p, amounts, List.of(taken), "deposit", after);
    }

    /** 把背包裡所有認得的素材都存進倉庫（在玩家的執行緒上呼叫）。 */
    public void depositAll(Player p, Runnable after) {
        if (!usable(p)) {
            p.sendMessage(Component.text("這裡不能用素材倉庫（只在 RPG 世界）", NamedTextColor.RED));
            return;
        }
        PlayerInventory inv = p.getInventory();
        Map<String, Long> amounts = new LinkedHashMap<>();
        List<ItemStack> taken = new ArrayList<>();
        for (int i = 0; i < STORAGE_SLOTS; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null || it.getType().isAir()) {
                continue;
            }
            Optional<String> key = registry.match(it);
            if (key.isPresent()) {
                amounts.merge(key.get(), (long) it.getAmount(), Long::sum);
                taken.add(it.clone());
                inv.setItem(i, null);
            }
        }
        if (amounts.isEmpty()) {
            p.sendMessage(Component.text("背包裡沒有倉庫收的素材", NamedTextColor.YELLOW));
            if (after != null) {
                after.run();
            }
            return;
        }
        store(p, amounts, taken, "deposit-all", after);
    }

    private void store(Player p, Map<String, Long> amounts, List<ItemStack> taken, String reason, Runnable after) {
        UUID id = p.getUniqueId();
        String grp = groupOf(p);
        seq.submit(id, () -> repo.add(id, grp, amounts, reason)).whenComplete((totals, err) -> onPlayer(p, () -> {
            if (err != null) {
                log.warning("素材存入失敗（" + p.getName() + "）：" + err);
                give(p, taken);
                p.sendMessage(Component.text("存入失敗，素材已還給你，請稍後再試", NamedTextColor.RED));
            } else {
                updateCache(id, grp, totals);
                long total = amounts.values().stream().mapToLong(Long::longValue).sum();
                if (amounts.size() == 1) {
                    String key = amounts.keySet().iterator().next();
                    p.sendMessage(Component.text("收進倉庫：", NamedTextColor.GREEN).append(registry.displayName(key))
                            .append(Component.text(" ×" + total + "（共 " + totals.getOrDefault(key, total) + "）",
                                    NamedTextColor.GREEN)));
                } else {
                    p.sendMessage(Component.text("收進倉庫：" + amounts.size() + " 種素材，共 " + total + " 個",
                            NamedTextColor.GREEN));
                }
            }
            if (after != null) {
                after.run();
            }
        }));
    }

    // ------------------------------------------------------------------ 取出

    /**
     * 取出素材：最多 amount 個，而且不超過背包放得下的量（在玩家的執行緒上呼叫）。
     */
    public void withdraw(Player p, String key, long amount, Runnable after) {
        if (!usable(p)) {
            p.sendMessage(Component.text("這裡不能用素材倉庫（只在 RPG 世界）", NamedTextColor.RED));
            return;
        }
        Optional<ItemStack> sample = registry.create(key, 1);
        if (sample.isEmpty()) {
            p.sendMessage(Component.text("這種素材現在產生不了，先留在倉庫裡", NamedTextColor.RED));
            return;
        }
        long have = cached(p).map(m -> m.getOrDefault(key, 0L)).orElse(0L);
        long n = Math.min(Math.min(amount, have), room(p.getInventory(), sample.get()));
        if (n <= 0) {
            p.sendMessage(Component.text(have <= 0 ? "倉庫裡沒有這種素材" : "背包放不下了", NamedTextColor.RED));
            return;
        }
        UUID id = p.getUniqueId();
        String grp = groupOf(p);
        Map<String, Long> cost = Map.of(key, n);
        seq.submit(id, () -> repo.take(id, grp, cost, "withdraw")).whenComplete((res, err) -> {
            if (err != null || res.isEmpty()) {
                if (err != null) {
                    log.warning("素材取出失敗（" + p.getName() + "）：" + err);
                }
                onPlayer(p, () -> {
                    p.sendMessage(Component.text(err != null ? "取出失敗，請稍後再試" : "倉庫裡的數量不夠", NamedTextColor.RED));
                    load(p).whenComplete((m, e) -> {
                        if (after != null) {
                            onPlayer(p, after);
                        }
                    });
                });
                return;
            }
            updateCache(id, grp, res.get());
            deliver(p, grp, cost, () -> stacks(sample.get(), n), "withdraw-refund", items -> {
                p.sendMessage(Component.text("從倉庫取出：", NamedTextColor.GREEN).append(registry.displayName(key))
                        .append(Component.text(" ×" + n, NamedTextColor.GREEN)));
            }, after);
        });
    }

    /** 背包主欄位還能放幾個這種物品。 */
    static long room(PlayerInventory inv, ItemStack sample) {
        long room = 0;
        int max = sample.getMaxStackSize();
        for (int i = 0; i < STORAGE_SLOTS; i++) {
            ItemStack it = inv.getItem(i);
            if (it == null || it.getType().isAir()) {
                room += max;
            } else if (it.isSimilar(sample)) {
                room += Math.max(0, max - it.getAmount());
            }
        }
        return room;
    }

    private static List<ItemStack> stacks(ItemStack sample, long n) {
        List<ItemStack> out = new ArrayList<>();
        int max = Math.max(1, sample.getMaxStackSize());
        long left = n;
        while (left > 0) {
            int k = (int) Math.min(max, left);
            ItemStack s = sample.clone();
            s.setAmount(k);
            out.add(s);
            left -= k;
        }
        return out;
    }

    /**
     * 資料庫已扣好之後，在玩家的執行緒上給物品；玩家已下線、換了世界群組或物品產生不了時把 cost 退回倉庫。
     */
    private void deliver(Player p, String grp, Map<String, Long> cost, java.util.function.Supplier<List<ItemStack>> items,
                         String refundReason, java.util.function.Consumer<List<ItemStack>> done, Runnable after) {
        UUID id = p.getUniqueId();
        boolean scheduled = p.getScheduler().run(plugin, t -> {
            List<ItemStack> list = null;
            try {
                if (p.isOnline() && grp.equals(groupOf(p))) {
                    list = items.get();
                }
            } catch (RuntimeException ex) {
                log.warning("產生物品失敗（" + p.getName() + "）：" + ex);
            }
            if (list == null || list.isEmpty()) {
                refund(id, grp, cost, refundReason);
                p.sendMessage(Component.text("物品給不出去（換了世界或物品產生不了），素材已退回倉庫", NamedTextColor.RED));
            } else {
                give(p, list);
                done.accept(list);
            }
            if (after != null) {
                after.run();
            }
        }, () -> refund(id, grp, cost, refundReason)) != null;
        if (!scheduled) {
            refund(id, grp, cost, refundReason);
        }
    }

    private void refund(UUID id, String grp, Map<String, Long> cost, String reason) {
        seq.submit(id, () -> repo.add(id, grp, cost, reason)).whenComplete((totals, err) -> {
            if (err != null) {
                log.severe("素材退回失敗，請手動補給 " + id + "（群組 " + grp + "）：" + cost + "；" + err);
            } else {
                updateCache(id, grp, totals);
                log.info("素材已退回 " + id + "（群組 " + grp + "）：" + cost);
            }
        });
    }

    /** 給物品，背包放不下的掉在腳邊（在玩家的執行緒上）。 */
    private static void give(Player p, List<ItemStack> items) {
        for (ItemStack it : items) {
            p.getInventory().addItem(it).values()
                    .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
        }
    }

    // ------------------------------------------------------------------ 兌換

    /** 兌換結果的樣子（選單圖示用）。 */
    public Optional<ItemStack> resultSample(ExchangeSettings.Recipe r) {
        try {
            return results.create(r.result(), 1).filter(l -> !l.isEmpty()).map(l -> l.get(0));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /** 兌換項目的名稱（設定的 name，不然用換到的物品名稱）。 */
    public String resultName(ExchangeSettings.Recipe r) {
        if (!r.name().isBlank()) {
            return r.name();
        }
        return resultSample(r).map(it -> {
            org.bukkit.inventory.meta.ItemMeta m = it.getItemMeta();
            Component c = m != null && m.hasDisplayName() && m.displayName() != null ? m.displayName()
                    : Component.translatable(it.getType().translationKey());
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c)
                    .replaceAll("[&§][0-9a-fk-orA-FK-ORxX]", "");
        }).orElse(r.result().key());
    }

    /** 兌換不行的原因；可以兌換時 empty。 */
    public Optional<String> blocked(Player p, ExchangeSettings.Recipe r) {
        if (!usable(p)) {
            return Optional.of("只在 RPG 世界能兌換");
        }
        if (!r.permission().isBlank() && !p.hasPermission(r.permission())) {
            return Optional.of("沒有兌換這個的權限");
        }
        int level = levelOf.apply(p.getUniqueId());
        if (level < r.level()) {
            return Optional.of("需要 " + r.level() + " 級（你現在 " + level + " 級）");
        }
        return Optional.empty();
    }

    /** 兌換 times 次（在玩家的執行緒上呼叫）。 */
    public void exchange(Player p, ExchangeSettings.Recipe r, int times, Runnable after) {
        Optional<String> no = blocked(p, r);
        if (no.isPresent()) {
            p.sendMessage(Component.text(no.get(), NamedTextColor.RED));
            return;
        }
        Map<String, Long> stock = cached(p).orElse(Map.of());
        int n = r.affordable(stock, Math.max(1, times));
        if (n <= 0) {
            p.sendMessage(Component.text("素材不夠", NamedTextColor.RED));
            return;
        }
        // 先確認結果產生得出來，再扣素材
        if (results.create(r.result(), r.amount()).isEmpty()) {
            p.sendMessage(Component.text("這個兌換的物品現在產生不了，請通知管理員", NamedTextColor.RED));
            log.warning("兌換 " + r.id() + " 的結果 " + r.result() + " 產生不了");
            return;
        }
        Map<String, Long> cost = new LinkedHashMap<>();
        r.cost().forEach((k, v) -> cost.put(k, v * n));
        UUID id = p.getUniqueId();
        String grp = groupOf(p);
        seq.submit(id, () -> repo.take(id, grp, cost, "exchange:" + r.id())).whenComplete((res, err) -> {
            if (err != null || res.isEmpty()) {
                if (err != null) {
                    log.warning("兌換失敗（" + p.getName() + "，" + r.id() + "）：" + err);
                }
                onPlayer(p, () -> {
                    p.sendMessage(Component.text(err != null ? "兌換失敗，請稍後再試" : "素材不夠", NamedTextColor.RED));
                    load(p).whenComplete((m, e) -> {
                        if (after != null) {
                            onPlayer(p, after);
                        }
                    });
                });
                return;
            }
            updateCache(id, grp, res.get());
            deliver(p, grp, cost, () -> {
                List<ItemStack> all = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    Optional<List<ItemStack>> made = results.create(r.result(), r.amount());
                    if (made.isEmpty()) {
                        return null;
                    }
                    all.addAll(made.get());
                }
                return all;
            }, "exchange-refund:" + r.id(), items -> {
                p.sendMessage(Component.text("兌換成功：" + resultName(r)
                        + (n > 1 ? " ×" + n + " 次" : ""), NamedTextColor.GREEN));
                log.info(p.getName() + " 兌換 " + r.id() + " ×" + n + "（群組 " + grp + "）");
            }, after);
        });
    }

    // ------------------------------------------------------------------ 管理員

    /** 管理員給素材（任何執行緒）。 */
    public CompletableFuture<Map<String, Long>> adminGive(UUID id, String grp, String key, long n, String by) {
        return seq.submit(id, () -> repo.add(id, grp, Map.of(key, n), "admin-give:" + by))
                .thenApply(t -> {
                    updateCache(id, grp, t);
                    return t;
                });
    }

    /** 管理員扣素材（不夠時 empty，任何執行緒）。 */
    public CompletableFuture<Optional<Map<String, Long>>> adminTake(UUID id, String grp, String key, long n, String by) {
        return seq.submit(id, () -> repo.take(id, grp, Map.of(key, n), "admin-take:" + by))
                .thenApply(t -> {
                    t.ifPresent(m -> updateCache(id, grp, m));
                    return t;
                });
    }

    /** 管理員查看（任何執行緒）。 */
    public CompletableFuture<Map<String, Long>> adminLoad(UUID id, String grp) {
        return seq.submit(id, () -> repo.load(id, grp));
    }
}
