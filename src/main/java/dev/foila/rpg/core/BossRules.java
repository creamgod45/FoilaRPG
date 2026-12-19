package dev.foila.rpg.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Boss 規則（純邏輯）：狂暴門檻與獎勵分配。 */
public final class BossRules {

    private BossRules() {
    }

    /** 血量降到門檻以下、且尚未狂暴時才觸發一次。 */
    public static boolean shouldEnrage(double remainingHealth, double maxHealth, double threshold, boolean alreadyEnraged) {
        if (alreadyEnraged || maxHealth <= 0 || remainingHealth <= 0) {
            return false;
        }
        return remainingHealth <= maxHealth * threshold;
    }

    /**
     * 依傷害比例分配獎勵經驗。無傷害者不分配；小數以向下取整處理，
     * 因此實得總和可能略少於 total（餘數不發放，避免憑空產生經驗）。
     */
    public static Map<UUID, Long> splitReward(Map<UUID, Double> damageByPlayer, long total) {
        double sum = 0;
        for (double d : damageByPlayer.values()) {
            if (d > 0) {
                sum += d;
            }
        }
        if (sum <= 0 || total <= 0) {
            return Collections.emptyMap();
        }
        Map<UUID, Long> out = new HashMap<>();
        for (Map.Entry<UUID, Double> e : damageByPlayer.entrySet()) {
            if (e.getValue() <= 0) {
                continue;
            }
            long share = (long) Math.floor(total * (e.getValue() / sum));
            if (share > 0) {
                out.put(e.getKey(), share);
            }
        }
        return out;
    }
}
