package dev.foila.rpg.core.gear;

import dev.foila.rpg.core.StatModifier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;

class GearRulesTest {

    private static GearRules rules() {
        GearTemplate sword = new GearTemplate("sword", "劍", "IRON_SWORD", GearSlot.WEAPON, 5,
                List.of(new StatModifier("atk", StatModifier.Operation.ADD, 10)), 0);
        GearTemplate helm = new GearTemplate("helm", "盔", "IRON_HELMET", GearSlot.HELMET, 1,
                List.of(new StatModifier("def", StatModifier.Operation.ADD, 2)), 0);
        return new GearRules(
                List.of(new GearRarity("common", "普通", "white", 0, 0, 1, 0),
                        new GearRarity("epic", "史詩", "light_purple", 2, 3, 1, 1)),
                Map.of("sharp", new AffixDef("sharp", "鋒利", "atk", StatModifier.Operation.ADD, 1, 6, 1,
                                EnumSet.of(GearSlot.WEAPON), 10),
                        "crit", new AffixDef("crit", "致命", "crit_rate", StatModifier.Operation.ADD, 0.01, 0.05, 0.01,
                                EnumSet.of(GearSlot.WEAPON, GearSlot.HELMET), 10),
                        "str", new AffixDef("str", "力量", "str", StatModifier.Operation.ADD, 1, 5, 1,
                                EnumSet.allOf(GearSlot.class), 10),
                        "sturdy", new AffixDef("sturdy", "堅固", "def", StatModifier.Operation.ADD, 1, 4, 1,
                                EnumSet.of(GearSlot.HELMET), 10)),
                Map.of("sword", sword, "helm", helm),
                10,
                List.of(1.0, 1.0, 1.0, 1.0, 1.0, 0.8, 0.65, 0.5, 0.35, 0.2),
                List.of(5000L, 10000L, 20000L, 35000L, 55000L, 80000L, 110000L, 150000L, 200000L, 300000L),
                "AMETHYST_SHARD", List.of(1, 1, 2, 2, 3, 4, 5, 6, 8, 10), 0.06, 50);
    }

    @Test
    void epicGetsDistinctAffixesForItsSlot() {
        GearRules r = rules();
        for (int seed = 0; seed < 200; seed++) {
            GearData d = r.generate(r.templates().get("sword"), r.rarity("epic").orElseThrow(), new SplittableRandom(seed));
            Assertions.assertTrue(d.affixes().size() >= 2 && d.affixes().size() <= 3, "史詩 2 到 3 條");
            Assertions.assertEquals(d.affixes().size(), d.affixes().stream().map(GearData.Affix::id).distinct().count(),
                    "不重複");
            Assertions.assertTrue(d.affixes().stream().noneMatch(a -> a.id().equals("sturdy")), "堅固只出現在頭盔");
            for (GearData.Affix a : d.affixes()) {
                AffixDef def = r.affixes().get(a.id());
                Assertions.assertTrue(a.amount() >= def.min() - 1e-9 && a.amount() <= def.max() + 1e-9, a.toString());
            }
        }
        GearData common = r.generate(r.templates().get("helm"), r.rarity("common").orElseThrow(), new SplittableRandom(1));
        Assertions.assertEquals(List.of(), common.affixes());
    }

    @Test
    void affixRollCoversRangeOnSteps() {
        AffixDef a = new AffixDef("x", "x", "crit_rate", StatModifier.Operation.ADD, 0.01, 0.05, 0.01,
                EnumSet.of(GearSlot.WEAPON), 1);
        Assertions.assertEquals(0.01, a.roll(0.0), 1e-9);
        Assertions.assertEquals(0.05, a.roll(0.9999), 1e-9);
        Assertions.assertEquals(0.03, a.roll(0.5), 1e-9);
    }

    @Test
    void enhanceScalesEveryStatAndEncodesRoundTrip() {
        GearRules r = rules();
        GearData d = new GearData("sword", "epic", List.of(
                new GearData.Affix("sharp", "atk", StatModifier.Operation.ADD, 4),
                new GearData.Affix("crit", "crit_rate", StatModifier.Operation.ADD, 0.03)), 5, UUID.randomUUID());
        List<StatModifier> mods = d.modifiers(r.templates().get("sword"), r.bonusPerLevel());
        Assertions.assertEquals(10 * 1.3, mods.get(0).amount(), 1e-9);
        Assertions.assertEquals(4 * 1.3, mods.get(1).amount(), 1e-9);
        Assertions.assertEquals(0.03 * 1.3, mods.get(2).amount(), 1e-9);
        Assertions.assertEquals(d.affixes(), GearData.decodeAffixes(d.encodeAffixes()));
        Assertions.assertEquals(List.of(), GearData.decodeAffixes("broken;;x,y"));
    }

    @Test
    void enhanceOutcomeAndCosts() {
        GearRules r = rules();
        Assertions.assertEquals(GearRules.EnhanceOutcome.SUCCESS, r.enhance(0, 0.999), "+1 到 +5 必定成功");
        Assertions.assertEquals(GearRules.EnhanceOutcome.FAILED, r.enhance(5, 0.81), "+6 成功率 80%");
        Assertions.assertEquals(GearRules.EnhanceOutcome.SUCCESS, r.enhance(5, 0.79));
        Assertions.assertEquals(GearRules.EnhanceOutcome.MAXED, r.enhance(10, 0));
        Assertions.assertEquals(300000L, r.enhanceCost(9));
        Assertions.assertEquals(10, r.materialCount(9));
        Assertions.assertEquals(0L, r.repairCost(0, 5));
        Assertions.assertEquals(Math.round(100 * 50 * 1.5), r.repairCost(100, 5));
    }

    @Test
    void rarityWeightsAreUsed() {
        GearRules r = rules();
        int epic = 0;
        SplittableRandom rnd = new SplittableRandom(42);
        for (int i = 0; i < 2000; i++) {
            if (r.rollRarity(rnd).id().equals("epic")) {
                epic++;
            }
        }
        Assertions.assertTrue(epic > 800 && epic < 1200, "權重 1:1 → 約一半，實際 " + epic);
    }

    @Test
    void ratesMustMatchMax() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new GearRules(
                List.of(new GearRarity("c", "c", "white", 0, 0, 1, 0)), Map.of(), Map.of(), 10,
                Collections.nCopies(9, 1.0), Collections.nCopies(10, 1L), "X", Collections.nCopies(10, 1), 0.06, 1));
    }
}
