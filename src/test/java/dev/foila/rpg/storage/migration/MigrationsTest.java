package dev.foila.rpg.storage.migration;

import dev.foila.rpg.storage.Database;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 版本步驟登錄表的規則（不需要資料庫）。 */
class MigrationsTest {

    /**
     * 已發布步驟的 checksum。<b>不可修改這裡的值來讓測試通過</b>：checksum 改變代表已發布的步驟被改了，
     * 已升級過的資料庫不會重跑它，結構會漂移（見 docs/database.md）。要改結構請新增步驟，並在這裡加一列。
     * v1–v4 的 SQL 與 614e797 的 Database.applyStep 逐字相同。
     */
    private static final Map<Integer, String> RELEASED = new LinkedHashMap<>();

    static {
        RELEASED.put(1, "a4a1bc3ea2e756713c4abbe3ae3517a3d1914ef2e9935cea4a56eafefe6809a7");
        RELEASED.put(2, "0a12e9c92bfc21a997b7f6b7561fc03012328eeb31c6dbfed4b91ca9474b9252");
        RELEASED.put(3, "9d41f538a7a9ffe856d8c4f8cccacf55824446c772912cf57db141135caf7fa3");
        RELEASED.put(4, "08ec3edce619e0b234819591c1195e2c3b8136e2b48227193cf458192667f572");
        RELEASED.put(5, "e085bc46ac0b2812f6c1176d9681b3e9f556ced7033ecd639f8131e014e47d0e");
        RELEASED.put(6, "9aedc57aadac5e57dcb5327f307df1eb5308c8b563fbb4de1d6177d98e6aada9");
        RELEASED.put(7, "9aff21dfe7e393bd4443a215abe1700ba90fdca683c1632c3c439ebe786da411");
        RELEASED.put(8, "54fed723df26396135118db530f7e742d947811bd9e0d61aec991cfd0880f1cb");
        RELEASED.put(9, "e59ae55fec072186655c4509946725e74b149405b6e7c51f54b9c961f85790a8");
        RELEASED.put(10, "f4826b0aed545b29707ac45fabffdf5299a9fd7970bff0409f78c745d7683b7c");
    }

    @Test
    void releasedMigrationsAreNeverEdited() {
        for (Map.Entry<Integer, String> e : RELEASED.entrySet()) {
            Migration m = Migrations.byVersion(e.getKey()).orElseThrow(
                    () -> new AssertionError("已發布的 v" + e.getKey() + " 不見了：已發布的步驟不可刪除"));
            Assertions.assertEquals(e.getValue(), m.checksum(),
                    m + " 的內容被修改了。已發布的 migration 步驟不可再改，請改成新增下一個版本的步驟。");
        }
        Assertions.assertEquals(RELEASED.size(), Migrations.all().size(),
                "有新的步驟但沒有登記 checksum：把它加進 MigrationsTest.RELEASED");
    }

    @Test
    void versionsAreContiguousAndNamesUnique() {
        List<Migration> all = Migrations.all();
        for (int i = 0; i < all.size(); i++) {
            Assertions.assertEquals(i + 1, all.get(i).version());
        }
        Assertions.assertEquals(all.size(), all.stream().map(Migration::name).distinct().count());
        Assertions.assertEquals(Migrations.latest(), Database.SCHEMA_VERSION);
        Assertions.assertEquals(10, Migrations.latest());
    }

    @Test
    void lossyRollbacksAreFlaggedAndExplained() {
        Assertions.assertTrue(new V1PlayerAndSkill().downLosesData());
        Assertions.assertTrue(new V2PrimaryAttributes().downLosesData());
        Assertions.assertFalse(new V3PlayerRevision().downLosesData());
        Assertions.assertTrue(new V4Economy().downLosesData());
        Assertions.assertFalse(new V5RepairRevisionAndTxId().downLosesData());
        Assertions.assertTrue(new V5RepairRevisionAndTxId().down().isEmpty());
        Assertions.assertTrue(new V6WorldInventoriesAndBags().downLosesData());
        Assertions.assertEquals(List.of("foila_world_inventory", "foila_bag"), new V6WorldInventoriesAndBags().backupTables());
        Assertions.assertTrue(new V7CurrencyPerWorldGroup().downLosesData());
        Assertions.assertEquals(List.of("foila_economy_account", "foila_economy_ledger"), new V7CurrencyPerWorldGroup().backupTables());
        Assertions.assertTrue(new V9ProgressionPerWorldGroup().downLosesData());
        Assertions.assertEquals(List.of("foila_player", "foila_player_skill"), new V9ProgressionPerWorldGroup().backupTables());
        Assertions.assertTrue(new V10AccessoriesAndMaterialStorage().downLosesData());
        Assertions.assertEquals(List.of("foila_accessory", "foila_material_storage", "foila_material_log"),
                new V10AccessoriesAndMaterialStorage().backupTables());
        for (Migration m : Migrations.all()) {
            if (m.downLosesData()) {
                Assertions.assertFalse(m.downWarning().isBlank(), m + " 需要警告說明");
            }
        }
    }

    @Test
    void registryRejectsGapsAndDuplicates() {
        Assertions.assertThrows(IllegalStateException.class,
                () -> Migrations.validate(List.of(new V1PlayerAndSkill(), new V3PlayerRevision())));
        Assertions.assertThrows(IllegalStateException.class,
                () -> Migrations.validate(List.of(new V2PrimaryAttributes())));
    }

    @Test
    void lookupByClassName() {
        Assertions.assertEquals(4, Migrations.byName("v4economy").orElseThrow().version());
        Assertions.assertEquals(5, Migrations.byName(V5RepairRevisionAndTxId.class.getName()).orElseThrow().version());
        Assertions.assertTrue(Migrations.byName("Nope").isEmpty());
    }
}
