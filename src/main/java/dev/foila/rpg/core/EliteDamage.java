package dev.foila.rpg.core;

import dev.foila.rpg.config.Settings;

/**
 * 玩家與 EliteMobs 精英怪之間的傷害結算（方案 C：數值歸核心，純函式）。
 *
 * <p>EliteMobs 在觸發自己的傷害事件前，會把原版護甲、抗性等減傷全部歸零，
 * 所以精英怪打玩家時，護甲（核心 DEF 已寫入原版護甲值）要在這裡用原版公式補算。
 */
public final class EliteDamage {

    private EliteDamage() {
    }

    /**
     * 原版（Java 版）護甲公式：
     * 傷害 × (1 − min(20, max(護甲 ÷ 5, 護甲 − 4 × 傷害 ÷ (韌性 + 8))) ÷ 25)。
     */
    public static double vanillaArmor(double damage, double armor, double toughness) {
        if (damage <= 0) {
            return 0.0;
        }
        double a = Math.max(0.0, armor);
        double t = Math.max(0.0, toughness);
        double effective = Math.min(20.0, Math.max(a / 5.0, a - 4.0 * damage / (t + 8.0)));
        return damage * (1.0 - effective / 25.0);
    }

    /**
     * 玩家打精英怪：基礎傷害是原版武器傷害，命中、暴擊、增傷照核心規則，最後乘上平衡倍率。
     */
    public static Combat.Outcome playerToElite(Combat.Actor player, Formulas.CombatRules rules,
                                               Settings.EliteMobsSettings settings, double baseDamage,
                                               boolean ranged, double rollHit, double rollCrit) {
        Combat.Outcome o = Combat.resolve(player, Combat.Actor.mob(rules), rules, baseDamage, ranged, rollHit, rollCrit);
        if (!o.hit()) {
            return o;
        }
        return new Combat.Outcome(true, o.crit(), Math.max(0.0, o.damage() * settings.damageToEliteMultiplier()));
    }

    /**
     * 精英怪打玩家：命中與迴避、怪物暴擊、玩家減傷照核心規則；
     * 基礎傷害取原版攻擊力時另外套用舉盾減免（EliteMobs 公式已含舉盾）；
     * 最後補算原版護甲並乘上平衡倍率。
     *
     * @param baseDamage 依設定取自原版攻擊力或 EliteMobs 的計算結果
     * @param blocking   玩家是否舉盾
     */
    public static Combat.Outcome eliteToPlayer(Combat.Actor player, Formulas.CombatRules rules,
                                               Settings.EliteMobsSettings settings, double baseDamage,
                                               boolean blocking, double armor, double toughness,
                                               double rollHit, double rollCrit) {
        Combat.Outcome o = Combat.resolve(Combat.Actor.mob(rules), player, rules, baseDamage, false, rollHit, rollCrit);
        if (!o.hit()) {
            return o;
        }
        double damage = o.damage();
        if (blocking && settings.eliteToPlayerBase() == Settings.EliteDamageBase.VANILLA) {
            damage *= 1.0 - settings.blockingReduction();
        }
        damage = vanillaArmor(damage, armor, toughness);
        return new Combat.Outcome(true, o.crit(), Math.max(0.0, damage * settings.damageToPlayerMultiplier()));
    }
}
