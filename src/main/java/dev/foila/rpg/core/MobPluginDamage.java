package dev.foila.rpg.core;

/**
 * 其他怪物插件（MythicMobs）已經算好「基礎傷害」後，由核心做最後一步（純函式）。
 *
 * <p>基礎傷害是該插件給的數字（怪物攻擊力、技能傷害、怪物自己的抗性等，屬於怪物設計），
 * 核心再套用命中與迴避、暴擊、增傷、減傷，最後乘上平衡倍率。處理方式沿用 {@link Combat#plan}。
 */
public final class MobPluginDamage {

    private MobPluginDamage() {
    }

    /**
     * @param plan       {@link Combat#plan} 的結果；{@link Combat.Plan#VANILLA} 時原樣回傳
     * @param baseDamage 插件算好的傷害
     * @param multiplier 平衡倍率（玩家打怪或怪打玩家各一個）
     */
    public static Combat.Outcome resolve(Combat.Plan plan, Combat.Actor attacker, Combat.Actor defender,
                                         Formulas.CombatRules rules, double baseDamage, boolean ranged,
                                         double multiplier, double rollHit, double rollCrit) {
        double mult = Math.max(0.0, multiplier);
        return switch (plan) {
            case VANILLA -> new Combat.Outcome(true, false, baseDamage);
            case REDUCTION_ONLY -> new Combat.Outcome(true, false, Combat.reduceOnly(defender, baseDamage) * mult);
            case FULL -> {
                Combat.Outcome o = Combat.resolve(attacker, defender, rules, baseDamage, ranged, rollHit, rollCrit);
                yield o.hit() ? new Combat.Outcome(true, o.crit(), o.damage() * mult) : o;
            }
        };
    }
}
