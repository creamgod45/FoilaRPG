package dev.foila.rpg.material;

import dev.foila.editor.Click;
import dev.foila.editor.Editors;
import dev.foila.editor.Icons;
import dev.foila.editor.Menu;
import dev.foila.editor.Theme;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static dev.foila.rpg.material.MaterialRegistry.plain;

/**
 * 素材倉庫的選單：
 * <ul>
 *   <li>素材倉庫（/foilamat）：存了的素材，依分類篩選；左鍵取 1 個、右鍵取 1 組、Shift+左鍵取背包放得下的全部。</li>
 *   <li>快速收納（/foilamat quick）：點背包裡的素材就收進倉庫，也可以一鍵全部收納。</li>
 *   <li>兌換（/foilamat exchange）：用倉庫裡的素材換 exchange.yml 列的物品（MythicMobs 武器等）。</li>
 * </ul>
 * 這三個選單和角色主選單開著時，點自己背包的素材都會直接收進倉庫（materials.yml 的 click-deposit）。
 */
public final class MaterialMenu {

    private static final String ALL = "";

    private final Editors editors;
    private final MaterialService service;
    private volatile Function<Player, Menu> parent = p -> null;

    public MaterialMenu(Editors editors, MaterialService service) {
        this.editors = editors;
        this.service = service;
    }

    /** 上一層（角色主選單）。 */
    public void setParent(Function<Player, Menu> parent) {
        this.parent = parent == null ? p -> null : parent;
    }

    private MaterialRegistry registry() {
        return service.registry();
    }

    private boolean check(Player p) {
        if (!service.registry().settings().enabled()) {
            Theme.error(p, "素材倉庫沒有啟用");
            return false;
        }
        if (!service.usable(p)) {
            Theme.error(p, "素材倉庫只在 RPG 世界能用");
            return false;
        }
        return true;
    }

    /** 先讀好存量再開（任何執行緒）。 */
    private void withStock(Player p, Runnable open) {
        service.load(p).whenComplete((m, err) -> p.getScheduler().run(editors.plugin(), t -> {
            if (err != null) {
                Theme.error(p, "素材倉庫讀取失敗，請稍後再試");
                editors.plugin().getLogger().warning("素材倉庫讀取失敗（" + p.getName() + "）：" + err);
                return;
            }
            open.run();
        }, null));
    }

    /** 選單開著時點自己背包：收進倉庫，然後重開 reopen。 */
    private void clickDeposit(Click c, int slot, Function<Player, Menu> reopen) {
        if (!registry().settings().clickDeposit()) {
            return;
        }
        Player p = c.player();
        service.depositSlot(p, slot, () -> editors.open(p, reopen.apply(p)));
    }

    /** 給其他選單（角色主選單）用：開著時點背包的素材就收進倉庫；這裡不能用時什麼都不做。 */
    public void inventoryClick(Click c, int slot) {
        Player p = c.player();
        if (!registry().settings().clickDeposit() || !service.usable(p)) {
            return;
        }
        ItemStack it = p.getInventory().getItem(slot);
        if (it == null || registry().match(it).isEmpty()) {
            return;
        }
        service.depositSlot(p, slot, c::reopen);
    }

    // ------------------------------------------------------------------ 素材倉庫

    public void openStorage(Player p) {
        if (check(p)) {
            withStock(p, () -> editors.open(p, storage(p, ALL, 0)));
        }
    }

