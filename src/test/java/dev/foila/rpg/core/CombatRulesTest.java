package dev.foila.rpg.core;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 審查的中等問題：技能加成上限、迴避上限、非攻擊傷害與怪打怪不擲迴避與暴擊。 */
class CombatRulesTest {

    private static final RpgClass WARRIOR = new RpgClass("warrior", "戰士", "", true, null, 60,
            Map.of(PrimaryAttribute.STR, 10.0, PrimaryAttribute.LUK, 0.0),
            Map.of(PrimaryAttribute.STR, 1.0));

    /** 暴擊率 0.02 + LUK×0.004，上限 0.75；減傷 0，上限 0.8；其他數值不設限。 */
    private static Formulas formulas() {
        Map<DerivedStat, Formulas.Derived> all = new EnumMap<>(DerivedStat.class);
        for (DerivedStat d : DerivedStat.values()) {
            all.put(d, new Formulas.Derived(d, 0, Map.of(), -1e9, 1e9));
        }
        all.put(DerivedStat.CRIT_RATE, new Formulas.Derived(DerivedStat.CRIT_RATE, 0.02,
                Map.of(PrimaryAttribute.LUK, 0.004), 0, 0.75));
        all.put(DerivedStat.DAMAGE_REDUCTION, new Formulas.Derived(DerivedStat.DAMAGE_REDUCTION, 0,
                Map.of(), 0, 0.8));
        return new Formulas(all, 3, new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0, 0.4));
    }

    private static SkillTree.Skill skill(String id, List<StatModifier> mods) {
        return new SkillTree.Skill(id, "warrior", id, 1, List.of(), mods);
    }

    private static PlayerProfile.Snapshot snapshot(Set<String> unlocked, int luk) {
        return new PlayerProfile.Snapshot(UUID.randomUUID(), "a", "warrior", 1, 0L, 0, 0,
                Map.of(PrimaryAttribute.LUK, luk), unlocked);
    }

    // ---- 技能加成不可超過上限 ----

    @Test
    void skillAddBonusCannotExceedDerivedCap() {
        SkillTree t = new SkillTree(List.of(
                skill("keen_eye", List.of(new StatModifier("crit_rate", StatModifier.Operation.ADD, 0.5)))),
                Set.of("warrior"));
        // LUK 150：0.02 + 0.6 = 0.62（未達上限）；+0.5 技能 = 1.12 → 夾回 0.75
        StatCalculator.Result r = StatCalculator.compute(snapshot(Set.of("keen_eye"), 150), WARRIOR, t, formulas());
        Assertions.assertEquals(0.75, r.derived(DerivedStat.CRIT_RATE), 1e-9);
    }

    @Test
    void skillScalarBonusCannotExceedDerivedCap() {
        SkillTree t = new SkillTree(List.of(
                skill("stone_wall", List.of(new StatModifier("damage_reduction", StatModifier.Operation.ADD, 0.6),
                        new StatModifier("damage_reduction", StatModifier.Operation.SCALAR, 1.0)))),
                Set.of("warrior"));
        // (0 + 0.6) × 2 = 1.2 → 夾回 0.8
        StatCalculator.Result r = StatCalculator.compute(snapshot(Set.of("stone_wall"), 0), WARRIOR, t, formulas());
        Assertions.assertEquals(0.8, r.derived(DerivedStat.DAMAGE_REDUCTION), 1e-9);
    }

    @Test
    void negativeSkillBonusCannotGoBelowMinimum() {
        SkillTree t = new SkillTree(List.of(
                skill("cursed", List.of(new StatModifier("crit_rate", StatModifier.Operation.ADD, -1.0)))),
                Set.of("warrior"));
        StatCalculator.Result r = StatCalculator.compute(snapshot(Set.of("cursed"), 0), WARRIOR, t, formulas());
        Assertions.assertEquals(0.0, r.derived(DerivedStat.CRIT_RATE), 1e-9);
    }

    @Test
    void bonusBelowCapIsKept() {
        SkillTree t = new SkillTree(List.of(
                skill("keen_eye", List.of(new StatModifier("crit_rate", StatModifier.Operation.ADD, 0.1)))),
                Set.of("warrior"));
        // 0.02 + 0.1 = 0.12
        StatCalculator.Result r = StatCalculator.compute(snapshot(Set.of("keen_eye"), 0), WARRIOR, t, formulas());
        Assertions.assertEquals(0.12, r.derived(DerivedStat.CRIT_RATE), 1e-9);
    }

    // ---- 迴避上限 ----

    @Test
    void evasionIsCappedAtMaxEvadeChance() {
        Formulas.CombatRules rules = formulas().combat();
        Combat.Actor mob = new Combat.Actor(40, 0, 1.5, 0, 0, 0, 0);
        Combat.Actor dodgy = new Combat.Actor(0, 0, 1, 0, 0, 5000, 0);
        // 沒有上限時命中只有 40/5040；上限 0.4 → 命中至少 0.6
        Assertions.assertEquals(0.6, Combat.hitChance(mob, dodgy, rules), 1e-9);
        Assertions.assertTrue(Combat.resolve(mob, dodgy, rules, 10, false, 0.59, 0.99).hit());
        Assertions.assertFalse(Combat.resolve(mob, dodgy, rules, 10, false, 0.61, 0.99).hit());
    }

    @Test
    void evadeCapDoesNotChangeNormalHitChance() {
        Formulas.CombatRules rules = formulas().combat();
        Combat.Actor atk = new Combat.Actor(80, 0, 1.5, 0, 0, 0, 0);
        Combat.Actor def = new Combat.Actor(0, 0, 1, 0, 0, 20, 0);
        Assertions.assertEquals(0.8, Combat.hitChance(atk, def, rules), 1e-9);
    }

    @Test
    void minHitChanceStillAppliesWhenStricterThanEvadeCap() {
        Formulas.CombatRules rules = new Formulas.CombatRules(0.7, 0.95, 40, 0, 0.05, 1.5, 1.0, 0.4);
        Combat.Actor mob = new Combat.Actor(40, 0, 1.5, 0, 0, 0, 0);
        Combat.Actor dodgy = new Combat.Actor(0, 0, 1, 0, 0, 5000, 0);
        Assertions.assertEquals(0.7, Combat.hitChance(mob, dodgy, rules), 1e-9);
    }

    @Test
    void oldConstructorKeepsPreviousBehaviour() {
        Formulas.CombatRules rules = new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0);
        Assertions.assertEquals(0.05, rules.effectiveMinHitChance(), 1e-9);
    }

    @Test
    void evadeCapOutOfRangeIsRejected() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0, 1.5));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0, -0.1));
    }

    // ---- 非攻擊傷害與怪打怪 ----

    @Test
    void damageCauseNamesMapToKinds() {
        Assertions.assertEquals(DamageKind.MELEE, DamageKind.fromCause("ENTITY_ATTACK"));
        Assertions.assertEquals(DamageKind.MELEE, DamageKind.fromCause("ENTITY_SWEEP_ATTACK"));
        Assertions.assertEquals(DamageKind.PROJECTILE, DamageKind.fromCause("PROJECTILE"));
        Assertions.assertEquals(DamageKind.EXPLOSION, DamageKind.fromCause("ENTITY_EXPLOSION"));
        Assertions.assertEquals(DamageKind.EXPLOSION, DamageKind.fromCause("BLOCK_EXPLOSION"));
        Assertions.assertEquals(DamageKind.OTHER, DamageKind.fromCause("MAGIC"));
        Assertions.assertEquals(DamageKind.OTHER, DamageKind.fromCause("THORNS"));
        Assertions.assertEquals(DamageKind.OTHER, DamageKind.fromCause("SOMETHING_NEW"));
        Assertions.assertEquals(DamageKind.OTHER, DamageKind.fromCause(null));
    }

    @Test
    void mobVersusMobIsLeftVanilla() {
        for (DamageKind k : DamageKind.values()) {
            Assertions.assertEquals(Combat.Plan.VANILLA, Combat.plan(false, false, k), k.name());
        }
    }

    @Test
    void attacksInvolvingAPlayerAreFullyResolved() {
        Assertions.assertEquals(Combat.Plan.FULL, Combat.plan(true, false, DamageKind.MELEE));
        Assertions.assertEquals(Combat.Plan.FULL, Combat.plan(false, true, DamageKind.PROJECTILE));
        Assertions.assertEquals(Combat.Plan.FULL, Combat.plan(true, true, DamageKind.MELEE));
    }

    @Test
    void explosionsNeverRollEvadeOrCrit() {
        // 苦力怕炸玩家：只套用減傷
        Assertions.assertEquals(Combat.Plan.REDUCTION_ONLY, Combat.plan(false, true, DamageKind.EXPLOSION));
        // 魔法、荊棘打到玩家：同上
        Assertions.assertEquals(Combat.Plan.REDUCTION_ONLY, Combat.plan(true, true, DamageKind.OTHER));
        // 非攻擊打到怪物：原版
        Assertions.assertEquals(Combat.Plan.VANILLA, Combat.plan(true, false, DamageKind.EXPLOSION));
    }

    @Test
    void reductionOnlyAppliesReductionAndNothingElse() {
        Combat.Actor def = new Combat.Actor(0, 0, 1, 0, 0, 5000, 0.25);
        Assertions.assertEquals(7.5, Combat.reduceOnly(def, 10), 1e-9);
        Combat.Actor overCap = new Combat.Actor(0, 0, 1, 0, 0, 0, 3.0);
        Assertions.assertEquals(0.0, Combat.reduceOnly(overCap, 10), 1e-9);
    }
}
