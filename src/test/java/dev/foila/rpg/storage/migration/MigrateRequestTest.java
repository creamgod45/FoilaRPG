package dev.foila.rpg.storage.migration;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

class MigrateRequestTest {

    @Test
    void parsesAllForms() throws Exception {
        Assertions.assertEquals(MigrateRequest.Kind.LATEST, MigrateRequest.parse(List.of()).kind());
        MigrateRequest to = MigrateRequest.parse(List.of("--to", "v4", "--dry-run"));
        Assertions.assertEquals(MigrateRequest.Kind.TO, to.kind());
        Assertions.assertEquals(4, to.version());
        Assertions.assertTrue(to.dryRun());
        Assertions.assertEquals(MigrateRequest.Kind.STEP, MigrateRequest.parse(List.of("--step", "3")).kind());
        Assertions.assertEquals(MigrateRequest.Kind.NEXT, MigrateRequest.parse(List.of("--step", "next")).kind());
        MigrateRequest only = MigrateRequest.parse(List.of("--only", "V4Economy,V5RepairRevisionAndTxId"));
        Assertions.assertEquals(List.of("V4Economy", "V5RepairRevisionAndTxId"), only.names());
    }

    @Test
    void rejectsConflictsAndGarbage() {
        Assertions.assertThrows(MigrationException.class, () -> MigrateRequest.parse(List.of("--to", "3", "--step", "4")));
        Assertions.assertThrows(MigrationException.class, () -> MigrateRequest.parse(List.of("--to")));
        Assertions.assertThrows(MigrationException.class, () -> MigrateRequest.parse(List.of("--to", "abc")));
        Assertions.assertThrows(MigrationException.class, () -> MigrateRequest.parse(List.of("--bogus")));
        Assertions.assertThrows(MigrationException.class, () -> MigrateRequest.parse(List.of("--only", ",")));
    }
}
