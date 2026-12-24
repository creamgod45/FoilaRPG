package dev.foila.rpg.skill;

import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.OptionalDouble;

/**
 * 技能傷害的標記。技能在施法者的執行緒上先用核心公式算好最終傷害，再呼叫 {@code damage()}；
 * 傷害事件在同一個執行緒上同步觸發，{@link dev.foila.rpg.listener.CombatListener} 與 EliteMobs、MythicMobs
 * 的橋接看到標記後直接寫入這個值，不再重擲命中與暴擊，避免重複結算。
 */
public final class SkillDamage {

    private static final ThreadLocal<double[]> CURRENT = new ThreadLocal<>();

    private SkillDamage() {
    }

    /** 目前執行緒是否正在結算技能傷害；是的話回傳技能算好的傷害。 */
    public static OptionalDouble current() {
        double[] v = CURRENT.get();
        return v == null ? OptionalDouble.empty() : OptionalDouble.of(v[0]);
    }

    /**
     * 對目標造成技能傷害（必須在目標所屬的區域執行緒上呼叫）。
     * 物理傷害照原版護甲減免（DEF 已寫進護甲）；魔法傷害不看護甲，魔防已在呼叫前算進去。
     */
    public static void deal(LivingEntity target, Player caster, double damage, boolean magic) {
        if (damage <= 0 || target.isDead()) {
            return;
        }
        CURRENT.set(new double[]{damage});
        try {
            // 技能不受原版受傷無敵時間影響（冷卻已經限制了頻率）
            target.setNoDamageTicks(0);
            if (magic) {
                target.damage(damage, DamageSource.builder(DamageType.MAGIC)
                        .withCausingEntity(caster).withDirectEntity(caster).build());
            } else {
                target.damage(damage, caster);
            }
        } finally {
            CURRENT.remove();
        }
    }

    /** 沒有來源實體的技能傷害（區域效果在施法者以外的區域執行緒上觸發時）。 */
    public static void dealSourceless(LivingEntity target, double damage) {
        if (damage <= 0 || target.isDead()) {
            return;
        }
        CURRENT.set(new double[]{damage});
        try {
            target.setNoDamageTicks(0);
            target.damage(damage, DamageSource.builder(DamageType.MAGIC).build());
        } finally {
            CURRENT.remove();
        }
    }
}
