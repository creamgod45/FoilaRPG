package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v4（e47f63c 新增時是 v3，f048777 合併時改為 v4，614e797 再加入 tx_id）：經濟餘額快照與交易紀錄。
 * 金額以「分」為單位的 BIGINT 儲存；tx_id 唯一，重試寫入時用來辨識已寫入的紀錄，避免重複。
 * 已發布，內容不可修改（以 614e797 的定義為準）。
 *
 * <p>在 f048777 或 e47f63c 的建置上跑過的資料庫，經濟資料表沒有 tx_id，
 * 而且這一步的 {@code CREATE TABLE IF NOT EXISTS} 不會改既有的表；由 {@link V5RepairRevisionAndTxId} 補上。
 */
public final class V4Economy extends Migration {

    @Override
    public int version() {
        return 4;
    }

    @Override
    public String description() {
        return "經濟資料表 foila_economy_account（餘額）與 foila_economy_ledger（交易紀錄）";
    }

    @Override
    public List<String> up() {
        return List.of(
                """
                CREATE TABLE IF NOT EXISTS foila_economy_account (
                    uuid UUID PRIMARY KEY,
                    balance_cents BIGINT NOT NULL CHECK (balance_cents >= 0),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )""",
                """
                CREATE TABLE IF NOT EXISTS foila_economy_ledger (
                    id BIGSERIAL PRIMARY KEY,
                    tx_id UUID NOT NULL UNIQUE,
                    uuid UUID NOT NULL,
                    amount_cents BIGINT NOT NULL,
                    balance_after_cents BIGINT NOT NULL,
                    reason VARCHAR(64) NOT NULL,
                    source_plugin VARCHAR(64) NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL
                )""",
                "CREATE INDEX IF NOT EXISTS foila_economy_ledger_uuid_time ON foila_economy_ledger (uuid, created_at)");
    }

    @Override
    public List<String> down() {
        return List.of(
                "DROP TABLE IF EXISTS foila_economy_ledger",
                "DROP TABLE IF EXISTS foila_economy_account");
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
        return "刪除 foila_economy_account 與 foila_economy_ledger：所有玩家的餘額與交易紀錄都會消失";
    }
}
