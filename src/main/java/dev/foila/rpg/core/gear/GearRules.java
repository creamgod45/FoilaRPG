package dev.foila.rpg.core.gear;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * 裝備規則（純邏輯）：產生（稀有度與詞綴）、強化（成功率與費用）、修理費用。
 *
 * @param rarities           稀有度（依稀有排序）
 * @param affixes            詞綴池
 * @param templates          裝備樣板
 * @param maxEnhance         強化上限（+10）
 * @param successRates       強化到 +N 的成功率（索引 N-1）
 * @param enhanceCostCents   強化到 +N 的金幣費用（索引 N-1，單位分）
 * @param enhanceMaterial    強化消耗的材料（原版材質）
 * @param materialCounts     強化到 +N 的材料數量（索引 N-1）
 * @param bonusPerLevel      每 +1 強化，裝備所有屬性增加的比例
 * @param repairCentsPerPoint 修理每 1 點耐久的費用（分），再乘上 (1 + 樣板等級 ÷ 10)
 */
public record GearRules(
        List<GearRarity> rarities,
        Map<String, AffixDef> affixes,
        Map<String, GearTemplate> templates,
        int maxEnhance,
        List<Double> successRates,
        List<Long> enhanceCostCents,
        String enhanceMaterial,
        List<Integer> materialCounts,
        double bonusPerLevel,
        long repairCentsPerPoint
) {
    public GearRules {
        rarities = List.copyOf(rarities);
        affixes = Map.copyOf(affixes);
        templates = Map.copyOf(templates);
        successRates = List.copyOf(successRates);
        enhanceCostCents = List.copyOf(enhanceCostCents);
        materialCounts = List.copyOf(materialCounts);
        if (successRates.size() != maxEnhance || enhanceCostCents.size() != maxEnhance
                || materialCounts.size() != maxEnhance) {
            throw new IllegalArgumentException("強化的 success-rates、costs、materials 都要剛好 " + maxEnhance + " 個");
        }
        for (double r : successRates) {
            if (!(r > 0 && r <= 1)) {
                throw new IllegalArgumentException("強化成功率必須介於 0（不含）與 1");
            }
        }
        if (rarities.isEmpty()) {
            throw new IllegalArgumentException("至少要有一個稀有度");
        }
    }

    public Optional<GearRarity> rarity(String id) {
        return rarities.stream().filter(r -> r.id().equals(id)).findFirst();
    }

    /** 依權重抽稀有度。 */
    public GearRarity rollRarity(RandomGenerator rnd) {
        int total = rarities.stream().mapToInt(GearRarity::weight).sum();
        if (total <= 0) {
            return rarities.get(0);
        }
        int pick = rnd.nextInt(total);
        for (GearRarity r : rarities) {
            pick -= r.weight();
            if (pick < 0) {
                return r;
            }
        }
        return rarities.get(rarities.size() - 1);
    }

    /** 產生一件新裝備：抽詞綴數與詞綴（同一件不會抽到重複的詞綴）。 */
    public GearData generate(GearTemplate t, GearRarity rarity, RandomGenerator rnd) {
        int count = rarity.minAffixes() + (rarity.maxAffixes() > rarity.minAffixes()
                ? rnd.nextInt(rarity.maxAffixes() - rarity.minAffixes() + 1) : 0);
        List<AffixDef> pool = new ArrayList<>(affixes.values().stream()
                .filter(a -> a.slots().contains(t.slot()) && a.weight() > 0)
                .sorted((a, b) -> a.id().compareTo(b.id())).toList());
        List<GearData.Affix> picked = new ArrayList<>();
        for (int i = 0; i < count && !pool.isEmpty(); i++) {
            int total = pool.stream().mapToInt(AffixDef::weight).sum();
            int pick = rnd.nextInt(total);
            AffixDef chosen = pool.get(pool.size() - 1);
            for (AffixDef a : pool) {
                pick -= a.weight();
                if (pick < 0) {
                    chosen = a;
                    break;
                }
            }
            pool.remove(chosen);
            picked.add(new GearData.Affix(chosen.id(), chosen.stat(), chosen.op(), chosen.roll(rnd.nextDouble())));
        }
        return new GearData(t.id(), rarity.id(), picked, 0, new UUID(rnd.nextLong(), rnd.nextLong()));
    }

    /** 強化結果。 */
    public enum EnhanceOutcome { SUCCESS, FAILED, MAXED }

    /** 從 current 強化到 current+1 的成功率。 */
    public double successRate(int current) {
        return current >= maxEnhance ? 0 : successRates.get(current);
    }

    public long enhanceCost(int current) {
        return current >= maxEnhance ? 0 : enhanceCostCents.get(current);
    }

    public int materialCount(int current) {
        return current >= maxEnhance ? 0 : materialCounts.get(current);
    }

    /** 擲骰決定強化結果（失敗只扣材料與金幣，裝備不損壞、不降級）。 */
    public EnhanceOutcome enhance(int current, double roll) {
        if (current >= maxEnhance) {
            return EnhanceOutcome.MAXED;
        }
        return roll < successRate(current) ? EnhanceOutcome.SUCCESS : EnhanceOutcome.FAILED;
    }

    /** 修理費用：損耗點數 × 每點費用 × (1 + 樣板等級 ÷ 10)。 */
    public long repairCost(int damage, int templateLevel) {
        if (damage <= 0) {
            return 0;
        }
        return Math.round(damage * (double) repairCentsPerPoint * (1.0 + templateLevel / 10.0));
    }
}
