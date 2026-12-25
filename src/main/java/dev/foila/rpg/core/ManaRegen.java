package dev.foila.rpg.core;

import java.util.Locale;
import java.util.Optional;

/**
 * 隨時間回復魔力的一次效果（純邏輯）：在 {@code seconds} 秒內一共回 {@code total} 點，依 {@link Curve} 分配到每一次觸發。
 * 每次呼叫 {@link #step} 給出「從上次到現在」該回的量；全部加起來剛好是 total（最後一次補齊誤差）。
 */
public final class ManaRegen {

    /** 回復曲線：時間比例 t（0～1）時累計回了總量的多少比例。 */
    public enum Curve {
        /** 平均回復。 */
        LINEAR("linear"),
        /** 先慢後快。 */
        EASE_IN("ease-in"),
        /** 先快後慢（喝下去馬上回一大口）。 */
        EASE_OUT("ease-out"),
        /** 慢、快、慢。 */
        EASE_IN_OUT("ease-in-out");

        private final String id;

        Curve(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public double cumulative(double t) {
            double x = Math.max(0, Math.min(1, t));
            return switch (this) {
                case LINEAR -> x;
                case EASE_IN -> x * x;
                case EASE_OUT -> 1 - (1 - x) * (1 - x);
                case EASE_IN_OUT -> x * x * (3 - 2 * x);
            };
        }

        public static Optional<Curve> parse(String raw) {
            String s = raw.toLowerCase(Locale.ROOT).replace('_', '-');
            for (Curve c : values()) {
                if (c.id.equals(s)) {
                    return Optional.of(c);
                }
            }
            return Optional.empty();
        }
    }

    private final double total;
    private final double seconds;
    private final Curve curve;
    private double given;

    public ManaRegen(double total, double seconds, Curve curve) {
        if (!(total > 0) || !(seconds > 0) || Double.isInfinite(total) || Double.isInfinite(seconds)) {
            throw new IllegalArgumentException("總量與秒數都要大於 0");
        }
        this.total = total;
        this.seconds = seconds;
        this.curve = curve == null ? Curve.LINEAR : curve;
    }

    public double total() {
        return total;
    }

    public double seconds() {
        return seconds;
    }

    public Curve curve() {
        return curve;
    }

    public double given() {
        return given;
    }

    /** 已經開始了 elapsed 秒：回傳這次該回的量（0 以上）。 */
    public double step(double elapsed) {
        double target = elapsed >= seconds ? total : total * curve.cumulative(elapsed / seconds);
        double amount = Math.max(0, target - given);
        given += amount;
        return amount;
    }

    public boolean done(double elapsed) {
        return elapsed >= seconds;
    }
}
