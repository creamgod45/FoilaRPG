package dev.foila.rpg.core;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * 衍生數值（定案）。每一項都由設定檔公式算出，並在技能修飾中可被加成。
 *
 * <p>套用方式分兩類：
 * <ul>
 *   <li>映射到 Minecraft 原生屬性：HP、ATK、DEF、移動速度、攻速、攻擊距離、韌性（擊退抗性）。</li>
 *   <li>由插件自行結算：MP、SP、MATK、MDEF、暴擊、命中、迴避、增傷、減傷、遠程傷害、仇恨、冷卻縮減、負重、掉寶率。
 *       原生沒有對應數值，目前只計算並顯示，戰鬥結算在 {@code Combat} 中使用其中的命中、迴避、暴擊、增傷與減傷。</li>
 * </ul>
 */
public enum DerivedStat {
    HP("最大生命"),
    MP("最大魔力"),
    SP("耐力（衝刺與技能共用）"),
    ATK("近戰攻擊"),
    MATK("魔法攻擊"),
    DEF("物理防禦"),
    MDEF("魔法防禦"),
    CRIT_RATE("暴擊率"),
    CRIT_DAMAGE("暴擊傷害倍率"),
    ACCURACY("命中"),
    EVASION("迴避"),
    DAMAGE_BONUS("增傷%"),
    DAMAGE_REDUCTION("減傷%"),
    RANGED_BONUS("遠程傷害%"),
    AGGRO("仇恨倍率"),
    TOUGHNESS("韌性（抗擊退）"),
    COOLDOWN_REDUCTION("冷卻縮減"),
    MOVE_SPEED("移動速度"),
    ATTACK_SPEED("攻擊速度"),
    ATTACK_RANGE("攻擊距離"),
    CARRY_WEIGHT("負重上限"),
    DROP_RATE("掉寶率倍率");

    private final String displayName;

    DerivedStat(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    /** 設定檔與技能修飾使用的鍵，即列舉名稱的小寫（hp、crit_rate…）。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<DerivedStat> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String k = raw.trim();
        return Arrays.stream(values()).filter(d -> d.name().equalsIgnoreCase(k)).findFirst();
    }
}
