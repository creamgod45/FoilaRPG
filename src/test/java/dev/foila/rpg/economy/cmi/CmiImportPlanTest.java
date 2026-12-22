package dev.foila.rpg.economy.cmi;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

class CmiImportPlanTest {

    @Test
    void validRowsAreImportedAndBadRowsSkippedWithReasons() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID dup = UUID.randomUUID();
        List<CmiRow> rows = new ArrayList<>(List.of(
                new CmiRow(a.toString(), "Alice", 1234.567),          // 四捨五入到分
                new CmiRow(" " + b + " ", "Bob", 10.0),
                new CmiRow("not-a-uuid", "Bad", 5.0),
                new CmiRow(UUID.randomUUID().toString(), "Zero", 0.0),
                new CmiRow(UUID.randomUUID().toString(), "Neg", -3.0),
                new CmiRow(UUID.randomUUID().toString(), "Null", null),
                new CmiRow(UUID.randomUUID().toString(), "NaN", Double.NaN),
                new CmiRow(dup.toString(), "Dup1", 1.0),
                new CmiRow(dup.toString(), "Dup2", 2.0)));
        CmiImportPlan plan = CmiImportPlan.of(rows);

        Assertions.assertEquals(9, plan.rows());
        Assertions.assertEquals(2, plan.items().size());
        Assertions.assertEquals(123457L, plan.items().get(0).cents());
        Assertions.assertEquals(b, plan.items().get(1).player());
        Assertions.assertEquals(123457L + 1000L, plan.totalCents());
        Assertions.assertEquals(6, plan.skipped().size());
        Assertions.assertTrue(plan.skipped().stream().anyMatch(s -> s.reason().contains("有 2 列")));
        Assertions.assertEquals(a, plan.largest(1).get(0).player());
    }

    @Test
    void txIdIsStablePerPlayerSoReRunsAreRecognised() {
        UUID a = UUID.randomUUID();
        Assertions.assertEquals(CmiImportPlan.txIdFor(a), CmiImportPlan.txIdFor(a));
        Assertions.assertNotEquals(CmiImportPlan.txIdFor(a), CmiImportPlan.txIdFor(UUID.randomUUID()));
        Assertions.assertEquals(CmiImportPlan.txIdFor(a),
                CmiImportPlan.of(List.of(new CmiRow(a.toString(), "A", 1.0))).items().get(0).txId());
    }
}
