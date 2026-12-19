package dev.foila.rpg.economy;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void decimalConvertsToCentsExactly() {
        Assertions.assertEquals(1000L, Money.fromDecimal(10.0));
        Assertions.assertEquals(30L, Money.fromDecimal(0.1 + 0.2));   // 浮點誤差不影響結果
        Assertions.assertEquals(-350L, Money.fromDecimal(-3.5));
        Assertions.assertEquals(0L, Money.fromDecimal(0.0));
    }

    @Test
    void roundingIsHalfEven() {
        Assertions.assertEquals(12L, Money.fromDecimal(0.125));   // 2 為偶數，捨去
        Assertions.assertEquals(14L, Money.fromDecimal(0.135));   // 3 為奇數，進位
    }

    @Test
    void nonFiniteAndOutOfRangeAmountsAreRejected() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> Money.fromDecimal(Double.NaN));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Money.fromDecimal(Double.POSITIVE_INFINITY));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Money.fromDecimal(1e300));
    }

    @Test
    void centsConvertBackToDecimal() {
        Assertions.assertEquals(12.5, Money.toDecimal(1250));
        Assertions.assertEquals(-0.05, Money.toDecimal(-5));
    }

    @Test
    void formatUsesSingularOnlyForExactlyOneUnit() {
        Assertions.assertEquals("12.50 金幣", Money.format(1250, "枚", "金幣"));
        Assertions.assertEquals("1.00 枚", Money.format(100, "枚", "金幣"));
        Assertions.assertEquals("0.00 金幣", Money.format(0, "枚", "金幣"));
        Assertions.assertEquals("-0.05 金幣", Money.format(-5, "枚", "金幣"));
    }
}
