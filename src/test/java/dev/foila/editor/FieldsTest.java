package dev.foila.editor;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

class FieldsTest {

    @Test
    void textLengthCountsCodePointsAndPattern() {
        Field<String> f = Fields.text("名稱", 2, 4, Pattern.compile("[\\p{IsHan}A-Za-z]+"));
        Assertions.assertTrue(f.parse("荒野").ok());
        Assertions.assertFalse(f.parse("荒").ok());
        Assertions.assertFalse(f.parse("荒野冒險家").ok());
        Assertions.assertFalse(f.parse("a b").ok());
        Assertions.assertEquals("荒野", f.parse("  荒野 ").value(), "前後空白去掉");
    }

    @Test
    void numbersAreClamped() {
        Field<Double> n = Fields.number("冷卻", 0, 600);
        Assertions.assertEquals(12.5, n.parse("12.5").value(), 1e-9);
        Assertions.assertFalse(n.parse("601").ok());
        Assertions.assertFalse(n.parse("abc").ok(), "不是數字時回傳錯誤，不拋例外");
        Field<Integer> i = Fields.integer("數量", 1, 64);
        Assertions.assertEquals(Integer.valueOf(64), i.parse("64").value());
        Assertions.assertFalse(i.parse("1.5").ok());
    }

    @Test
    void boolAndChoice() {
        Assertions.assertTrue(Fields.bool("開關").parse("是").value());
        Assertions.assertFalse(Fields.bool("開關").parse("off").value());
        Assertions.assertFalse(Fields.bool("開關").parse("也許").ok());
        Field<String> c = Fields.choice("稀有度", List.of("common", "epic"));
        Assertions.assertEquals("epic", c.parse("EPIC").value());
        Assertions.assertFalse(c.parse("rare").ok());
    }
}
