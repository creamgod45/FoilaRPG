package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v7：依世界群組分開貨幣。{@code foila_economy_account} 與 {@code foila_economy_ledger} 加上 {@code currency}
 * （貨幣代號 = 世界群組，例如 rpg、city）；帳戶的主鍵從 (uuid) 改為 (uuid, currency)，
 * 每位玩家每種貨幣各一列，帳本也各自連續。
 *
 * <p>既有資料（分貨幣前只有一種貨幣）全部標成 {@code rpg}（冷兵器世界），之後不再有預設值：
 * 程式寫入時一定指定貨幣。已發布後內容不可修改。
 */
public final class V7CurrencyPerWorldGroup extends Migration {

    @Override
    public int version() {
        return 7;
    }

    @Override
    public String description() {
        return "經濟依世界群組分開貨幣：帳戶與交易紀錄加上 currency，帳戶主鍵改為 (uuid, currency)，既有資料歸 rpg";
    }

    @Override
    public List<String> up() {
        return List.of(
                "ALTER TABLE foila_economy_account ADD COLUMN IF NOT EXISTS currency VARCHAR(32) NOT NULL DEFAULT 'rpg'",
                "ALTER TABLE foila_economy_account ALTER COLUMN currency DROP DEFAULT",
                "ALTER TABLE foila_economy_account DROP CONSTRAINT IF EXISTS foila_economy_account_pkey",
                "ALTER TABLE foila_economy_account ADD CONSTRAINT foila_economy_account_pkey PRIMARY KEY (uuid, currency)",
                "ALTER TABLE foila_economy_ledger ADD COLUMN IF NOT EXISTS currency VARCHAR(32) NOT NULL DEFAULT 'rpg'",
                "ALTER TABLE foila_economy_ledger ALTER COLUMN currency DROP DEFAULT",
                "CREATE INDEX IF NOT EXISTS foila_economy_ledger_uuid_currency_time"
                        + " ON foila_economy_ledger (uuid, currency, created_at)");
    }

    /** 回到單一貨幣：rpg 以外的貨幣（例如 city）的餘額與交易紀錄會被刪除。 */
    @Override
    public List<String> down() {
        return List.of(
                "DELETE FROM foila_economy_ledger WHERE currency <> 'rpg'",
                "DELETE FROM foila_economy_account WHERE currency <> 'rpg'",
                "DROP INDEX IF EXISTS foila_economy_ledger_uuid_currency_time",
                "ALTER TABLE foila_economy_ledger DROP COLUMN currency",
                "ALTER TABLE foila_economy_account DROP CONSTRAINT foila_economy_account_pkey",
                "ALTER TABLE foila_economy_account DROP COLUMN currency",
                "ALTER TABLE foila_economy_account ADD CONSTRAINT foila_economy_account_pkey PRIMARY KEY (uuid)");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_economy_account", "foila_economy_ledger");
    }

    @Override
    public boolean downLosesData() {
        return true;
    }

    @Override
    public String downWarning() {
        return "rpg 以外的貨幣（例如 city）的所有餘額與交易紀錄會被刪除，只剩冷兵器世界（rpg）那一份";
    }
}
