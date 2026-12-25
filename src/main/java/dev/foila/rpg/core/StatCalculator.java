package dev.foila.rpg.core;

import java.util.EnumMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * 屬性推算（純函式，不依賴 Bukkit）。
 *
 * <p>順序：
 * <ol>
 *   <li>基礎屬性 = 職業起始值 + 職業成長 × (等級-1) + 玩家分配點數 + 技能的基礎屬性加成（ADD，再 SCALAR）</li>
 *   <li>衍生數值 = 公式(基礎屬性)</li>
 *   <li>衍生數值的技能加成：先加總 ADD，再乘上 SCALAR 總和</li>
 *   <li>最後夾在公式的 min／max 之間（技能加成不能突破上限）</li>
 * </ol>
 *
 * <p>世界模式（{@link ModeProfile}）：職業關閉時當作沒有職業，技能關閉時不算技能加成，
 * 不生效的基礎屬性當作 0（連同裝備與增益對它的加成），強制為 0 的衍生數值最後設成 0。
 */
public final class StatCalculator {

    private StatCalculator() {
    }

    /** 推算結果（不可變）。 */
    public record Result(Map<PrimaryAttribute, Double> primary, Map<DerivedStat, Double> derived) {
        public Result {
            primary = EnumCopy.copy(PrimaryAttribute.class, primary);
            derived = EnumCopy.copy(DerivedStat.class, derived);
        }

        public double primary(PrimaryAttribute a) {
            return primary.getOrDefault(a, 0.0);
        }

        public double derived(DerivedStat d) {
            return derived.getOrDefault(d, 0.0);
        }
    }

    /** 無職業、無加點時的基準結果（給非玩家實體或尚未載入的玩家使用）。 */
    public static Result empty(Formulas formulas) {
        return compute(new PlayerProfile.Snapshot(new UUID(0, 0), "", null, 1, 0, 0, 0, Map.of(), java.util.Set.of()),
                null, null, formulas);
    }

    public static Result compute(PlayerProfile.Snapshot s, RpgClass cls, SkillTree tree, Formulas formulas) {
        return compute(s, cls, tree, formulas, java.util.List.of());
    }

    /**
     * @param extra 技能以外的屬性修飾：裝備詞綴與強化、暫時增益（buff）。與技能修飾一起加總。
     */
    public static Result compute(PlayerProfile.Snapshot s, RpgClass cls, SkillTree tree, Formulas formulas,
                                 java.util.List<StatModifier> extra) {
        return compute(s, cls, tree, formulas, extra, ModeProfile.FULL);
    }

    /**
     * @param mode 玩家所在世界模式的規則（RPG 世界 = {@link ModeProfile#FULL}）
     */
    public static Result compute(PlayerProfile.Snapshot s, RpgClass cls, SkillTree tree, Formulas formulas,
                                 java.util.List<StatModifier> extra, ModeProfile mode) {
        if (mode == null) {
            mode = ModeProfile.FULL;
        }
        if (!mode.classes()) {
            cls = null;
        }
        if (!mode.skills()) {
            tree = null;
        }
        Map<PrimaryAttribute, Double> addPrimary = new EnumMap<>(PrimaryAttribute.class);
        Map<PrimaryAttribute, Double> scalarPrimary = new EnumMap<>(PrimaryAttribute.class);
        Map<DerivedStat, Double> addDerived = new EnumMap<>(DerivedStat.class);
        Map<DerivedStat, Double> scalarDerived = new EnumMap<>(DerivedStat.class);

        if (tree != null) {
            for (String skillId : s.unlocked()) {
                tree.find(skillId).ifPresent(skill -> {
                    for (StatModifier m : skill.modifiers()) {
                        if (m.primary().isPresent()) {
                            var target = m.operation() == StatModifier.Operation.ADD ? addPrimary : scalarPrimary;
                            target.merge(m.primary().get(), m.amount(), Double::sum);
                        } else if (m.derived().isPresent()) {
                            var target = m.operation() == StatModifier.Operation.ADD ? addDerived : scalarDerived;
                            target.merge(m.derived().get(), m.amount(), Double::sum);
                        }
                    }
                });
            }
        }

        if (extra != null) {
            for (StatModifier m : extra) {
                if (!mode.accepts(m)) {
                    continue;
                }
                if (m.primary().isPresent()) {
                    var target = m.operation() == StatModifier.Operation.ADD ? addPrimary : scalarPrimary;
                    target.merge(m.primary().get(), m.amount(), Double::sum);
                } else if (m.derived().isPresent()) {
                    var target = m.operation() == StatModifier.Operation.ADD ? addDerived : scalarDerived;
                    target.merge(m.derived().get(), m.amount(), Double::sum);
                }
            }
        }

        Map<PrimaryAttribute, Double> primary = new EnumMap<>(PrimaryAttribute.class);
        for (PrimaryAttribute a : PrimaryAttribute.values()) {
            if (!mode.active(a)) {
                primary.put(a, 0.0);
                continue;
            }
            double base = cls == null ? 0.0 : cls.baseValue(a, s.level());
            double value = base + s.allocated().getOrDefault(a, 0) + addPrimary.getOrDefault(a, 0.0);
            value *= 1.0 + scalarPrimary.getOrDefault(a, 0.0);
            primary.put(a, value);
        }

        Map<DerivedStat, Double> derived = new EnumMap<>(DerivedStat.class);
        for (DerivedStat d : DerivedStat.values()) {
            Formulas.Derived formula = formulas.get(d);
            double value = formula.evaluate(primary);
            if (d == DerivedStat.HP && mode.baseHealth() != null) {
                // 這個模式的起始最大生命取代公式的 base（例如城市 100），體力加成照算
                value += mode.baseHealth() - formula.base();
            }
            value = (value + addDerived.getOrDefault(d, 0.0)) * (1.0 + scalarDerived.getOrDefault(d, 0.0));
            // 技能加成之後再夾一次：上限（例如暴擊率 0.75、減傷 0.8）對技能加成同樣有效
            derived.put(d, mode.zeroDerived().contains(d) ? 0.0 : formula.clamp(value));
        }
        return new Result(primary, derived);
    }

    /** 基準測試用：產生可重現的玩家快照（加點與技能隨機但固定）。 */
    public static PlayerProfile.Snapshot syntheticSnapshot(int index, RpgClass cls, SkillTree tree) {
        Random rnd = new Random(index);
        var unlocked = new java.util.HashSet<String>();
        if (tree != null) {
            for (SkillTree.Skill skill : tree.forClass(cls.id())) {
                if (rnd.nextBoolean()) {
                    unlocked.add(skill.id());
                }
            }
        }
        var allocated = new EnumMap<PrimaryAttribute, Integer>(PrimaryAttribute.class);
        for (PrimaryAttribute a : PrimaryAttribute.values()) {
            allocated.put(a, rnd.nextInt(20));
        }
        int level = 1 + rnd.nextInt(cls.maxLevel());
        return new PlayerProfile.Snapshot(new UUID(0L, index), "bench" + index, cls.id(), level,
                0L, 0, 0, allocated, unlocked);
    }
}
