package dev.foila.rpg.core;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 技能樹分支與層級、終極技能上限、進階職業、技能列、重置、技能資源、效果解析。 */
class SkillSystemTest {

    private static final ActiveSkill HIT = new ActiveSkill(10, 5,
            List.of(new SkillEffect.Damage(SkillEffect.Scale.ATK, 1.5, 0, SkillEffect.Target.SINGLE, 4, 4, false)));

    private static SkillTree.Skill node(String id, String cls, String branch, int tier, int cost, SkillTree.Type type,
                                        List<String> req) {
        return new SkillTree.Skill(id, cls, id, cost, req, List.of(), branch, tier, type, 1,
                type.castable() ? HIT : null, "");
    }

    private static SkillTree tree() {
        return new SkillTree(List.of(
                node("a1", "warrior", "fury", 1, 1, SkillTree.Type.ACTIVE, List.of()),
                node("a2", "warrior", "fury", 1, 1, SkillTree.Type.PASSIVE, List.of()),
                node("b1", "warrior", "fury", 2, 2, SkillTree.Type.PASSIVE, List.of("a2")),
                node("u1", "warrior", "fury", 3, 1, SkillTree.Type.ULTIMATE, List.of()),
                node("g1", "warrior", "guard", 1, 1, SkillTree.Type.PASSIVE, List.of()),
                node("u2", "warrior", "guard", 1, 1, SkillTree.Type.ULTIMATE, List.of()),
                new SkillTree.Skill("adv", "guardian", "adv", 1, List.of("g1"), List.of(), "guardian", 1,
                        SkillTree.Type.PASSIVE, 30, null, "")
        ), Set.of("warrior", "guardian"), Map.of("guardian", "warrior"), Map.of(1, 0, 2, 2, 3, 4), 1);
    }

    @Test
    void tierNeedsPointsInSameBranch() {
        SkillTree t = tree();
        Set<String> w = Set.of("warrior");
        Assertions.assertEquals(SkillTree.UnlockResult.TIER_LOCKED,
                t.check(t.find("b1").orElseThrow(), w, 10, Set.of("a2", "g1"), 10), "另一條分支的點數不算");
        Assertions.assertEquals(SkillTree.UnlockResult.OK,
                t.check(t.find("b1").orElseThrow(), w, 10, Set.of("a1", "a2"), 10));
        Assertions.assertEquals(2, t.pointsInBranch("warrior", "fury", Set.of("a1", "a2", "g1")));
    }

    @Test
    void onlyOneUltimate() {
        SkillTree t = tree();
        Assertions.assertEquals(SkillTree.UnlockResult.OK,
                t.check(t.find("u2").orElseThrow(), Set.of("warrior"), 10, Set.of(), 10));
        Assertions.assertEquals(SkillTree.UnlockResult.ULTIMATE_LIMIT,
                t.check(t.find("u2").orElseThrow(), Set.of("warrior"), 10, Set.of("u1"), 10));
    }

    @Test
    void advancedClassUsesLineageAndLevel() {
        SkillTree t = tree();
        SkillTree.Skill adv = t.find("adv").orElseThrow();
        Assertions.assertEquals(SkillTree.UnlockResult.WRONG_CLASS, t.check(adv, Set.of("warrior"), 40, Set.of("g1"), 5));
        Assertions.assertEquals(SkillTree.UnlockResult.LEVEL_TOO_LOW,
                t.check(adv, Set.of("guardian", "warrior"), 29, Set.of("g1"), 5));
        Assertions.assertEquals(SkillTree.UnlockResult.OK, t.check(adv, Set.of("guardian", "warrior"), 30, Set.of("g1"), 5));
    }

    @Test
    void prerequisiteOfOtherLineageIsRejected() {
        var ex = Assertions.assertThrows(IllegalArgumentException.class, () -> new SkillTree(List.of(
                node("x", "warrior", "b", 1, 1, SkillTree.Type.PASSIVE, List.of()),
                node("y", "ranger", "b", 1, 1, SkillTree.Type.PASSIVE, List.of("x"))
        ), Set.of("warrior", "ranger"), Map.of(), Map.of(1, 0), 1));
        Assertions.assertTrue(ex.getMessage().contains("不同職業"), ex.getMessage());
    }

