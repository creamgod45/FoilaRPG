package dev.foila.rpg.world;

import java.util.Map;

/**
 * 一種世界模式的殺怪經驗表（config.yml 的 {@code world-modes.modes.<模式>.kill-xp}）。純資料。
 * 一隻怪只看第一個符合的來源：CityGen 敵對 NPC → MythicMobs → EliteMobs → 原版類型 → default。
 *
 * @param defaultXp     沒列的怪
 * @param types         原版實體類型（大寫，例如 ZOMBIE）→ 經驗
 * @param citygen       CityGen 的敵對 NPC：hostile-patrol（敵對巡邏隊）、hostile-survivor（敵對避難者守衛）
 * @param mythicDefault MythicMobs 的怪（沒在 mythicNames 列名的）
 * @param mythicNames   MythicMobs 內部名稱 → 經驗
 * @param elitePerLevel EliteMobs 精英怪：等級 × 這個數
 * @param eliteMin      EliteMobs 精英怪最少給多少
 */
public record KillXpTable(long defaultXp, Map<String, Long> types, Map<String, Long> citygen, long mythicDefault,
                          Map<String, Long> mythicNames, double elitePerLevel, long eliteMin) {

    public static final String HOSTILE_PATROL = "hostile-patrol";
    public static final String HOSTILE_SURVIVOR = "hostile-survivor";

    public KillXpTable {
        types = Map.copyOf(types);
        citygen = Map.copyOf(citygen);
        mythicNames = Map.copyOf(mythicNames);
    }

    public long ofType(String entityType) {
        return types.getOrDefault(entityType, defaultXp);
    }

    public long ofMythic(String internalName) {
        return internalName == null ? mythicDefault : mythicNames.getOrDefault(internalName, mythicDefault);
    }

    public long ofElite(int level) {
        return Math.max(eliteMin, Math.round(Math.max(0, level) * elitePerLevel));
    }
}
