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
 *
 * <h2>貨幣</h2>
 * 每個世界群組各有一種貨幣（例如 rpg、city），彼此不能互換。不帶貨幣的方法使用玩家<b>目前所在世界</b>的貨幣；
 * 呼叫端知道交易屬於哪個世界時，請用帶貨幣代號的版本（{@link #currencyOfWorld} 可把世界名稱換成代號）。
 */
public interface EconomyBridge {

    /** 玩家目前所在世界的貨幣餘額（分）。玩家帳戶未載入時回傳 empty。 */
    OptionalLong balance(UUID player);

    /**
     * 入帳到玩家目前所在世界的貨幣。金額必須為正數。
     *
     * @param reason       原因，超過 64 字元會被截斷
     * @param sourcePlugin 呼叫的插件名稱，超過 64 字元會被截斷
     */
    TxResult deposit(UUID player, long amountCents, String reason, String sourcePlugin);

    /**
     * 從玩家目前所在世界的貨幣出帳。金額必須為正數；餘額不足時不做任何變動。
     *
     * @param reason       原因，超過 64 字元會被截斷
     * @param sourcePlugin 呼叫的插件名稱，超過 64 字元會被截斷
     */
    TxResult withdraw(UUID player, long amountCents, String reason, String sourcePlugin);

    /** 指定貨幣的餘額（分）。帳戶未載入或沒有這種貨幣時回傳 empty。 */
    OptionalLong balance(UUID player, String currency);

    /** 入帳到指定貨幣。 */
    TxResult deposit(UUID player, String currency, long amountCents, String reason, String sourcePlugin);

    /** 從指定貨幣出帳。 */
    TxResult withdraw(UUID player, String currency, long amountCents, String reason, String sourcePlugin);

    /** 玩家目前使用的貨幣代號。 */
    String currencyOf(UUID player);

    /** 世界所屬的貨幣代號。 */
    String currencyOfWorld(String worldName);

    /**
     * 確保玩家的帳戶已載入；離線玩家會從資料庫讀取，<b>可能阻塞呼叫端</b>（最多幾秒）。
     * 給需要對離線玩家付款或扣款的整合（例如 Vault）使用。預設實作只回報是否已載入。
     */
    default boolean ensureLoaded(UUID player) {
        return balance(player).isPresent();
    }
}
