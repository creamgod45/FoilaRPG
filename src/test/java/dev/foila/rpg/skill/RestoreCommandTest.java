package dev.foila.rpg.skill;

import dev.foila.rpg.core.ManaRegen;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/** /foilamana regen 的參數解析與數量格式。 */
class RestoreCommandTest {

    private static RestoreCommand.RegenArgs parse(List<String> args, List<String> errors) {
        return RestoreCommand.parseRegen(args, errors::add);
    }

    @Test
    void defaultsAndOptions() {
        List<String> err = new ArrayList<>();
        RestoreCommand.RegenArgs a = parse(List.of("50%", "5"), err);
        Assertions.assertEquals(List.of(), err);
        Assertions.assertEquals(new RestoreService.Amount(50, true), a.amount());
        Assertions.assertEquals(5, a.seconds(), 1e-9);
        Assertions.assertEquals(ManaRegen.Curve.LINEAR, a.curve());
        Assertions.assertEquals(RestoreCommand.DEFAULT_INTERVAL_TICKS, a.intervalTicks());
        Assertions.assertEquals("default", a.id());

        RestoreCommand.RegenArgs b = parse(List.of("120", "3", "curve:ease-out", "every:0.25", "id:potion_big"), err);
        Assertions.assertEquals(List.of(), err);
        Assertions.assertEquals(120, b.amount().of(9999), 1e-9);
        Assertions.assertEquals(ManaRegen.Curve.EASE_OUT, b.curve());
        Assertions.assertEquals(5, b.intervalTicks());
        Assertions.assertEquals("potion_big", b.id());
        Assertions.assertEquals(1, parse(List.of("10", "1", "every=0.01"), err) == null ? 1 : 0, "間隔太短");
    }

    @Test
    void badInputIsRejectedWithAMessage() {
        for (List<String> bad : List.of(List.of("0", "5"), List.of("-3", "5"), List.of("10%", "0"), List.of("x", "5"),
                List.of("10", "5", "curve:bounce"), List.of("10", "5", "id:有中文"), List.of("10", "5", "speed:2"),
                List.of("2000%", "5"), List.of("10"))) {
            List<String> err = new ArrayList<>();
            Assertions.assertNull(parse(bad, err), bad.toString());
            Assertions.assertEquals(1, err.size(), bad.toString());
        }
    }

    @Test
    void amountPercentOfMax() {
        Assertions.assertEquals(25, RestoreService.Amount.parse("25%").orElseThrow().of(100), 1e-9);
        Assertions.assertEquals(30, RestoreService.Amount.parse("30").orElseThrow().of(100), 1e-9);
        Assertions.assertEquals("12.5%", RestoreService.Amount.parse("12.5%").orElseThrow().toString());
        Assertions.assertTrue(RestoreService.Amount.parse("1000001").isEmpty());
    }
}
