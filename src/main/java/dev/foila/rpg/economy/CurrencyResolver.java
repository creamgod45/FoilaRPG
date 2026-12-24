package dev.foila.rpg.economy;

import java.util.UUID;

/** 決定一筆交易用哪種貨幣。實作必須可以在任何執行緒呼叫、不阻塞。 */
public interface CurrencyResolver {

    /** 玩家目前的貨幣：線上用目前所在世界；離線用最後所在的世界；都沒有就用預設貨幣。 */
    String currencyOf(UUID player);

    /** 世界所屬的貨幣（世界群組有同名貨幣就用它，否則用預設貨幣）。 */
    String currencyOfWorld(String worldName);

    /** 單一貨幣（測試或舊行為）：一律回傳同一個代號。 */
    static CurrencyResolver fixed(String currency) {
        return new CurrencyResolver() {
            @Override
            public String currencyOf(UUID player) {
                return currency;
            }

            @Override
            public String currencyOfWorld(String worldName) {
                return currency;
            }
        };
    }
}
