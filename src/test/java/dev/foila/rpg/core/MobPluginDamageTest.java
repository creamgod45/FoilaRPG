package dev.foila.rpg.core;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** MythicMobs 等插件算好基礎傷害後，核心的最後結算。 */
class MobPluginDamageTest {

    private static final Formulas.CombatRules RULES = new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0, 0.4);
    /** 命中 100、無迴避、暴擊率 0、增傷 20%、遠程加成 10%、減傷 25%。 */
    private static final Combat.Actor PLAYER = new Combat.Actor(100, 0.0, 1.5, 0.2, 0.1, 0, 0.25);
    private static final Combat.Actor MOB = Combat.Actor.mob(RULES);

    @Test
    void playerHitsMythicMobUsesPluginDamageAsBase() {
        Combat.Outcome o = MobPluginDamage.resolve(Combat.Plan.FULL, PLAYER, MOB, RULES, 10, false, 1.0, 0.0, 0.99);
        Assertions.assertTrue(o.hit());
        Assertions.assertEquals(12.0, o.damage(), 1e-9);
        Assertions.assertEquals(26.0,
                MobPluginDamage.resolve(Combat.Plan.FULL, PLAYER, MOB, RULES, 10, true, 2.0, 0.0, 0.99).damage(), 1e-9);
    }

    @Test
    void mythicMobHitsPlayerGetsReductionCritAndEvasion() {
        Assertions.assertEquals(7.5,
                MobPluginDamage.resolve(Combat.Plan.FULL, MOB, PLAYER, RULES, 10, false, 1.0, 0.0, 0.99).damage(), 1e-9);
        Combat.Outcome crit = MobPluginDamage.resolve(Combat.Plan.FULL, MOB, PLAYER, RULES, 10, false, 1.0, 0.0, 0.0);
        Assertions.assertTrue(crit.crit());
        Assertions.assertEquals(11.25, crit.damage(), 1e-9);
        Assertions.assertFalse(
                MobPluginDamage.resolve(Combat.Plan.FULL, MOB, PLAYER, RULES, 10, false, 1.0, 0.96, 0.99).hit());
    }

    @Test
    void nonAttackSkillDamageOnlyGetsReductionAndMultiplier() {
        Combat.Outcome o = MobPluginDamage.resolve(Combat.Plan.REDUCTION_ONLY, MOB, PLAYER, RULES, 10, false, 0.5,
                0.99, 0.0);
        Assertions.assertTrue(o.hit(), "非攻擊傷害不擲迴避");
        Assertions.assertFalse(o.crit());
        Assertions.assertEquals(3.75, o.damage(), 1e-9);
    }

    @Test
    void vanillaPlanLeavesDamageAlone() {
        Assertions.assertEquals(10.0,
                MobPluginDamage.resolve(Combat.Plan.VANILLA, MOB, MOB, RULES, 10, false, 3.0, 0.99, 0.0).damage(), 1e-9);
    }
}
