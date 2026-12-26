package dev.foila.rpg.notify;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 通知開關的指令文字：玩家自己的 {@code /foila notify}、管理員的 {@code /foilaadmin notify}。
 */
public final class NotifyCommands {

    private final NotifyPrefs prefs;

    public NotifyCommands(NotifyPrefs prefs) {
        this.prefs = prefs;
    }

    public NotifyPrefs prefs() {
        return prefs;
    }

    /** /foila notify [種類|all] [on|off]。 */
    public void personal(Player p, List<String> args) {
        if (args.isEmpty()) {
            StringBuilder sb = new StringBuilder("你的通知（/foila notify <種類|all> <on|off>）：");
            for (NotifyType t : NotifyType.values()) {
                sb.append("\n- ").append(t.id()).append("（").append(t.displayName()).append("）：")
                        .append(prefs.personalEnabled(p.getUniqueId(), t) ? "開" : "關");
                if (!prefs.systemEnabled(t)) {
                    sb.append("（伺服器已全部關閉）");
                }
            }
            p.sendMessage(Component.text(sb.toString(), NamedTextColor.YELLOW));
            return;
        }
        Optional<List<NotifyType>> types = types(args.get(0));
        Optional<Boolean> on = args.size() < 2 ? Optional.empty() : onOff(args.get(1));
        if (types.isEmpty() || on.isEmpty()) {
            p.sendMessage(Component.text("用法：/foila notify <" + NotifyConfig.ids() + "|all> <on|off>",
                    NamedTextColor.RED));
            return;
        }
        for (NotifyType t : types.get()) {
            prefs.setPersonal(p.getUniqueId(), t, on.get());
        }
        p.sendMessage(Component.text("已" + (on.get() ? "開啟" : "關閉") + "通知：" + names(types.get()),
                NamedTextColor.GREEN));
    }

    /** 切換一種個人通知（選單按鈕用），回傳切換後是否開著。 */
    public boolean togglePersonal(Player p, NotifyType t) {
        boolean next = !prefs.personalEnabled(p.getUniqueId(), t);
        prefs.setPersonal(p.getUniqueId(), t, next);
        return next;
    }

    /** /foilaadmin notify [list] | &lt;種類|all&gt; &lt;on|off|default&gt;。 */
    public void system(CommandSender s, List<String> args) {
        if (args.isEmpty() || args.get(0).equalsIgnoreCase("list")) {
            StringBuilder sb = new StringBuilder("全服通知（/foilaadmin notify <種類|all> <on|off|default>）：");
            for (NotifyType t : NotifyType.values()) {
                sb.append("\n- ").append(t.id()).append("（").append(t.displayName()).append("）：")
                        .append(prefs.systemEnabled(t) ? "開" : "關")
                        .append(prefs.systemOverride(t).isPresent() ? "（指令設定）"
                                : "（config.yml）");
            }
            s.sendMessage(Component.text(sb.toString(), NamedTextColor.YELLOW));
            return;
        }
        Optional<List<NotifyType>> types = types(args.get(0));
        String v = args.size() < 2 ? "" : args.get(1).toLowerCase(Locale.ROOT);
        if (types.isEmpty() || !(v.equals("default") || onOff(v).isPresent())) {
            s.sendMessage(Component.text("用法：/foilaadmin notify <" + NotifyConfig.ids() + "|all> <on|off|default>",
                    NamedTextColor.RED));
            return;
        }
        for (NotifyType t : types.get()) {
            if (v.equals("default")) {
                prefs.clearSystemOverride(t);
            } else {
                prefs.setSystem(t, onOff(v).get());
            }
        }
        s.sendMessage(Component.text((v.equals("default") ? "已改回 config.yml 的設定："
                : "全服已" + (onOff(v).get() ? "開啟" : "關閉") + "通知：") + names(types.get()), NamedTextColor.GREEN));
    }

    public static List<String> completions(int index, boolean admin) {
        List<String> out = new ArrayList<>();
        if (index == 0) {
            if (admin) {
                out.add("list");
            }
            out.add("all");
            for (NotifyType t : NotifyType.values()) {
                out.add(t.id());
            }
        } else if (index == 1) {
            out.addAll(admin ? List.of("on", "off", "default") : List.of("on", "off"));
        }
        return out;
    }

    static Optional<List<NotifyType>> types(String raw) {
        if (raw.equalsIgnoreCase("all")) {
            return Optional.of(List.of(NotifyType.values()));
        }
        return NotifyType.parse(raw).map(List::of);
    }

    static Optional<Boolean> onOff(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "on", "true", "開", "開啟" -> Optional.of(true);
            case "off", "false", "關", "關閉" -> Optional.of(false);
            default -> Optional.empty();
        };
    }

    private static String names(List<NotifyType> ts) {
        return ts.size() == NotifyType.values().length ? "全部"
                : String.join("、", ts.stream().map(NotifyType::displayName).toList());
    }
}
