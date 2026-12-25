package dev.foila.rpg.core;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class ManaRegenTest {

    @Test
    void everyCurveGivesExactlyTheTotal() {
        for (ManaRegen.Curve c : ManaRegen.Curve.values()) {
            ManaRegen r = new ManaRegen(100, 5, c);
            double sum = 0;
            for (double t = 0.5; t < 7; t += 0.5) {
                sum += r.step(t);
            }
            Assertions.assertEquals(100, sum, 1e-9, c.id());
            Assertions.assertEquals(0, r.step(10), 1e-12, c.id() + " 結束後不再回");
        }
    }

    @Test
    void curvesShapeTheFlow() {
        ManaRegen out = new ManaRegen(100, 4, ManaRegen.Curve.EASE_OUT);
        ManaRegen in = new ManaRegen(100, 4, ManaRegen.Curve.EASE_IN);
        ManaRegen lin = new ManaRegen(100, 4, ManaRegen.Curve.LINEAR);
        Assertions.assertEquals(25, lin.step(1), 1e-9);
        Assertions.assertTrue(out.step(1) > 25, "先快後慢");
        Assertions.assertTrue(in.step(1) < 25, "先慢後快");
        Assertions.assertEquals(0.5, ManaRegen.Curve.EASE_IN_OUT.cumulative(0.5), 1e-9);
        Assertions.assertEquals(ManaRegen.Curve.EASE_OUT, ManaRegen.Curve.parse("EASE_OUT").orElseThrow());
        Assertions.assertTrue(ManaRegen.Curve.parse("bounce").isEmpty());
    }

    @Test
    void irregularTicksStillAddUp() {
        ManaRegen r = new ManaRegen(37.5, 3, ManaRegen.Curve.EASE_IN_OUT);
        double sum = r.step(0.05) + r.step(0.05) + r.step(1.3) + r.step(2.999) + r.step(3.2);
        Assertions.assertEquals(37.5, sum, 1e-9);
        Assertions.assertTrue(r.done(3.2));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ManaRegen(0, 3, null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> new ManaRegen(5, 0, null));
    }
}
