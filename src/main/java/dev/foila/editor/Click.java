package dev.foila.editor;

import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;

/** 一次按鈕點擊。{@link #reopen()} 重畫目前的選單（例如數值改了之後）。 */
public record Click(Player player, ClickType type, Menu menu, Editors editors) {

    public boolean right() {
        return type.isRightClick();
    }

    public boolean shift() {
        return type.isShiftClick();
    }

    public void reopen() {
        editors.open(player, menu);
    }
}
