package dev.foila.rpg.core;

import java.util.EnumSet;
import java.util.Set;

/**
 * 一種世界模式的屬性規則（純資料，不依賴 Bukkit）。由 config.yml 的 {@code world-modes.modes.<模式>} 讀入。
 *
 * @param classes     職業是否生效：可以選職業、轉職，職業的起始與成長屬性算進去。關閉時當作沒有職業。
 * @param skills      技能是否生效：可以學、放技能，已學技能的被動加成算進去。關閉時技能加成全部不算。
 * @param attributes  生效的基礎屬性。不在裡面的屬性一律當作 0（已分配的點數保留，只是在這個模式不算）。
 * @param zeroDerived 這個模式強制為 0 的衍生數值（例如城市的 mp、matk、cooldown_reduction）。
 * @param baseHealth  這個模式的起始最大生命（取代 hp 公式的 base，體力加成照算）；null = 用公式的 base
 * @param mobDamage   怪物打玩家的傷害倍率（玩家打玩家不算）；1 = 不變
 */
public record ModeProfile(boolean classes, boolean skills, Set<PrimaryAttribute> attributes,
                          Set<DerivedStat> zeroDerived, Double baseHealth, double mobDamage) {

    /** 怪物傷害不放大的寫法。 */
    public ModeProfile(boolean classes, boolean skills, Set<PrimaryAttribute> attributes, Set<DerivedStat> zeroDerived,
                       Double baseHealth) {
        this(classes, skills, attributes, zeroDerived, baseHealth, 1.0);
    }

    /** 起始最大生命用公式預設值的寫法。 */
    public ModeProfile(boolean classes, boolean skills, Set<PrimaryAttribute> attributes, Set<DerivedStat> zeroDerived) {
        this(classes, skills, attributes, zeroDerived, null);
    }

    /** 全部生效（RPG 世界）。 */
    public static final ModeProfile FULL = new ModeProfile(true, true, EnumSet.allOf(PrimaryAttribute.class),
            Set.of());

    /**
     * 末日城市的預設：沒有職業與技能，只有力量、體力、敏捷，魔力、魔攻、冷卻縮減為 0，起始最大生命 100，
     * 怪物打玩家 ×5（原版怪的傷害是照 20 血設計的）。
     */
    public static final ModeProfile CITY_DEFAULT = new ModeProfile(false, false,
            EnumSet.of(PrimaryAttribute.STR, PrimaryAttribute.VIT, PrimaryAttribute.AGI),
            EnumSet.of(DerivedStat.MP, DerivedStat.MATK, DerivedStat.COOLDOWN_REDUCTION), 100.0, 5.0);

    public ModeProfile {
        attributes = attributes == null || attributes.isEmpty() ? EnumSet.noneOf(PrimaryAttribute.class)
                : EnumSet.copyOf(attributes);
        zeroDerived = zeroDerived == null || zeroDerived.isEmpty() ? EnumSet.noneOf(DerivedStat.class)
                : EnumSet.copyOf(zeroDerived);
        attributes = java.util.Collections.unmodifiableSet(attributes);
        zeroDerived = java.util.Collections.unmodifiableSet(zeroDerived);
        if (!(mobDamage > 0) || Double.isInfinite(mobDamage)) {
            mobDamage = 1.0;
        }
    }

    public boolean active(PrimaryAttribute a) {
        return attributes.contains(a);
    }

    /** 這個修飾在這個模式算不算：基礎屬性要生效，衍生數值不能是強制 0 的。 */
    public boolean accepts(StatModifier m) {
        if (m.primary().isPresent()) {
            return attributes.contains(m.primary().get());
        }
        return m.derived().map(d -> !zeroDerived.contains(d)).orElse(false);
    }
}
