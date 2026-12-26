package dev.foila.rpg.notify;

import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.service.ProfileService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

/**
 * 升級、拿經驗、職業改變、點數、管理員調整的通知文字。每一種都經過 {@link Notifier}（系統與個人開關）。
 */
public final class ProgressNotifier implements ProfileService.ProgressNotices {

    private final Notifier notifier;

    public ProgressNotifier(Notifier notifier) {
        this.notifier = notifier;
    }

    public Notifier notifier() {
        return notifier;
    }

    @Override
    public void xpGained(Player p, String group, long base, long given, double multiplier) {
        String text = "+" + given + " 經驗";
        if (multiplier > 1.0001) {
            text += "（加成 x" + fmt(multiplier) + "）";
        }
        notifier.actionBar(p, NotifyType.XP_GAIN, Component.text(text, NamedTextColor.AQUA));
    }

    @Override
    public void levelUp(Player p, String group, int from, int to, int skillPoints, int attributePoints) {
        Component chat = Component.text("升級！等級 " + from + " → " + to, NamedTextColor.GOLD)
                .append(Component.text(pointsText(skillPoints, attributePoints), NamedTextColor.YELLOW));
        notifier.big(p, NotifyType.LEVEL_UP,
                Component.text("升級！", NamedTextColor.GOLD),
                Component.text("等級 " + to, NamedTextColor.YELLOW),
                chat, Sound.ENTITY_PLAYER_LEVELUP);
    }

    @Override
    public void classChanged(Player p, String message) {
        notifier.big(p, NotifyType.CLASS,
                Component.text(message, NamedTextColor.GOLD),
                Component.empty(),
                Component.text(message, NamedTextColor.GOLD),
                Sound.UI_TOAST_CHALLENGE_COMPLETE);
    }

    /** 重設職業。 */
    public void classReset(Player p, String message) {
        notifier.chat(p, NotifyType.CLASS, Component.text(message, NamedTextColor.GOLD));
    }

    /** 經驗加成開始或結束。 */
    public void boost(Player p, String message) {
        notifier.chat(p, NotifyType.XP_BOOST, Component.text(message, NamedTextColor.LIGHT_PURPLE));
    }

    /**
     * 管理員或插件指令改了資料之後：升級另外送升級通知，點數變多送點數通知，最後送管理員調整通知。
     * {@code adminMessage} 為 null 時不送管理員調整通知（例如 /foilaxp give 已經有經驗通知）。
     */
    public void changed(Player p, String group, PlayerProfile.Snapshot before, PlayerProfile.Snapshot after,
                        String adminMessage) {
        int sp = after.skillPoints() - before.skillPoints();
        int ap = after.attributePoints() - before.attributePoints();
        if (after.level() > before.level()) {
            levelUp(p, group, before.level(), after.level(), Math.max(0, sp), Math.max(0, ap));
        } else if (sp > 0 || ap > 0) {
            notifier.chat(p, NotifyType.POINTS, Component.text("你拿到了" + pointsText(Math.max(0, sp),
                    Math.max(0, ap)).replaceFirst("^，", " "), NamedTextColor.YELLOW));
        }
        if (adminMessage != null) {
            notifier.chat(p, NotifyType.ADMIN,
                    Component.text("管理員調整了你的資料（" + group + "）：" + adminMessage, NamedTextColor.GOLD));
        }
    }

    static String pointsText(int skillPoints, int attributePoints) {
        StringBuilder sb = new StringBuilder();
        if (skillPoints > 0) {
            sb.append("，技能點 +").append(skillPoints);
        }
        if (attributePoints > 0) {
            sb.append("，屬性點 +").append(attributePoints);
        }
        return sb.toString();
    }

    static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.format(java.util.Locale.ROOT, "%.2f", d)
                .replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
