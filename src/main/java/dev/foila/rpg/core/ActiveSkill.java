package dev.foila.rpg.core;

import java.util.List;

/**
 * 主動技能（含終極技能）的施放規格。
 *
 * @param cost            消耗的技能資源（怒氣、能量或法力）
 * @param cooldownSeconds 冷卻秒數（套用冷卻縮減 CDR 前）
 * @param effects         依序執行的效果組件
 */
public record ActiveSkill(double cost, double cooldownSeconds, List<SkillEffect> effects) {

    public ActiveSkill {
        if (cost < 0 || cooldownSeconds < 0) {
            throw new IllegalArgumentException("技能的 cost 與 cooldown 不可為負數");
        }
        effects = List.copyOf(effects == null ? List.of() : effects);
        if (effects.isEmpty()) {
            throw new IllegalArgumentException("主動技能至少要有一個效果");
        }
    }

    /** 套用冷卻縮減後的冷卻毫秒數（CDR 夾在 0 到 0.9）。 */
    public long cooldownMillis(double cooldownReduction) {
        double cdr = Math.min(0.9, Math.max(0.0, cooldownReduction));
        return Math.round(cooldownSeconds * (1.0 - cdr) * 1000.0);
    }
}
