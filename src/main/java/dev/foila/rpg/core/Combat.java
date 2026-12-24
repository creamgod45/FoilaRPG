package dev.foila.rpg.core;

/**
 * 戰鬥結算（純函式，隨機數由呼叫端注入以便測試）。
 *
 * <p>命中機率 = 命中 ÷ (命中 + 迴避)，並夾在設定的上下限之間；迴避機率另有上限（{@code max-evade-chance}）。
 * 傷害 = 原版基礎傷害 × (1 + 增傷% [+ 遠程加成]) × (暴擊時 暴擊倍率) × (1 − 減傷%)。
 * 物防由原版護甲值處理（DEF 映射到 Minecraft 的護甲），此處不重複計算。
 */
public final class Combat {

    /** 單方戰鬥數值快照。 */
    public record Actor(double accuracy, double critRate, double critDamage,
                        double damageBonus, double rangedBonus, double evasion, double damageReduction) {

        public static Actor of(StatCalculator.Result r) {
            return new Actor(
                    r.derived(DerivedStat.ACCURACY),
                    r.derived(DerivedStat.CRIT_RATE),
                    r.derived(DerivedStat.CRIT_DAMAGE),
                    r.derived(DerivedStat.DAMAGE_BONUS),
                    r.derived(DerivedStat.RANGED_BONUS),
                    r.derived(DerivedStat.EVASION),
                    r.derived(DerivedStat.DAMAGE_REDUCTION));
        }

        /** 非玩家實體（怪物）使用設定檔中的預設值。 */
        public static Actor mob(Formulas.CombatRules rules) {
            return new Actor(rules.mobAccuracy(), rules.mobCritRate(), rules.mobCritDamage(),
                    0.0, 0.0, rules.mobEvasion(), 0.0);
        }
    }

    /** 結算結果。 */
    public record Outcome(boolean hit, boolean crit, double damage) {
        public static final Outcome MISS = new Outcome(false, false, 0.0);
    }

    /** 一次傷害事件要怎麼處理。 */
    public enum Plan {
        /** 完整結算：命中與迴避、暴擊、增傷、減傷。 */
        FULL,
        /** 只套用被攻擊玩家的減傷（爆炸、魔法等非攻擊傷害打到玩家）。 */
        REDUCTION_ONLY,
        /** 不介入，保留原版傷害（怪打怪、非攻擊傷害打到怪物）。 */
        VANILLA
    }

    private Combat() {
    }

    /**
     * 決定傷害事件的處理方式。
     *
     * <ul>
     *   <li>雙方都不是玩家（怪打怪，例如苦力怕炸到殭屍、骷髏射到苦力怕）：{@link Plan#VANILLA}。</li>
     *   <li>攻擊（近戰、投射物）且至少一方是玩家：{@link Plan#FULL}。</li>
     *   <li>非攻擊（爆炸、魔法…）打到玩家：{@link Plan#REDUCTION_ONLY}，不擲迴避與暴擊。</li>
     *   <li>非攻擊打到怪物：{@link Plan#VANILLA}。</li>
     * </ul>
     */
    public static Plan plan(boolean attackerIsPlayer, boolean victimIsPlayer, DamageKind kind) {
        if (!attackerIsPlayer && !victimIsPlayer) {
            return Plan.VANILLA;
        }
        if (kind != null && kind.isAttack()) {
            return Plan.FULL;
        }
        return victimIsPlayer ? Plan.REDUCTION_ONLY : Plan.VANILLA;
    }

    /** 只套用減傷（不擲命中、不暴擊、不加增傷）。 */
    public static double reduceOnly(Actor defender, double baseDamage) {
        double reduction = Math.min(1.0, Math.max(0.0, defender.damageReduction()));
        return Math.max(0.0, baseDamage * (1.0 - reduction));
    }

    /** 命中機率（已套用上下限與迴避上限）。 */
    public static double hitChance(Actor attacker, Actor defender, Formulas.CombatRules rules) {
        double total = attacker.accuracy() + defender.evasion();
        double hitChance = total <= 0 ? rules.maxHitChance() : attacker.accuracy() / total;
        return Math.min(rules.maxHitChance(), Math.max(rules.effectiveMinHitChance(), hitChance));
    }

    /**
     * @param baseDamage 原版基礎傷害（已含武器與原版攻擊力）
     * @param ranged     是否為遠程攻擊（套用遠程傷害加成）
     * @param rollHit    0 到 1 的隨機數，小於命中機率即命中
     * @param rollCrit   0 到 1 的隨機數，小於暴擊率即暴擊
     */
    public static Outcome resolve(Actor attacker, Actor defender, Formulas.CombatRules rules,
                                  double baseDamage, boolean ranged, double rollHit, double rollCrit) {
        double chance = hitChance(attacker, defender, rules);
        if (rollHit >= chance) {
            return Outcome.MISS;
        }
        boolean crit = rollCrit < Math.min(1.0, Math.max(0.0, attacker.critRate()));
        double bonus = 1.0 + attacker.damageBonus() + (ranged ? attacker.rangedBonus() : 0.0);
        double critMult = crit ? Math.max(1.0, attacker.critDamage()) : 1.0;
        double reduction = Math.min(1.0, Math.max(0.0, defender.damageReduction()));
        double damage = Math.max(0.0, baseDamage * Math.max(0.0, bonus) * critMult * (1.0 - reduction));
        return new Outcome(true, crit, damage);
    }
}
