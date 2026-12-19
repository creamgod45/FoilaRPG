package dev.foila.rpg.core;

/**
 * 等級曲線（純計算，不依賴 Bukkit）。
 *
 * <p>升到第 L 級所需的「累計經驗」：
 * {@code total(L) = (L-1)*baseStep + perLevelStep * (L-1)*L/2}。
 * 從 L 升到 L+1 的增量為 {@code baseStep + perLevelStep*L}，隨等級單調遞增。
 */
public final class LevelCurve {

    private final int levelCap;
    private final long baseStep;
    private final long perLevelStep;

    public LevelCurve(int levelCap, long baseStep, long perLevelStep) {
        if (levelCap < 1) {
            throw new IllegalArgumentException("levelCap 必須 >= 1");
        }
        if (baseStep < 1 || perLevelStep < 0) {
            throw new IllegalArgumentException("baseStep 必須 >= 1，perLevelStep 必須 >= 0");
        }
        this.levelCap = levelCap;
        this.baseStep = baseStep;
        this.perLevelStep = perLevelStep;
    }

    public int levelCap() {
        return levelCap;
    }

    /** 到達指定等級所需的累計經驗；等級 1 為 0。等級超過上限時以上限計。 */
    public long totalXpForLevel(int level) {
        int l = Math.min(Math.max(level, 1), levelCap);
        long n = l - 1L;
        return n * baseStep + perLevelStep * (n * (n + 1) / 2);
    }

    /** 由累計經驗換算等級（1 到上限之間）。 */
    public int levelForXp(long xp) {
        int level = 1;
        while (level < levelCap && totalXpForLevel(level + 1) <= xp) {
            level++;
        }
        return level;
    }

    /** 從目前等級升到下一級還需要的經驗；已滿級回傳 0。 */
    public long xpToNextLevel(long xp) {
        int level = levelForXp(xp);
        if (level >= levelCap) {
            return 0;
        }
        return totalXpForLevel(level + 1) - xp;
    }
}
