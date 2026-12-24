package dev.foila.rpg.core.gear;

/**
 * 稀有度（設計文件「裝備」：普通、優良、稀有、史詩、傳說；稀有以上帶 1 到 4 條隨機詞綴）。
 *
 * @param id         設定檔 id（common、uncommon、rare、epic、legendary）
 * @param name       顯示名稱
 * @param color      名稱顏色（Adventure 具名顏色，例如 gold、light_purple）
 * @param minAffixes 最少詞綴數
 * @param maxAffixes 最多詞綴數
 * @param weight     隨機掉落時的權重
 * @param order      排序（越大越稀有）
 */
public record GearRarity(String id, String name, String color, int minAffixes, int maxAffixes, int weight, int order) {
    public GearRarity {
        if (minAffixes < 0 || maxAffixes < minAffixes || maxAffixes > 8) {
            throw new IllegalArgumentException("稀有度 " + id + " 的詞綴數需 0 ≤ min ≤ max ≤ 8");
        }
        if (weight < 0) {
            throw new IllegalArgumentException("稀有度 " + id + " 的 weight 不可為負數");
        }
    }
}
