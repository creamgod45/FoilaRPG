package dev.foila.rpg.core.gear;

import dev.foila.rpg.core.StatModifier;

import java.util.Set;

/**
 * 隨機詞綴的定義：抽到時在 [min, max] 之間取值（依 step 取整）。
 *
 * @param id     詞綴 id
 * @param name   顯示名稱（例如「鋒利」）
 * @param stat   屬性鍵（基礎屬性或衍生數值）
 * @param op     add 或 scalar
 * @param min    最小值
 * @param max    最大值
 * @param step   取值的最小單位（例如 1、0.01）
 * @param slots  可以出現在哪些部位
 * @param weight 抽選權重
 */
public record AffixDef(String id, String name, String stat, StatModifier.Operation op, double min, double max,
                       double step, Set<GearSlot> slots, int weight) {
    public AffixDef {
        new StatModifier(stat, op, 0); // 驗證屬性名稱
        if (!(max >= min) || !(step > 0) || weight < 0) {
            throw new IllegalArgumentException("詞綴 " + id + " 需 min ≤ max、step > 0、weight ≥ 0");
        }
        slots = Set.copyOf(slots);
        if (slots.isEmpty()) {
            throw new IllegalArgumentException("詞綴 " + id + " 至少要能出現在一個部位");
        }
    }

    /** 由 0 到 1 的隨機數取值。 */
    public double roll(double r) {
        double steps = Math.floor((max - min) / step + 1e-9);
        double v = min + Math.floor(r * (steps + 1)) * step;
        return Math.min(max, Math.round(v / step) * step);
    }
}
