package dev.foila.editor;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

/** 一致的配色、音效與訊息格式。 */
public final class Theme {

    public static final TextColor TITLE = NamedTextColor.DARK_AQUA;
    public static final TextColor NAME = NamedTextColor.AQUA;
    public static final TextColor TEXT = NamedTextColor.GRAY;
    public static final TextColor OK = NamedTextColor.GREEN;
    public static final TextColor WARN = NamedTextColor.YELLOW;
    public static final TextColor ERROR = NamedTextColor.RED;

    private Theme() {
    }

    public static Component plain(String text, TextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public static void info(Player p, String text) {
        p.sendMessage(Component.text("［編輯器］", TITLE).append(Component.text(text, TEXT)));
    }

    public static void ok(Player p, String text) {
        p.sendMessage(Component.text("［編輯器］", TITLE).append(Component.text(text, OK)));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.4f);
    }

    public static void error(Player p, String text) {
        p.sendMessage(Component.text("［編輯器］", TITLE).append(Component.text(text, ERROR)));
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.6f, 0.7f);
    }

    public static void click(Player p) {
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.0f);
    }
}
