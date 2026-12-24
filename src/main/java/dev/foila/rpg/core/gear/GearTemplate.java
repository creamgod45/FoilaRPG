package dev.foila.rpg.core.gear;

import dev.foila.rpg.core.StatModifier;

import java.util.List;

/**
 * 裝備樣板：外觀、部位、需求等級與固定屬性。稀有度與詞綴在產生時才決定。
 *
 * @param id       樣板 id
 * @param name     基本名稱（實際名稱前面會加上稀有度顏色）
 * @param material 原版物品材質（例如 IRON_SWORD）
 * @param slot     部位
 * @param level    需求等級（角色等級不到時裝備沒有效果）
 * @param base     固定屬性
 * @param modelData 自訂模型資料（資源包用，0 = 不設定）
 */
public record GearTemplate(String id, String name, String material, GearSlot slot, int level,
                           List<StatModifier> base, int modelData) {
    public GearTemplate {
        base = List.copyOf(base);
        if (level < 1) {
            throw new IllegalArgumentException("裝備樣板 " + id + " 的 level 必須 >= 1");
        }
    }
}
