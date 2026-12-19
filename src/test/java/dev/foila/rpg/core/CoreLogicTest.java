package dev.foila.rpg.core;

import dev.foila.rpg.core.SkillTree.Skill;
import dev.foila.rpg.core.SkillTree.UnlockResult;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

class CoreLogicTest {

    private static final LevelCurve CURVE = new LevelCurve(60, 50, 12);
    private static final Set<String> CLASSES = Set.of("warrior", "ranger");

    /** 測試用公式：所有衍生數值 base 為 0，只有指定的項目有係數。 */
    private static Formulas formulas(Map<DerivedStat, Formulas.Derived> overrides) {
        Map<DerivedStat, Formulas.Derived> all = new EnumMap<>(DerivedStat.class);
        for (DerivedStat d : DerivedStat.values()) {
            all.put(d, new Formulas.Derived(d, 0, Map.of(), -1e9, 1e9));
        }
        all.putAll(overrides);
        return new Formulas(all, 3, new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0));
    }

    private static Formulas.Derived coef(DerivedStat d, double base, Map<PrimaryAttribute, Double> c) {
        return new Formulas.Derived(d, base, c, -1e9, 1e9);
    }

    private static Formulas sampleFormulas() {
        return formulas(Map.of(
                DerivedStat.HP, coef(DerivedStat.HP, 20, Map.of(PrimaryAttribute.VIT, 1.0)),
                DerivedStat.ATK, coef(DerivedStat.ATK, 1, Map.of(PrimaryAttribute.STR, 0.3)),
                DerivedStat.DEF, coef(DerivedStat.DEF, 0, Map.of(PrimaryAttribute.VIT, 0.4)),
                DerivedStat.CRIT_RATE, new Formulas.Derived(DerivedStat.CRIT_RATE, 0.02,
                        Map.of(PrimaryAttribute.LUK, 0.004), 0, 0.75),
                DerivedStat.ACCURACY, coef(DerivedStat.ACCURACY, 50, Map.of(PrimaryAttribute.DEX, 1.0)),
                DerivedStat.EVASION, coef(DerivedStat.EVASION, 0, Map.of(PrimaryAttribute.AGI, 1.0))
        ));
    }

    // ---- 等級曲線 ----

    @Test
    void levelOneNeedsNoXp() {
        Assertions.assertEquals(0L, CURVE.totalXpForLevel(1));
        Assertions.assertEquals(1, CURVE.levelForXp(0));
    }

    @Test
    void totalXpMatchesFormula() {
        Assertions.assertEquals(62L, CURVE.totalXpForLevel(2));   // 50 + 12
        Assertions.assertEquals(136L, CURVE.totalXpForLevel(3));  // 100 + 36
    }

    @Test
    void levelForXpRoundTrips() {
        for (int l = 1; l <= 60; l++) {
            long xp = CURVE.totalXpForLevel(l);
            Assertions.assertEquals(l, CURVE.levelForXp(xp), "threshold of level " + l);
            if (l > 1) {
                Assertions.assertEquals(l - 1, CURVE.levelForXp(xp - 1), "one below level " + l);
            }
        }
    }

    @Test
    void levelCapIsRespected() {
        Assertions.assertEquals(60, CURVE.levelForXp(Long.MAX_VALUE / 4));
        Assertions.assertEquals(0L, CURVE.xpToNextLevel(CURVE.totalXpForLevel(60)));
    }

    // ---- 技能樹 ----

    private static Skill skill(String id, String cls, int cost, List<String> req, List<StatModifier> mods) {
        return new Skill(id, cls, id, cost, req, mods);
    }

    private static SkillTree sampleTree() {
        return new SkillTree(List.of(
                skill("iron_skin", "warrior", 1, List.of(),
                        List.of(new StatModifier("def", StatModifier.Operation.ADD, 3))),
                skill("berserk", "warrior", 1, List.of("iron_skin"),
                        List.of(new StatModifier("str", StatModifier.Operation.ADD, 3))),
                skill("eagle_eye", "ranger", 1, List.of(),
                        List.of(new StatModifier("dex", StatModifier.Operation.ADD, 3)))
        ), CLASSES);
    }

    @Test
    void rejectsDuplicateUnknownClassMissingPrerequisiteAndCycle() {
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> new SkillTree(List.of(
                skill("a", "warrior", 1, List.of(), List.of()),
                skill("a", "warrior", 1, List.of(), List.of()),
                skill("b", "mage", 1, List.of(), List.of()),
                skill("c", "warrior", 1, List.of("nope"), List.of()),
                skill("x", "warrior", 1, List.of("y"), List.of()),
                skill("y", "warrior", 1, List.of("x"), List.of())
        ), CLASSES));
        String msg = ex.getMessage();
        Assertions.assertTrue(msg.contains("技能 id 重複：a"), msg);
        Assertions.assertTrue(msg.contains("職業 mage 不存在"), msg);
        Assertions.assertTrue(msg.contains("前置 nope 不存在"), msg);
        Assertions.assertTrue(msg.contains("循環"), msg);
    }

    @Test
    void unlockRulesAreEnforced() {
        SkillTree t = sampleTree();
        Assertions.assertEquals(UnlockResult.WRONG_CLASS,
                t.check(t.find("eagle_eye").orElseThrow(), "warrior", Set.of(), 5));
        Assertions.assertEquals(UnlockResult.MISSING_PREREQUISITE,
                t.check(t.find("berserk").orElseThrow(), "warrior", Set.of(), 5));
        Assertions.assertEquals(UnlockResult.NOT_ENOUGH_POINTS,
                t.check(t.find("iron_skin").orElseThrow(), "warrior", Set.of(), 0));
        Assertions.assertEquals(UnlockResult.OK,
                t.check(t.find("berserk").orElseThrow(), "warrior", Set.of("iron_skin"), 1));
    }

    // ---- 職業與基礎屬性 ----

    private static final RpgClass WARRIOR = new RpgClass("warrior", "戰士", "", true, null, 60,
            Map.of(PrimaryAttribute.STR, 10.0, PrimaryAttribute.VIT, 9.0),
            Map.of(PrimaryAttribute.STR, 1.2, PrimaryAttribute.VIT, 1.0));

    @Test
    void classBaseGrowsWithLevel() {
        Assertions.assertEquals(10.0, WARRIOR.baseValue(PrimaryAttribute.STR, 1), 1e-9);
        Assertions.assertEquals(12.4, WARRIOR.baseValue(PrimaryAttribute.STR, 3), 1e-9);
        Assertions.assertEquals(0.0, WARRIOR.baseValue(PrimaryAttribute.LUK, 10), 1e-9);
    }

    @Test
    void chooseClassOnlyOnceAndOnlyDefault() {
        PlayerProfile p = new PlayerProfile(UUID.randomUUID(), "a");
        RpgClass advanced = new RpgClass("adv", "進階", "", false, "warrior", 60, Map.of(), Map.of());
        Assertions.assertFalse(p.chooseClass(advanced));
        Assertions.assertTrue(p.chooseClass(WARRIOR));
        Assertions.assertFalse(p.chooseClass(WARRIOR));
    }

    @Test
    void levelUpGrantsPointsAndRespectsClassCap() {
        PlayerProfile p = new PlayerProfile(UUID.randomUUID(), "a");
        p.chooseClass(WARRIOR);
        // 經驗足以到 4 級，但職業上限 3 級：只升 2 級（1→3）
        int gained = p.addXp(CURVE.totalXpForLevel(4), CURVE, 3, 1, 3);
        Assertions.assertEquals(2, gained);
        Assertions.assertEquals(3, p.level());
        Assertions.assertEquals(2, p.snapshot().skillPoints());
        Assertions.assertEquals(6, p.snapshot().attributePoints());
        Assertions.assertEquals(0, p.addXp(1_000_000L, CURVE, 3, 1, 3));
    }

    @Test
    void spendAttributePointAllocatesToStat() {
        PlayerProfile p = new PlayerProfile(UUID.randomUUID(), "a");
        Assertions.assertFalse(p.spendAttributePoint(PrimaryAttribute.STR));
        p.addXp(CURVE.totalXpForLevel(2), CURVE, 60, 1, 3);
        Assertions.assertTrue(p.spendAttributePoint(PrimaryAttribute.STR));
        Assertions.assertEquals(2, p.snapshot().attributePoints());
        Assertions.assertEquals(1, p.snapshot().allocated().get(PrimaryAttribute.STR));
    }

    // ---- 推算 ----

    @Test
    void derivedValuesComeFromPrimaryAttributes() {
        Formulas f = sampleFormulas();
        PlayerProfile.Snapshot s = new PlayerProfile.Snapshot(UUID.randomUUID(), "a", "warrior", 3,
                0L, 0, 0, Map.of(PrimaryAttribute.VIT, 5), Set.of());
        StatCalculator.Result r = StatCalculator.compute(s, WARRIOR, null, f);
        // VIT = 9 + 1.0*2 + 5 = 16；HP = 20 + 16 = 36；DEF = 0.4*16 = 6.4
        Assertions.assertEquals(16.0, r.primary(PrimaryAttribute.VIT), 1e-9);
        Assertions.assertEquals(36.0, r.derived(DerivedStat.HP), 1e-9);
        Assertions.assertEquals(6.4, r.derived(DerivedStat.DEF), 1e-9);
    }

    @Test
    void skillModifiersApplyToPrimaryAndDerived() {
        Formulas f = sampleFormulas();
        SkillTree t = new SkillTree(List.of(
                skill("iron_skin", "warrior", 1, List.of(),
                        List.of(new StatModifier("vit", StatModifier.Operation.ADD, 4))),
                skill("bloodlust", "warrior", 1, List.of(),
                        List.of(new StatModifier("atk", StatModifier.Operation.SCALAR, 0.5)))
        ), CLASSES);
        PlayerProfile.Snapshot s = new PlayerProfile.Snapshot(UUID.randomUUID(), "a", "warrior", 1,
                0L, 0, 0, Map.of(), Set.of("iron_skin", "bloodlust"));
        StatCalculator.Result r = StatCalculator.compute(s, WARRIOR, t, f);
        // VIT = 9 + 4 = 13 → HP = 20 + 13 = 33
        Assertions.assertEquals(33.0, r.derived(DerivedStat.HP), 1e-9);
        // ATK = (1 + 0.3*10) * 1.5 = 6.0
        Assertions.assertEquals(6.0, r.derived(DerivedStat.ATK), 1e-9);
    }

    @Test
    void syntheticSnapshotsAreDeterministic() {
        Formulas f = sampleFormulas();
        SkillTree t = sampleTree();
        var a = StatCalculator.syntheticSnapshot(7, WARRIOR, t);
        var b = StatCalculator.syntheticSnapshot(7, WARRIOR, t);
        Assertions.assertEquals(a, b);
        Assertions.assertTrue(StatCalculator.compute(a, WARRIOR, t, f).derived(DerivedStat.HP) > 0);
    }

    // ---- 戰鬥結算 ----

    private static final Formulas.CombatRules RULES = new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0);

    @Test
    void hitChanceFollowsAccuracyAgainstEvasion() {
        Combat.Actor atk = new Combat.Actor(50, 0, 1.5, 0, 0, 0, 0);
        Combat.Actor def = new Combat.Actor(0, 0, 1, 0, 0, 50, 0);
        // 命中機率 50/(50+50) = 0.5：roll 0.6 會 miss，roll 0.4 會 hit
        Assertions.assertFalse(Combat.resolve(atk, def, RULES, 10, false, 0.6, 0.99).hit());
        Assertions.assertTrue(Combat.resolve(atk, def, RULES, 10, false, 0.4, 0.99).hit());
    }

    @Test
    void critAndDamageBonusAndReductionApply() {
        Combat.Actor atk = new Combat.Actor(1000, 0.5, 2.0, 0.5, 0.25, 0, 0);
        Combat.Actor def = new Combat.Actor(0, 0, 1, 0, 0, 0, 0.2);
        // 暴擊 (roll 0.1 < 0.5)：10 × (1+0.5) × 2.0 × (1-0.2) = 24
        Combat.Outcome crit = Combat.resolve(atk, def, RULES, 10, false, 0.0, 0.1);
        Assertions.assertTrue(crit.crit());
        Assertions.assertEquals(24.0, crit.damage(), 1e-9);
        // 遠程加成：10 × (1+0.5+0.25) × 1 × 0.8 = 14.0 （非暴擊 roll 0.9）
        Combat.Outcome ranged = Combat.resolve(atk, def, RULES, 10, true, 0.0, 0.9);
        Assertions.assertFalse(ranged.crit());
        Assertions.assertEquals(10 * 1.75 * 0.8, ranged.damage(), 1e-9);
    }

    // ---- Boss 規則 ----

    @Test
    void enrageTriggersOnceAtThreshold() {
        Assertions.assertFalse(BossRules.shouldEnrage(400, 400, 0.3, false));
        Assertions.assertTrue(BossRules.shouldEnrage(120, 400, 0.3, false));
        Assertions.assertFalse(BossRules.shouldEnrage(100, 400, 0.3, true));
        Assertions.assertFalse(BossRules.shouldEnrage(0, 400, 0.3, false));
    }

    @Test
    void rewardSplitsByDamageAndNeverExceedsTotal() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        Map<UUID, Long> out = BossRules.splitReward(Map.of(a, 300.0, b, 100.0, c, 0.0), 1000);
        Assertions.assertEquals(750L, out.get(a));
        Assertions.assertEquals(250L, out.get(b));
        Assertions.assertFalse(out.containsKey(c));
    }
}
