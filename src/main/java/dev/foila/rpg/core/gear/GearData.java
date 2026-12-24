package dev.foila.rpg.core.gear;

import dev.foila.rpg.core.StatModifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 一件裝備的資料（存在物品的 PersistentDataContainer）。
 *
 * @param template 樣板 id
 * @param rarity   稀有度 id
 * @param affixes  抽到的詞綴（已含數值）
 * @param enhance  強化等級 +0 到 +10
 * @param serial   物品序號（之後做防複製檢查用）
 */
public record GearData(String template, String rarity, List<Affix> affixes, int enhance, UUID serial) {

    /** 抽到的一條詞綴。 */
    public record Affix(String id, String stat, StatModifier.Operation op, double amount) {
        public StatModifier modifier(double scale) {
            return new StatModifier(stat, op, amount * scale);
        }
    }

    public GearData {
        affixes = List.copyOf(affixes);
        if (enhance < 0) {
            throw new IllegalArgumentException("enhance 不可為負數");
        }
    }

    public GearData withEnhance(int level) {
        return new GearData(template, rarity, affixes, level, serial);
    }

    /** 詞綴編碼：id,stat,op,amount;id,stat,op,amount（id 與 stat 只有英數與底線）。 */
    public String encodeAffixes() {
        List<String> parts = new ArrayList<>();
        for (Affix a : affixes) {
            parts.add(a.id() + "," + a.stat() + "," + a.op().name().toLowerCase(Locale.ROOT) + ","
                    + Double.toString(a.amount()));
        }
        return String.join(";", parts);
    }

    public static List<Affix> decodeAffixes(String raw) {
        List<Affix> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split(";")) {
            String[] f = part.split(",");
            if (f.length != 4) {
                continue;
            }
            try {
                out.add(new Affix(f[0], f[1], StatModifier.Operation.parse(f[2]), Double.parseDouble(f[3])));
            } catch (IllegalArgumentException ex) {
                // 壞掉的詞綴略過，不讓整件裝備失效
            }
        }
        return out;
    }

    /**
     * 這件裝備的全部屬性修飾：樣板固定屬性與詞綴，乘上強化倍率 (1 + 每級加成 × 強化等級)。
     */
    public List<StatModifier> modifiers(GearTemplate t, double bonusPerLevel) {
        double scale = 1.0 + bonusPerLevel * enhance;
        List<StatModifier> out = new ArrayList<>();
        for (StatModifier m : t.base()) {
            out.add(new StatModifier(m.stat(), m.operation(), m.amount() * scale));
        }
        for (Affix a : affixes) {
            try {
                out.add(a.modifier(scale));
            } catch (IllegalArgumentException ex) {
                // 屬性名稱已不存在（設定改過）：略過
            }
        }
        return out;
    }
}
