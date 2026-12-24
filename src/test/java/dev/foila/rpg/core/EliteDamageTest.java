package dev.foila.rpg.core;

import dev.foila.rpg.config.Settings;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** EliteMobs 傷害整合（方案 C）的結算。 */
class EliteDamageTest {

    private static final Formulas.CombatRules RULES = new Formulas.CombatRules(0.05, 0.95, 40, 0, 0.05, 1.5, 1.0, 0.4);
    private static final Settings.EliteMobsSettings DEFAULTS = Settings.EliteMobsSettings.DEFAULTS;
    /** 命中 100、無迴避、暴擊率 0、增傷 20%、遠程加成 10%、減傷 25%。 */
    private static final Combat.Actor PLAYER = new Combat.Actor(100, 0.0, 1.5, 0.2, 0.1, 0, 0.25);

    @Test
    void vanillaArmorMatchesJavaEditionFormula() {
        // 無護甲不減傷
        Assertions.assertEquals(10.0, EliteDamage.vanillaArmor(10, 0, 0), 1e-9);
        // 20 護甲、0 韌性、10 傷害：max(4, 20 - 40/8 = 15) = 15 → 10 × (1 − 15/25) = 4
        Assertions.assertEquals(4.0, EliteDamage.vanillaArmor(10, 20, 0), 1e-9);
        // 大傷害時護甲效果下降，但至少 armor/5：20 護甲、100 傷害 → max(4, 20-50) = 4 → 100 × 0.84
        Assertions.assertEquals(84.0, EliteDamage.vanillaArmor(100, 20, 0), 1e-9);
        // 減傷上限 20/25 = 80%
        Assertions.assertEquals(2.0, EliteDamage.vanillaArmor(10, 1000, 0), 1e-9);
        // 20 護甲、12 韌性、100 傷害：max(4, 20 − 400/20 = 0) = 4 → 100 × 0.84
        Assertions.assertEquals(84.0, EliteDamage.vanillaArmor(100, 20, 12), 1e-9);
        Assertions.assertEquals(0.0, EliteDamage.vanillaArmor(0, 20, 0), 1e-9);
        Assertions.assertEquals(0.0, EliteDamage.vanillaArmor(-3, 20, 0), 1e-9);
    }

    @Test
    void playerHitsEliteUsesCoreStatsAndMultiplier() {
        Combat.Outcome melee = EliteDamage.playerToElite(PLAYER, RULES, DEFAULTS, 10, false, 0.0, 0.99);
        Assertions.assertTrue(melee.hit());
        Assertions.assertEquals(12.0, melee.damage(), 1e-9, "怪物沒有減傷，只有增傷 20%");

        Combat.Outcome ranged = EliteDamage.playerToElite(PLAYER, RULES, DEFAULTS, 10, true, 0.0, 0.99);
        Assertions.assertEquals(13.0, ranged.damage(), 1e-9);

        Settings.EliteMobsSettings doubled = new Settings.EliteMobsSettings(true,
                Settings.EliteDamageBase.VANILLA, 2.0, 1.0, 0.8);
        Assertions.assertEquals(24.0,
                EliteDamage.playerToElite(PLAYER, RULES, doubled, 10, false, 0.0, 0.99).damage(), 1e-9);
    }

    @Test
    void playerMissCanHappenAgainstElite() {
        // 怪物沒有迴避時命中機率夾在上限 0.95
        Assertions.assertFalse(EliteDamage.playerToElite(PLAYER, RULES, DEFAULTS, 10, false, 0.96, 0.99).hit());
        Assertions.assertTrue(EliteDamage.playerToElite(PLAYER, RULES, DEFAULTS, 10, false, 0.94, 0.99).hit());
    }

    @Test
    void eliteHitsPlayerAppliesReductionThenArmor() {
        // 10 × (1 − 0.25) = 7.5；20 護甲：max(4, 20 − 30/8 = 16.25) = 16.25 → 7.5 × (1 − 0.65) = 2.625
        Combat.Outcome o = EliteDamage.eliteToPlayer(PLAYER, RULES, DEFAULTS, 10, false, 20, 0, 0.0, 0.99);
        Assertions.assertTrue(o.hit());
        Assertions.assertEquals(2.625, o.damage(), 1e-9);

        // 怪物暴擊（mob-crit-damage 1.5）：15 × 0.75 = 11.25，無護甲
        Combat.Outcome crit = EliteDamage.eliteToPlayer(PLAYER, RULES, DEFAULTS, 10, false, 0, 0, 0.0, 0.0);
        Assertions.assertTrue(crit.crit());
        Assertions.assertEquals(11.25, crit.damage(), 1e-9);
    }

    @Test
    void blockingReducesVanillaBaseOnly() {
        Combat.Outcome blocked = EliteDamage.eliteToPlayer(PLAYER, RULES, DEFAULTS, 10, true, 0, 0, 0.0, 0.99);
        Assertions.assertEquals(7.5 * 0.2, blocked.damage(), 1e-9);

        // EliteMobs 自己的算法已經算過舉盾，不再重複減免
        Settings.EliteMobsSettings emBase = new Settings.EliteMobsSettings(true,
                Settings.EliteDamageBase.ELITEMOBS, 1.0, 1.0, 0.8);
        Assertions.assertEquals(7.5,
                EliteDamage.eliteToPlayer(PLAYER, RULES, emBase, 10, true, 0, 0, 0.0, 0.99).damage(), 1e-9);
    }

    @Test
    void playerEvasionDodgesEliteAndMultiplierApplies() {
        Combat.Actor dodger = new Combat.Actor(0, 0, 1.5, 0, 0, 1000, 0);
        // 迴避上限 0.4 → 命中下限 0.6
        Assertions.assertFalse(EliteDamage.eliteToPlayer(dodger, RULES, DEFAULTS, 10, false, 0, 0, 0.7, 0.99).hit());
        Assertions.assertTrue(EliteDamage.eliteToPlayer(dodger, RULES, DEFAULTS, 10, false, 0, 0, 0.5, 0.99).hit());

        Settings.EliteMobsSettings half = new Settings.EliteMobsSettings(true,
                Settings.EliteDamageBase.VANILLA, 1.0, 0.5, 0.8);
        Assertions.assertEquals(3.75,
                EliteDamage.eliteToPlayer(PLAYER, RULES, half, 10, false, 0, 0, 0.0, 0.99).damage(), 1e-9);
    }
}
