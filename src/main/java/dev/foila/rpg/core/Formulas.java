package dev.foila.rpg.core;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;

/**
 * 戰鬥數值公式（由 config.yml 的 attributes 區段載入，數值可自由調整）。
 *
 * <p>每個衍生數值：{@code clamp(base + Σ coefficient[a] × 基礎屬性[a], min, max)}。
 * 例如 HP＝base + VIT × 係數。所有衍生數值都必須有公式，缺少會在載入時報錯。
 */
public final class Formulas {

    /** 單一衍生數值的公式。 */
    public record Derived(
            DerivedStat stat,
            double base,
            Map<PrimaryAttribute, Double> coefficients,
            double min,
            double max
    ) {
        public Derived {
            Objects.requireNonNull(stat, "stat");
            coefficients = EnumCopy.copy(PrimaryAttribute.class, coefficients);
            if (min > max) {
                throw new IllegalArgumentException(stat.key() + " 的 min 不可大於 max");
            }
        }

        public double evaluate(Map<PrimaryAttribute, Double> primary) {
            double value = base;
            for (Map.Entry<PrimaryAttribute, Double> e : coefficients.entrySet()) {
                value += e.getValue() * primary.getOrDefault(e.getKey(), 0.0);
            }
            return Math.min(max, Math.max(min, value));
        }
    }

    /** 戰鬥結算的全域常數（命中與迴避的換算、非玩家單位的預設值）。 */
    public record CombatRules(
            double minHitChance,
            double maxHitChance,
            double mobAccuracy,
            double mobEvasion,
            double mobCritRate,
            double mobCritDamage,
            double aggroPerDamage
    ) {
        public CombatRules {
            if (minHitChance < 0 || maxHitChance > 1 || minHitChance > maxHitChance) {
                throw new IllegalArgumentException("命中機率範圍必須介於 0 與 1 之間，且 min <= max");
            }
        }
    }

    private final Map<DerivedStat, Derived> derived;
    private final int attributePointsPerLevel;
    private final CombatRules combat;

    public Formulas(Map<DerivedStat, Derived> derived, int attributePointsPerLevel, CombatRules combat) {
        for (DerivedStat d : DerivedStat.values()) {
            if (!derived.containsKey(d)) {
                throw new IllegalArgumentException("缺少衍生數值公式：" + d.key());
            }
        }
        this.derived = EnumCopy.copy(DerivedStat.class, derived);
        this.attributePointsPerLevel = attributePointsPerLevel;
        this.combat = combat;
    }

    public Derived get(DerivedStat stat) {
        return derived.get(stat);
    }

    public int attributePointsPerLevel() {
        return attributePointsPerLevel;
    }

    public CombatRules combat() {
        return combat;
    }

    /** 公式集合中所有項目都已宣告的集合（供檢查用）。 */
    public static EnumSet<DerivedStat> required() {
        return EnumSet.allOf(DerivedStat.class);
    }
}
