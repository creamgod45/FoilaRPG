package dev.foila.rpg.core;

import java.util.Locale;
import java.util.Optional;

/**
 * 屬性修飾（技能效果）。stat 可以是基礎屬性（str、vit…）或衍生數值（hp、crit_rate…）。
 * 基礎屬性的修飾會在推算衍生數值之前加入；衍生數值的修飾在推算之後套用。
 */
public record StatModifier(String stat, Operation operation, double amount) {

    public enum Operation {
        /** 加上固定值。 */
        ADD,
        /** 乘上 (1 + amount)，即 +amount 的百分比。 */
        SCALAR;

        public static Operation parse(String raw) {
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "add" -> ADD;
                case "scalar" -> SCALAR;
                default -> throw new IllegalArgumentException("未知的運算方式：" + raw + "（應為 add 或 scalar）");
            };
        }
    }

    public StatModifier {
        if (stat == null || (PrimaryAttribute.find(stat).isEmpty() && DerivedStat.find(stat).isEmpty())) {
            throw new IllegalArgumentException("未知的屬性：" + stat);
        }
        if (operation == null) {
            throw new IllegalArgumentException("operation 不可為空");
        }
    }

    public Optional<PrimaryAttribute> primary() {
        return PrimaryAttribute.find(stat);
    }

    public Optional<DerivedStat> derived() {
        return DerivedStat.find(stat);
    }
}
