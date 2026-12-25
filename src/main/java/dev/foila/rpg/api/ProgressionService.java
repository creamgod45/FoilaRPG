package dev.foila.rpg.api;

import java.util.UUID;

/**
 * 等級與經驗的共用介面。FoilaRPG 啟用時註冊到 Bukkit 的 ServicesManager。
 *
 * <p>經驗一律記到玩家「目前所在世界」的進度群組（RPG 世界與末日城市各一份，見 world-modes.progression）。
 * 沒有編譯期相依的插件（CityGen）以類別名稱 {@code dev.foila.rpg.api.ProgressionService} 從 FoilaRPG 的類別載入器取得，
 * 再用反射呼叫；方法只用 {@code UUID}／{@code long}／{@code String}／{@code int}，名稱與參數維持穩定。
 * 所有方法都可以在任何執行緒呼叫。
 */
public interface ProgressionService {

    /**
     * 給線上玩家經驗（記到他目前所在世界的進度群組；升級訊息與屬性套用由 FoilaRPG 處理）。
     *
     * @param reason 來源，寫進 log，例如 {@code citygen:extraction}
     * @return true = 已給；false = 玩家不在線、資料還沒載入或 amount 不大於 0
     */
    boolean grantXp(UUID player, long amount, String reason);

    /** 玩家目前所在世界的等級；不在線或資料還沒載入時 0。 */
    int level(UUID player);

    /** 玩家目前的進度群組（例如 rpg、city）；不在線或資料還沒載入時空字串。 */
    String progressionGroup(UUID player);
}
