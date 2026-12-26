package dev.foila.rpg.notify;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.time.Duration;

/**
 * 送通知：先看系統與個人開關，再排到玩家自己的執行緒送出（任何執行緒都可呼叫）。
 */
public final class Notifier {

    private final Plugin plugin;
    private final NotifyPrefs prefs;

    public Notifier(Plugin plugin, NotifyPrefs prefs) {
        this.plugin = plugin;
        this.prefs = prefs;
    }

    public NotifyPrefs prefs() {
        return prefs;
    }

    public boolean enabled(Player p, NotifyType type) {
        return prefs.enabled(p.getUniqueId(), type);
    }

    public void chat(Player p, NotifyType type, Component msg) {
        if (enabled(p, type)) {
            p.getScheduler().run(plugin, t -> p.sendMessage(msg), null);
        }
    }

    public void actionBar(Player p, NotifyType type, Component msg) {
        if (enabled(p, type)) {
            p.getScheduler().run(plugin, t -> p.sendActionBar(msg), null);
        }
    }

    /** 畫面中央標題＋音效＋聊天訊息（升級、轉職用）。 */
    public void big(Player p, NotifyType type, Component title, Component subtitle, Component chat, Sound sound) {
        if (!enabled(p, type)) {
            return;
        }
        p.getScheduler().run(plugin, t -> {
            p.showTitle(Title.title(title, subtitle,
                    Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2200), Duration.ofMillis(600))));
            if (sound != null) {
                p.playSound(p.getLocation(), sound, 1f, 1f);
            }
            if (chat != null) {
                p.sendMessage(chat);
            }
        }, null);
    }
}