    @Test
    void activeSkillWithoutEffectsIsRejected() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new SkillTree.Skill("z", "warrior", "z", 1,
                List.of(), List.of(), "b", 1, SkillTree.Type.ACTIVE, 1, null, ""));
    }

    @Test
    void registryLineageAndAdvancement() {
        RpgClass warrior = new RpgClass("warrior", "戰士", "", true, null, 60, Map.of(), Map.of(),
                ResourceKind.RAGE, 1);
        RpgClass guardian = new RpgClass("guardian", "守護者", "", false, "warrior", 60, Map.of(), Map.of(),
                ResourceKind.RAGE, 30);
        RpgClass.Registry reg = new RpgClass.Registry(List.of(warrior, guardian));
        Assertions.assertEquals(Set.of("guardian", "warrior"), reg.lineage("guardian"));
        Assertions.assertEquals(List.of(guardian), reg.advancementsOf("warrior"));

        PlayerProfile p = new PlayerProfile(UUID.randomUUID(), "a");
        Assertions.assertTrue(p.chooseClass(warrior));
        Assertions.assertEquals(PlayerProfile.AdvanceResult.LEVEL_TOO_LOW, p.advance(guardian));
        p.addXp(1_000_000, new LevelCurve(60, 50, 12), 60, 1, 3);
        Assertions.assertEquals(PlayerProfile.AdvanceResult.NOT_ADVANCED_CLASS, p.advance(warrior));
        Assertions.assertEquals(PlayerProfile.AdvanceResult.OK, p.advance(guardian));
        Assertions.assertEquals("guardian", p.classId());
        Assertions.assertEquals(PlayerProfile.AdvanceResult.WRONG_SOURCE_CLASS, p.advance(guardian));
    }

    @Test
    void advancedClassCannotBeDefault() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new RpgClass.Registry(List.of(
                new RpgClass("warrior", "w", "", true, null, 60, Map.of(), Map.of()),
                new RpgClass("g", "g", "", true, "warrior", 60, Map.of(), Map.of(), ResourceKind.RAGE, 30))));
    }

    @Test
    void loadoutBindAndReset() {
        SkillTree t = tree();
        PlayerProfile p = new PlayerProfile(new PlayerProfile.Snapshot(UUID.randomUUID(), "a", "warrior", 10, 0, 5, 0,
                Map.of(), Set.of(), 0, List.of(), 0));
        Assertions.assertEquals(List.of("", "", "", "", "", "", "", ""), p.loadout());
        Assertions.assertFalse(p.bind(0, "a1"), "還沒學會");
        Assertions.assertEquals(SkillTree.UnlockResult.OK, p.unlock(t, "a1", Set.of("warrior")));
        Assertions.assertTrue(p.bind(0, "a1"));
        Assertions.assertTrue(p.bind(2, "a1"), "同一個技能搬到另一格");
        Assertions.assertEquals(List.of("", "", "a1", "", "", "", "", ""), p.loadout());
        Assertions.assertTrue(p.bind(7, "a1"), "技能列有 8 格");
        Assertions.assertFalse(p.bind(8, "a1"));
        Assertions.assertTrue(p.bind(2, "a1"));
        Assertions.assertEquals(SkillTree.UnlockResult.OK, p.unlock(t, "a2", Set.of("warrior")));
        Assertions.assertEquals(3, p.snapshot().skillPoints());
        Assertions.assertEquals(2, p.resetSkills(t));
        PlayerProfile.Snapshot s = p.snapshot();
        Assertions.assertEquals(5, s.skillPoints());
        Assertions.assertEquals(Set.of(), s.unlocked());
        Assertions.assertEquals(List.of("", "", "", "", "", "", "", ""), s.loadout());
        Assertions.assertEquals(1, s.skillResets());
    }

    @Test
    void resourcePool() {
        ResourceRules rules = new ResourceRules(100, 8, 1.5, 5, 8, 100, 12, 0.02);
        ResourcePool rage = new ResourcePool(ResourceKind.RAGE, 100);
        Assertions.assertEquals(0, rage.current(), 1e-9, "怒氣從 0 開始");
        rage.gain(30);
        rage.markCombat(1000);
        rage.tick(1, 2000, rules);
        Assertions.assertEquals(30, rage.current(), 1e-9, "戰鬥中不消退");
        rage.tick(1, 1000 + 9000, rules);
        Assertions.assertEquals(25, rage.current(), 1e-9, "脫戰每秒 -5");
        Assertions.assertFalse(rage.spend(26));
        Assertions.assertTrue(rage.spend(25));

        ResourcePool energy = new ResourcePool(ResourceKind.ENERGY, 100);
        Assertions.assertTrue(energy.spend(50));
        energy.tick(2, 0, rules);
        Assertions.assertEquals(74, energy.current(), 1e-9);

        ResourcePool mana = new ResourcePool(ResourceKind.MANA, 200);
        Assertions.assertTrue(mana.spend(100));
        mana.tick(1, 0, rules);
        Assertions.assertEquals(104, mana.current(), 1e-9, "每秒回復上限的 2%");
        mana.setMax(50);
        Assertions.assertEquals(50, mana.current(), 1e-9);
    }

    @Test
    void cooldownReductionIsCapped() {
        Assertions.assertEquals(5000, HIT.cooldownMillis(0));
        Assertions.assertEquals(4000, HIT.cooldownMillis(0.2));
        Assertions.assertEquals(500, HIT.cooldownMillis(5.0), "最多縮減 90%");
        Assertions.assertEquals(0.0, SkillMath.magicReduction(0), 1e-9);
        Assertions.assertEquals(0.6, SkillMath.magicReduction(30), 1e-9);
        Assertions.assertEquals(1.3, SkillMath.remainingSeconds(2250, 1000), 1e-9);
    }

    @Test
    void effectsParse() {
        List<String> problems = new ArrayList<>();
        List<SkillEffect> effects = SkillEffects.parseList(List.of(
                Map.of("type", "damage", "magic", true, "multiplier", 1.6, "target", "single", "range", 24),
                Map.of("type", "zone", "at", "target", "duration", 5, "interval", 1, "radius", 4,
                        "effects", List.of(Map.of("type", "damage", "multiplier", 0.9),
                                Map.of("type", "heal", "multiplier", 0.5))),
                Map.of("type", "buff", "stat", "damage_reduction", "op", "add", "amount", 0.25, "seconds", 8),
                Map.of("type", "potion", "effect", "slowness", "seconds", 3, "amplifier", 1)
        ), "測試", problems, false);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertEquals(4, effects.size());
        SkillEffect.Damage d = (SkillEffect.Damage) effects.get(0);
        Assertions.assertEquals(SkillEffect.Scale.MATK, d.scale(), "magic 預設用魔攻");
        SkillEffect.Zone z = (SkillEffect.Zone) effects.get(1);
        Assertions.assertTrue(z.atTarget());
        Assertions.assertEquals(SkillEffect.Target.AREA, ((SkillEffect.Damage) z.effects().get(0)).target());
        Assertions.assertEquals(SkillEffect.Target.ALLIES, ((SkillEffect.Heal) z.effects().get(1)).target());
        Assertions.assertEquals(SkillEffect.Target.SELF, ((SkillEffect.Buff) effects.get(2)).target());
        Assertions.assertEquals("SLOWNESS", ((SkillEffect.Potion) effects.get(3)).effect());

        List<String> bad = new ArrayList<>();
        SkillEffects.parseList(List.of(
                Map.of("type", "damage", "target", "self"),
                Map.of("type", "zone", "effects", List.of(Map.of("type", "zone"))),
                Map.of("type", "teleport"),
                Map.of("type", "buff", "stat", "nope", "amount", 1)
        ), "技能 x", bad, false);
        Assertions.assertEquals(5, bad.size(), bad.toString());   // 巢狀 zone 報兩條（內層錯誤＋外層沒有效果）
    }

    @Test
    void extraModifiersAreAddedToStats() {
        Map<DerivedStat, Formulas.Derived> all = new java.util.EnumMap<>(DerivedStat.class);
        for (DerivedStat d : DerivedStat.values()) {
            all.put(d, new Formulas.Derived(d, 0, Map.of(), -1e9, 1e9));
        }
        all.put(DerivedStat.ATK, new Formulas.Derived(DerivedStat.ATK, 0, Map.of(PrimaryAttribute.STR, 1.0), 0, 1e9));
        Formulas f = new Formulas(all, 3, new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0));
        PlayerProfile.Snapshot snap = new PlayerProfile.Snapshot(UUID.randomUUID(), "a", null, 1, 0, 0, 0,
                Map.of(PrimaryAttribute.STR, 10), Set.of());
        StatCalculator.Result r = StatCalculator.compute(snap, null, null, f, List.of(
                new StatModifier("str", StatModifier.Operation.ADD, 2),
                new StatModifier("atk", StatModifier.Operation.ADD, 5),
                new StatModifier("atk", StatModifier.Operation.SCALAR, 0.5)));
        Assertions.assertEquals(12, r.primary(PrimaryAttribute.STR), 1e-9);
        Assertions.assertEquals((12 + 5) * 1.5, r.derived(DerivedStat.ATK), 1e-9);
    }
}
