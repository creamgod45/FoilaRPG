package dev.foila.rpg.core;

import java.util.List;
import java.util.Locale;

/**
 * 主動技能的效果組件（設計文件「技能效果組件化」）：技能檔只描述組件的組合與數值，
 * 實際執行在 {@code dev.foila.rpg.skill.SkillExecutor}（施法者的實體執行緒上）。
 */
public sealed interface SkillEffect {

    /** 效果對象。 */
    enum Target {
        /** 施法者自己。 */
        SELF,
        /** 準心指向的單一目標（射線，range 格內）。 */
        SINGLE,
        /** 以施法者為中心 radius 格內的敵人。 */
        AREA,
        /** 施法者前方 90 度扇形、radius 格內的敵人。 */
        CONE,
        /** 施法者與 radius 格內的其他玩家（隊友）。 */
        ALLIES;

        public static Target parse(String raw, Target fallback) {
            if (raw == null || raw.isBlank() || "null".equals(raw)) {
                return fallback;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "self" -> SELF;
                case "single", "target" -> SINGLE;
                case "area", "aoe" -> AREA;
                case "cone" -> CONE;
                case "allies", "party" -> ALLIES;
                default -> throw new IllegalArgumentException("未知的對象：" + raw
                        + "（self、single、area、cone、allies）");
            };
        }
    }

    /** 數值依據。 */
    enum Scale {
        /** 近戰攻擊 ATK。 */
        ATK,
        /** 魔法攻擊 MATK。 */
        MATK,
        /** 最大生命 HP（治療用）。 */
        HP,
        /** 只用固定值。 */
        NONE;

        public static Scale parse(String raw, Scale fallback) {
            if (raw == null || raw.isBlank() || "null".equals(raw)) {
                return fallback;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "atk" -> ATK;
                case "matk" -> MATK;
                case "hp" -> HP;
                case "none" -> NONE;
                default -> throw new IllegalArgumentException("未知的數值依據：" + raw + "（atk、matk、hp、none）");
            };
        }
    }

    /** 傷害：依據 × 倍率 + 固定值，再經核心的命中、暴擊、增減傷結算。magic 為 true 時用魔防與魔攻。 */
    record Damage(Scale scale, double multiplier, double flat, Target target, double radius, double range,
                  boolean magic) implements SkillEffect {
    }

    /** 治療：依據 × 倍率 + 固定值。對象只能是 SELF 或 ALLIES。 */
    record Heal(Scale scale, double multiplier, double flat, Target target, double radius) implements SkillEffect {
    }

    /** 位移：往準心方向衝刺。power 是水平速度，up 是向上速度。power 為負數時往後跳。 */
    record Dash(double power, double up) implements SkillEffect {
    }

    /** 原版藥水效果（例如 SLOWNESS、WEAKNESS、REGENERATION），amplifier 從 0 起算。 */
    record Potion(String effect, int seconds, int amplifier, Target target, double radius, double range)
            implements SkillEffect {
    }

    /** 暫時的屬性加成（例如 ATK +20% 持續 8 秒），到期自動移除。 */
    record Buff(StatModifier modifier, double seconds, Target target, double radius) implements SkillEffect {
    }

    /** 射出箭矢：count 支、扇形散開 spread 度，每支箭的傷害為原版箭傷 × multiplier。 */
    record Projectile(int count, double spread, double speed, double multiplier) implements SkillEffect {
    }

    /**
     * 區域效果（陷阱、法陣、隕石）：delay 秒後在施法者位置（或準心指向的方塊）生效，
     * duration 秒內每 interval 秒對區域內套用一次 effects（傷害打敵人、治療與增益給隊友）。
     * 在該位置所屬的區域執行緒上執行。
     */
    record Zone(double delay, double duration, double interval, double radius, boolean atTarget, double range,
                List<SkillEffect> effects) implements SkillEffect {
        public Zone {
            effects = List.copyOf(effects);
        }
    }

    /** 嘲諷：radius 格內的怪物改以施法者為目標。 */
    record Taunt(double radius) implements SkillEffect {
    }

    /** 回復施法者的技能資源。 */
    record Restore(double amount) implements SkillEffect {
    }

    /** 淨化：移除負面藥水效果。 */
    record Cleanse(Target target, double radius) implements SkillEffect {
    }
}