    private Menu storage(Player p, String category, int page) {
        Map<String, Long> stock = service.cached(p).orElse(Map.of());
        List<String> keys = new ArrayList<>();
        List<String> catOrder = new ArrayList<>(registry().settings().categories().keySet());
        for (Map.Entry<String, Long> e : stock.entrySet()) {
            if (e.getValue() > 0 && (category.equals(ALL) || registry().categoryOf(e.getKey()).equals(category))) {
                keys.add(e.getKey());
            }
        }
        List<String> itemOrder = new ArrayList<>(registry().settings().items().keySet());
        keys.sort(Comparator.comparingInt((String k) -> {
            int i = catOrder.indexOf(registry().categoryOf(k));
            return i < 0 ? Integer.MAX_VALUE : i;
        }).thenComparingInt(k -> {
            int i = itemOrder.indexOf(k);
            return i < 0 ? Integer.MAX_VALUE : i;
        }).thenComparing(Comparator.naturalOrder()));
        long kinds = stock.values().stream().filter(v -> v > 0).count();
        long total = stock.values().stream().mapToLong(Long::longValue).sum();
        String title = "素材倉庫" + (category.equals(ALL) ? "" : "・" + registry().settings().category(category).name());
        Menu.Builder b = Menu.builder(title, 6).parent(parent.apply(p));
        b.paged(keys, page, k -> storageIcon(k, stock.getOrDefault(k, 0L)),
                (k, c) -> takeClick(c, k, category, page),
                pg -> storage(p, category, pg));
        b.button(46, () -> categoryIcon(category, stock), c -> {
            String next = nextCategory(category, stock, c.right());
            editors.open(c.player(), storage(c.player(), next, 0));
        });
        b.button(47, () -> Icons.of(Material.HOPPER, "全部收納", Theme.NAME,
                        List.of("把背包裡所有倉庫收的素材都存進來", "也可以直接點背包裡的素材，一次收一疊")),
                c -> service.depositAll(c.player(), () -> editors.open(c.player(), storage(c.player(), category, page))));
        if (service.exchange().enabled()) {
            b.button(51, () -> Icons.of(Material.ANVIL, "兌換", Theme.NAME, List.of("用倉庫的素材換武器與道具")),
                    c -> openExchange(c.player()));
        }
        b.button(52, () -> Icons.of(Material.BOOK, "倉庫說明", Theme.NAME, List.of(
                "免費使用，每種素材只記數量，不佔格子",
                "目前 " + kinds + " 種、共 " + total + " 個",
                "左鍵：取出 1 個　右鍵：取出 1 組",
                "Shift+左鍵：取出背包放得下的全部",
                "點背包裡的素材：整疊收進來")), c -> { });
        b.onInventoryClick((c, slot) -> clickDeposit(c, slot, pl -> storage(pl, category, page)));
        return b.build();
    }

    private ItemStack storageIcon(String key, long n) {
        String cat = registry().settings().category(registry().categoryOf(key)).name();
        return registry().icon(key, List.of(
                plain("倉庫裡有 " + n + " 個", NamedTextColor.GREEN),
                plain("分類：" + cat, NamedTextColor.GRAY),
                plain("左鍵取 1 個・右鍵取 1 組・Shift+左鍵取到背包滿", NamedTextColor.YELLOW)));
    }

    private void takeClick(Click c, String key, String category, int page) {
        Player p = c.player();
        long n = c.shift() ? Long.MAX_VALUE : c.right() ? registry().maxStack(key) : 1;
        service.withdraw(p, key, n, () -> editors.open(p, storage(p, category, page)));
    }

    private ItemStack categoryIcon(String current, Map<String, Long> stock) {
        List<String> lore = new ArrayList<>();
        lore.add("左鍵下一類・右鍵上一類");
        lore.add((current.equals(ALL) ? "▶ " : "　") + "全部");
        for (MaterialSettings.Category cat : registry().settings().categories().values()) {
            long n = stock.entrySet().stream().filter(e -> e.getValue() > 0
                    && registry().categoryOf(e.getKey()).equals(cat.id())).count();
            if (n > 0) {
                lore.add((cat.id().equals(current) ? "▶ " : "　") + cat.name() + "（" + n + " 種）");
            }
        }
        Material m = current.equals(ALL) ? Material.CHEST
                : Optional.ofNullable(Material.matchMaterial(registry().settings().category(current).icon()))
                .orElse(Material.CHEST);
        return Icons.of(m, "分類：" + (current.equals(ALL) ? "全部" : registry().settings().category(current).name()),
                Theme.NAME, lore);
    }

    private String nextCategory(String current, Map<String, Long> stock, boolean back) {
        List<String> cats = new ArrayList<>();
        cats.add(ALL);
        for (String id : registry().settings().categories().keySet()) {
            boolean any = stock.entrySet().stream().anyMatch(e -> e.getValue() > 0
                    && registry().categoryOf(e.getKey()).equals(id));
            if (any) {
                cats.add(id);
            }
        }
        int i = Math.max(0, cats.indexOf(current));
        int n = cats.size();
        return cats.get(((back ? i - 1 : i + 1) % n + n) % n);
    }

