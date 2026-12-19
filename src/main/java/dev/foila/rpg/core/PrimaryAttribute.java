package dev.foila.rpg.core;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * 六大基礎屬性（定案）。衍生數值由這些值依設定檔公式推算。
 *
 * <ul>
 *   <li>STR 力量：近戰物攻、負重、裝備門檻</li>
 *   <li>VIT 體力：最大 HP、物防、生命恢復、韌性</li>
 *   <li>AGI 敏捷：攻速、移動速度、迴避</li>
 *   <li>DEX 靈巧：命中、遠程傷害、製作成功率</li>
 *   <li>INT 智力：魔攻、最大 MP、技能效果、魔防</li>
 *   <li>LUK 幸運：暴擊率、暴擊傷害、掉寶率</li>
 * </ul>
 */
public enum PrimaryAttribute {
    STR("力量"),
    VIT("體力"),
    AGI("敏捷"),
    DEX("靈巧"),
    INT("智力"),
    LUK("幸運");

    private final String displayName;

    PrimaryAttribute(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    /** 設定檔與指令使用的鍵，即列舉名稱的小寫（str、vit…）。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<PrimaryAttribute> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String k = raw.trim();
        return Arrays.stream(values()).filter(a -> a.name().equalsIgnoreCase(k)).findFirst();
    }
}
