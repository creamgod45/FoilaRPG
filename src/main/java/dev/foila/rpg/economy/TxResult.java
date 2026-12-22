package dev.foila.rpg.economy;

/**
 * 交易結果。{@code balanceCents} 是交易後（失敗時則是目前）的餘額，單位為分。
 */
public record TxResult(Status status, long balanceCents) {

    public enum Status {
        /** 成功，餘額已更新（寫入資料庫在背景進行）。 */
        OK,
        /** 餘額不足，未做任何變動。 */
        INSUFFICIENT_FUNDS,
        /** 玩家的帳戶尚未載入（尚未上線或載入中）。 */
        ACCOUNT_NOT_LOADED,
        /** 金額為零或負數（一般交易須為正數）。 */
        INVALID_AMOUNT,
        /** 餘額會超出 long 範圍。 */
        OVERFLOW,
        /** 沒有設定這種貨幣。 */
        UNKNOWN_CURRENCY,
        /** 轉帳的兩人不在同一種貨幣的世界群組（貨幣不能互換）。 */
        CURRENCY_MISMATCH,
        /** 不能轉帳給自己。 */
        SAME_ACCOUNT
    }

    public boolean ok() {
        return status == Status.OK;
    }
}