    // ------------------------------------------------------------------ 快速收納

    public void openQuick(Player p) {
        if (check(p)) {
            withStock(p, () -> editors.open(p, quick(p)));
        }
    }

    private Menu quick(Player p) {
        Map<String, Long> stock = service.cached(p).orElse(Map.of());
        long inBag = 0;
        int kinds = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 36; i++) {
            ItemStack it = p.getInventory().getItem(i);
            if (it == null || it.getType().isAir()) {
                continue;
            }
            Optional<String> k = registry().match(it);
            if (k.isPresent()) {
                inBag += it.getAmount();
                if (seen.add(k.get())) {
                    kinds++;
                }
            }
        }
        long total = stock.values().stream().mapToLong(Long::longValue).sum();
        Menu.Builder b = Menu.builder("快速收納素材", 3).parent(parent.apply(p));
        b.button(4, Icons.of(Material.BUNDLE, "點背包裡的素材就收進倉庫", Theme.NAME, List.of(
                "下面你自己的背包：點一下素材，整疊收進倉庫",
                "背包裡可以收的素材：" + kinds + " 種、" + inBag + " 個",
                "倉庫目前共 " + total + " 個")), c -> { });
        b.button(11, Icons.of(Material.HOPPER, "全部收納", Theme.NAME,
                        List.of(inBag > 0 ? "把這 " + inBag + " 個素材全部收進倉庫" : "背包裡沒有可以收的素材")),
                c -> service.depositAll(c.player(), () -> editors.open(c.player(), quick(c.player()))));
        b.button(13, Icons.of(Material.CHEST, "打開素材倉庫", Theme.NAME, List.of("查看、取出素材")),
                c -> openStorage(c.player()));
        if (service.exchange().enabled()) {
            b.button(15, Icons.of(Material.ANVIL, "兌換", Theme.NAME, List.of("用倉庫的素材換武器與道具")),
                    c -> openExchange(c.player()));
        }
        b.onInventoryClick((c, slot) -> clickDeposit(c, slot, this::quick));
        return b.build();
    }

    // ------------------------------------------------------------------ 兌換

    public void openExchange(Player p) {
        if (!service.exchange().enabled()) {
            Theme.error(p, "兌換沒有啟用");
            return;
        }
        if (check(p)) {
            boolean cats = !service.exchange().categories().isEmpty();
            withStock(p, () -> editors.open(p, cats ? exchangeCategories(p, 0) : exchange(p, "", 0)));
        }
    }

    private List<ExchangeSettings.Recipe> visible(Player p, String category) {
        return service.exchange().in(category).stream()
                .filter(r -> r.permission().isBlank() || p.hasPermission(r.permission())).toList();
    }

    /** 兌換分類：每個分類一格，顯示有幾項、現在素材夠換幾項。 */
    private Menu exchangeCategories(Player p, int page) {
        Map<String, Long> stock = service.cached(p).orElse(Map.of());
        List<ExchangeSettings.Category> cats = service.exchange().categories().values().stream()
                .filter(c -> !visible(p, c.id()).isEmpty()).toList();
        Menu.Builder b = Menu.builder("素材兌換・選分類", 6).parent(parent.apply(p));
        b.paged(cats, page, c -> {
            List<ExchangeSettings.Recipe> rs = visible(p, c.id());
            long ready = rs.stream().filter(r -> r.affordable(stock, 1) > 0).count();
            Material m = Optional.ofNullable(Material.matchMaterial(c.icon())).orElse(Material.CHEST);
            return Icons.of(m, c.name(), ready > 0 ? Theme.OK : Theme.NAME,
                    List.of(rs.size() + " 項", ready > 0 ? "素材夠換的：" + ready + " 項" : "素材還不夠換", "點一下查看"));
        }, (c, click) -> editors.open(click.player(), exchange(click.player(), c.id(), 0)),
                pg -> exchangeCategories(p, pg));
        b.button(47, () -> Icons.of(Material.HOPPER, "全部收納", Theme.NAME,
                        List.of("把背包裡所有倉庫收的素材都存進來")),
                c -> service.depositAll(c.player(), () -> editors.open(c.player(), exchangeCategories(c.player(), page))));
        b.button(51, () -> Icons.of(Material.CHEST, "素材倉庫", Theme.NAME, List.of("查看、取出素材")),
                c -> openStorage(c.player()));
        b.onInventoryClick((c, slot) -> clickDeposit(c, slot, pl -> exchangeCategories(pl, page)));
        return b.build();
    }

    private Menu exchange(Player p, String category, int page) {
        Map<String, Long> stock = service.cached(p).orElse(Map.of());
        List<ExchangeSettings.Recipe> list = visible(p, category);
        ExchangeSettings.Category cat = service.exchange().categories().get(category);
        Menu up = cat == null ? parent.apply(p) : exchangeCategories(p, 0);
        Menu.Builder b = Menu.builder(cat == null ? "素材兌換" : "素材兌換・" + cat.name(), 6).parent(up);
        b.paged(list, page, r -> recipeIcon(p, r, stock), (r, c) -> exchangeClick(c, r, category, page),
                pg -> exchange(p, category, pg));
        b.button(47, () -> Icons.of(Material.HOPPER, "全部收納", Theme.NAME,
                        List.of("把背包裡所有倉庫收的素材都存進來")),
                c -> service.depositAll(c.player(), () -> editors.open(c.player(), exchange(c.player(), category, page))));
        b.button(51, () -> Icons.of(Material.CHEST, "素材倉庫", Theme.NAME, List.of("查看、取出素材")),
                c -> openStorage(c.player()));
        b.onInventoryClick((c, slot) -> clickDeposit(c, slot, pl -> exchange(pl, category, page)));
        return b.build();
    }

    private ItemStack recipeIcon(Player p, ExchangeSettings.Recipe r, Map<String, Long> stock) {
        ItemStack it = service.resultSample(r).orElseGet(() -> new ItemStack(Material.BARRIER));
        it = it.clone();
        it.setAmount(Math.max(1, Math.min(r.amount(), it.getMaxStackSize())));
        ItemMeta meta = it.getItemMeta();
        if (!r.name().isBlank()) {
            meta.displayName(Component.text(r.name(), NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false));
        }
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
            lore.add(Component.empty());
        }
        for (String l : r.lore()) {
            lore.add(plain(l, NamedTextColor.GRAY));
        }
        lore.add(plain("需要素材（每次）：", NamedTextColor.WHITE));
        for (Map.Entry<String, Long> e : r.cost().entrySet()) {
            long have = stock.getOrDefault(e.getKey(), 0L);
            NamedTextColor col = have >= e.getValue() ? NamedTextColor.GREEN : NamedTextColor.RED;
            lore.add(Component.text("・", col).append(registry().displayName(e.getKey()).color(col))
                    .append(Component.text(" ×" + e.getValue() + "（倉庫有 " + have + "）", col))
                    .decoration(TextDecoration.ITALIC, false));
        }
        if (r.amount() > 1) {
            lore.add(plain("每次換到 " + r.amount() + " 個", NamedTextColor.GRAY));
        }
        Optional<String> no = service.blocked(p, r);
        int can = r.affordable(stock, r.maxBatch());
        if (no.isPresent()) {
            lore.add(plain(no.get(), NamedTextColor.RED));
        } else if (can <= 0) {
            lore.add(plain("素材不夠", NamedTextColor.RED));
        } else {
            lore.add(plain("左鍵：兌換 1 次", NamedTextColor.YELLOW));
            if (can > 1) {
                lore.add(plain("Shift+左鍵：兌換 " + can + " 次", NamedTextColor.YELLOW));
            }
        }
        meta.lore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        it.setItemMeta(meta);
        return it;
    }

    private void exchangeClick(Click c, ExchangeSettings.Recipe r, String category, int page) {
        Player p = c.player();
        Map<String, Long> stock = service.cached(p).orElse(Map.of());
        int times = c.shift() ? r.affordable(stock, r.maxBatch()) : 1;
        if (times <= 0) {
            times = 1; // 讓服務回報「素材不夠」
        }
        final int n = times;
        Runnable go = () -> service.exchange(p, r, n, () -> editors.open(p, exchange(p, category, page)));
        if (r.confirm()) {
            String name = service.resultName(r);
            editors.confirm(p, "兌換 " + name + (n > 1 ? " ×" + n + " 次" : "") + "？", go,
                    () -> editors.open(p, exchange(p, category, page)));
        } else {
            go.run();
        }
    }
}
