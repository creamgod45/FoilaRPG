package dev.foila.editor;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 一個 GUI 選單。按鈕的圖示每次開啟時重新取（Supplier），所以數值改了重開就會更新。
 * 玩家不能把物品放進或拿出選單；點擊只會觸發按鈕。
 *
 * <p>分頁：{@link Builder#paged} 把一串項目排在上面幾列，最下面一列放上一頁、下一頁與返回。
 */
public final class Menu {

    /** 按鈕。 */
    public record Button(Supplier<ItemStack> icon, Consumer<Click> onClick) {
    }

    private final String title;
    private final int rows;
    private final Map<Integer, Button> buttons;
    private final Menu parent;
    private final boolean fill;
    private final java.util.function.BiConsumer<Click, Integer> inventoryClick;

    private Menu(String title, int rows, Map<Integer, Button> buttons, Menu parent, boolean fill,
                 java.util.function.BiConsumer<Click, Integer> inventoryClick) {
        this.title = title;
        this.rows = rows;
        this.buttons = Map.copyOf(buttons);
        this.parent = parent;
        this.fill = fill;
        this.inventoryClick = inventoryClick;
    }

    public static Builder builder(String title, int rows) {
        return new Builder(title, rows);
    }

    public String title() {
        return title;
    }

    public Menu parent() {
        return parent;
    }

    Button button(int slot) {
        return buttons.get(slot);
    }

    /** 選單開著時點自己背包的處理（沒有設定時是 null）；第二個參數是玩家背包的格子編號。 */
    java.util.function.BiConsumer<Click, Integer> inventoryClick() {
        return inventoryClick;
    }

    /** 建立這次開啟用的 Inventory（在玩家的執行緒上呼叫）。 */
    Inventory render() {
        Holder holder = new Holder(this);
        Inventory inv = Bukkit.createInventory(holder, rows * 9, Component.text(title, Theme.TITLE));
        holder.inventory = inv;
        if (fill) {
            ItemStack f = Icons.filler();
            for (int i = 0; i < rows * 9; i++) {
                inv.setItem(i, f);
            }
        }
        buttons.forEach((slot, b) -> inv.setItem(slot, b.icon().get()));
        return inv;
    }

    /** 選單的 InventoryHolder（函式庫用它認出自己的選單）。 */
    public static final class Holder implements InventoryHolder {
        private final Menu menu;
        private Inventory inventory;

        Holder(Menu menu) {
            this.menu = menu;
        }

        public Menu menu() {
            return menu;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static final class Builder {
        private final String title;
        private final int rows;
        private final Map<Integer, Button> buttons = new HashMap<>();
        private Menu parent;
        private boolean fill = true;
        private java.util.function.BiConsumer<Click, Integer> inventoryClick;

        Builder(String title, int rows) {
            if (rows < 1 || rows > 6) {
                throw new IllegalArgumentException("選單列數必須是 1 到 6");
            }
            this.title = title;
            this.rows = rows;
        }

        public Builder button(int slot, ItemStack icon, Consumer<Click> onClick) {
            return button(slot, () -> icon, onClick);
        }

        public Builder button(int slot, Supplier<ItemStack> icon, Consumer<Click> onClick) {
            if (slot < 0 || slot >= rows * 9) {
                throw new IllegalArgumentException("格子 " + slot + " 超出選單範圍");
            }
            buttons.put(slot, new Button(icon, onClick == null ? c -> { } : onClick));
            return this;
        }

        /** 沒有按鈕的格子不要填灰色玻璃。 */
        public Builder noFill() {
            this.fill = false;
            return this;
        }

        /**
         * 選單開著時點玩家自己背包的格子：呼叫 handler（格子編號是 {@code PlayerInventory} 的編號）。
         * 點擊本身照樣取消，物品不會被拿起來；要搬動物品由 handler 自己處理（在玩家的執行緒上）。
         */
        public Builder onInventoryClick(java.util.function.BiConsumer<Click, Integer> handler) {
            this.inventoryClick = handler;
            return this;
        }

        /** 上一層選單：最下面一列左邊放「返回」。 */
        public Builder parent(Menu parent) {
            this.parent = parent;
            return this;
        }

        /**
         * 分頁：把 items 依序排在前 rows-1 列，回傳第 page 頁（0 起算）的選單；超出的頁數自動夾住。
         * 換頁按鈕會呼叫 {@code pageMenu.apply(新頁碼)} 產生新的選單。
         */
        public <T> Builder paged(List<T> items, int page, Function<T, ItemStack> icon, java.util.function.BiConsumer<T, Click> onClick,
                                 Function<Integer, Menu> pageMenu) {
            int perPage = (rows - 1) * 9;
            int pages = Math.max(1, (items.size() + perPage - 1) / perPage);
            int p = Math.max(0, Math.min(page, pages - 1));
            for (int i = 0; i < perPage && p * perPage + i < items.size(); i++) {
                T item = items.get(p * perPage + i);
                button(i, () -> icon.apply(item), c -> onClick.accept(item, c));
            }
            int bottom = (rows - 1) * 9;
            if (p > 0) {
                button(bottom + 3, Icons.prev(), c -> c.editors().open(c.player(), pageMenu.apply(p - 1)));
            }
            if (p < pages - 1) {
                button(bottom + 5, Icons.next(), c -> c.editors().open(c.player(), pageMenu.apply(p + 1)));
            }
            button(bottom + 4, Icons.of(org.bukkit.Material.PAPER, "第 " + (p + 1) + " / " + pages + " 頁"), c -> { });
            return this;
        }

        public Menu build() {
            int bottom = (rows - 1) * 9;
            if (parent != null && !buttons.containsKey(bottom)) {
                Menu up = parent;
                buttons.put(bottom, new Button(Icons::back, c -> c.editors().open(c.player(), up)));
            }
            if (!buttons.containsKey(bottom + 8)) {
                buttons.put(bottom + 8, new Button(Icons::close, c -> c.player().closeInventory()));
            }
            return new Menu(title, rows, buttons, parent, fill, inventoryClick);
        }
    }
}
