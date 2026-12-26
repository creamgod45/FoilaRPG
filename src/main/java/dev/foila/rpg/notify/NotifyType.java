package dev.foila.rpg.notify;

import java.util.Locale;
import java.util.Optional;

/** 通知種類。每一種都可以由管理員全服關閉（系統），也可以由玩家自己關閉（個人）。 */
public enum NotifyType {
    /** 升級（畫面中央標題、音效、聊天訊息寫出拿到幾點）。 */
    LEVEL_UP("level-up", "升級"),
    /** 拿到技能點、屬性點（升級以外：管理員給、重設退回）。 */
    POINTS("points", "點數"),
    /** 選職業、轉職、重設職業。 */
    CLASS("class", "職業與轉職"),
    /** 打怪等得到經驗（動作列，會顯示加成倍率）。 */
    XP_GAIN("xp-gain", "獲得經驗"),
    /** 經驗加成開始、結束。 */
    XP_BOOST("xp-boost", "經驗加成"),
    /** 補魔力、補血（動作列）。 */
    RESTORE("restore", "補魔力與補血"),
    /** 管理員調整了你的資料。 */
    ADMIN("admin", "管理員調整");

    private final String id;
    private final String displayName;

    NotifyType(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public static Optional<NotifyType> parse(String raw) {
        String s = raw.toLowerCase(Locale.ROOT).replace('_', '-');
        for (NotifyType t : values()) {
            if (t.id.equals(s)) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }
}
