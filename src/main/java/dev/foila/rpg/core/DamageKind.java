package dev.foila.rpg.core;

import java.util.Locale;

/**
 * 傷害的種類（由 Bukkit 的 DamageCause 名稱換算，這裡不依賴 Bukkit，方便測試）。
 *
 * <p>只有「攻擊」（近戰、投射物）才會擲命中、迴避與暴擊。爆炸、魔法、荊棘等不是攻擊，
 * 不能被閃掉也不會暴擊。
 */
public enum DamageKind {
    /** 近戰（含橫掃）。 */
    MELEE,
    /** 投射物（箭、三叉戟、雪球…）。 */
    PROJECTILE,
    /** 爆炸（苦力怕、TNT、終界水晶、火球爆炸…）。 */
    EXPLOSION,
    /** 其他（魔法、荊棘、音波、閃電…）。 */
    OTHER;

    /** 由 {@code EntityDamageEvent.DamageCause#name()} 換算。未知名稱一律視為 {@link #OTHER}。 */
    public static DamageKind fromCause(String causeName) {
        if (causeName == null) {
            return OTHER;
        }
        return switch (causeName.trim().toUpperCase(Locale.ROOT)) {
            case "ENTITY_ATTACK", "ENTITY_SWEEP_ATTACK" -> MELEE;
            case "PROJECTILE" -> PROJECTILE;
            case "ENTITY_EXPLOSION", "BLOCK_EXPLOSION" -> EXPLOSION;
            default -> OTHER;
        };
    }

    /** 是否為攻擊（會擲命中、迴避、暴擊）。 */
    public boolean isAttack() {
        return this == MELEE || this == PROJECTILE;
    }
}
