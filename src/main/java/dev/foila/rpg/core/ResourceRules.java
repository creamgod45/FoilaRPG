package dev.foila.rpg.core;

/**
 * 技能資源的數值規則（config.yml 的 resources 區段）。
 *
 * @param rageMax              怒氣上限
 * @param ragePerHitDealt      每次近戰或技能命中獲得的怒氣
 * @param ragePerDamageTaken   每受到 1 點傷害獲得的怒氣
 * @param rageDecayPerSecond   脫離戰鬥後每秒消退的怒氣
 * @param combatSeconds        最後一次攻擊或受傷後幾秒內算「戰鬥中」
 * @param energyMax            能量上限
 * @param energyRegenPerSecond 能量每秒回復
 * @param manaRegenPercent     法力每秒回復最大值的比例（0.02 = 2%）
 */
public record ResourceRules(
        double rageMax,
        double ragePerHitDealt,
        double ragePerDamageTaken,
        double rageDecayPerSecond,
        double combatSeconds,
        double energyMax,
        double energyRegenPerSecond,
        double manaRegenPercent
) {
    public static final ResourceRules DEFAULTS = new ResourceRules(100, 8, 1.5, 5, 8, 100, 12, 0.02);

    public ResourceRules {
        if (!(rageMax > 0) || !(energyMax > 0)) {
            throw new IllegalArgumentException("resources 的 rage.max 與 energy.max 必須 > 0");
        }
        if (ragePerHitDealt < 0 || ragePerDamageTaken < 0 || rageDecayPerSecond < 0 || combatSeconds < 0
                || energyRegenPerSecond < 0 || manaRegenPercent < 0 || manaRegenPercent > 1) {
            throw new IllegalArgumentException("resources 的回復與獲得數值不可為負數，mana.regen-percent 介於 0 與 1");
        }
    }
}
