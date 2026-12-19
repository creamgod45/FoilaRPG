package dev.foila.rpg.economy;

import java.util.OptionalLong;
import java.util.UUID;

/**
 * FoilaRPG 經濟的公開介面，給其他插件（例如 EliteMobs 的掉落）使用。
 *
 * <p>取得方式：{@code Bukkit.getServicesManager().load(EconomyBridge.class)}。
 *
 * <p>執行緒規則：所有方法都只操作記憶體快取，不做任何資料庫 I/O，因此可以從任何執行緒
 * （包括區域 tick 執行緒）直接呼叫，不會阻塞。寫入資料庫在背景進行。
 *
 * <p>金額一律以「分」（1/100 貨幣單位）表示，例如 1250 = 12.50。
 * 只有已載入的玩家（在線上、資料已讀入）才有餘額；離線玩家的交易會回傳 {@link TxResult.Status#ACCOUNT_NOT_LOADED}。
 */
public interface EconomyBridge {

    /** 玩家目前的餘額（分）。玩家帳戶未載入時回傳 empty。 */
    OptionalLong balance(UUID player);

    /**
     * 入帳。金額必須為正數。
     *
     * @param reason       原因，超過 64 字元會被截斷
     * @param sourcePlugin 呼叫的插件名稱，超過 64 字元會被截斷
     */
    TxResult deposit(UUID player, long amountCents, String reason, String sourcePlugin);

    /**
     * 出帳。金額必須為正數；餘額不足時不做任何變動。
     *
     * @param reason       原因，超過 64 字元會被截斷
     * @param sourcePlugin 呼叫的插件名稱，超過 64 字元會被截斷
     */
    TxResult withdraw(UUID player, long amountCents, String reason, String sourcePlugin);
}
