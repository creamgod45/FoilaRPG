package dev.foila.rpg.core;

/** 技能相關的小公式（純函式）。 */
public final class SkillMath {

    private SkillMath() {
    }

    /** 魔法傷害的減免比例：MDEF ÷ (MDEF + 20)，最多 80%（MDEF 上限 30 時約 60%）。 */
    public static double magicReduction(double mdef) {
        if (!(mdef > 0)) {
            return 0.0;
        }
        return Math.min(0.8, mdef / (mdef + 20.0));
    }

    /** 冷卻剩餘秒數（顯示用，無條件進位到 0.1 秒）。 */
    public static double remainingSeconds(long readyAtMillis, long nowMillis) {
        long left = readyAtMillis - nowMillis;
        return left <= 0 ? 0.0 : Math.ceil(left / 100.0) / 10.0;
    }
}
