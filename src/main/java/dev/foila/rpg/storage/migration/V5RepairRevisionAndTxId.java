package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v5：防禦性修補 v3 撞號與 v4 被修改造成的結構漂移。每一條都冪等，不論資料庫從哪個提交升上來，
 * 結果都與全新安裝相同：
 * <ul>
 *   <li>e47f63c（v3 = 經濟資料表）升上來：缺 {@code foila_player.revision}，ledger 也缺 {@code tx_id}。</li>
 *   <li>f048777（v4 = 沒有 tx_id 的經濟資料表）升上來：缺 ledger 的 {@code tx_id}。</li>
 *   <li>main（v3 = revision）或全新安裝：什麼都不缺，這一步不改任何東西。</li>
 * </ul>
 * 既有的交易紀錄沒有 tx_id，補上隨機值（gen_random_uuid，PostgreSQL 13 起內建）；這些紀錄都已寫入，
 * 新的 tx_id 只用來滿足 NOT NULL 與唯一約束，不會與之後的交易衝突。唯一約束使用與全新安裝相同的名稱，
 * 讓最終結構完全一致。已發布後內容不可修改。
 */
public final class V5RepairRevisionAndTxId extends Migration {

    @Override
    public int version() {
        return 5;
    }

    @Override
    public String description() {
        return "修補結構漂移：補上可能缺少的 foila_player.revision 與 foila_economy_ledger.tx_id（含 NOT NULL、唯一約束）";
    }

    @Override
    public List<String> up() {
        return List.of(
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS revision BIGINT NOT NULL DEFAULT 0",
                "UPDATE foila_player SET revision = 0 WHERE revision IS NULL",
                "ALTER TABLE foila_player ALTER COLUMN revision SET DEFAULT 0",
                "ALTER TABLE foila_player ALTER COLUMN revision SET NOT NULL",
                "ALTER TABLE foila_economy_ledger ADD COLUMN IF NOT EXISTS tx_id UUID",
                "UPDATE foila_economy_ledger SET tx_id = gen_random_uuid() WHERE tx_id IS NULL",
                "ALTER TABLE foila_economy_ledger ALTER COLUMN tx_id SET NOT NULL",
                """
                DO $$
                BEGIN
                    IF NOT EXISTS (
                        SELECT 1 FROM pg_constraint
                        WHERE conrelid = 'foila_economy_ledger'::regclass
                          AND conname = 'foila_economy_ledger_tx_id_key'
                    ) THEN
                        ALTER TABLE foila_economy_ledger
                            ADD CONSTRAINT foila_economy_ledger_tx_id_key UNIQUE (tx_id);
                    END IF;
                END
                $$""");
    }

    /**
     * 回退到 v4 不需要改結構：v5 補上的欄位與約束本來就屬於 v3 與 v4（614e797）的定義，
     * 回退後的結構就是正確的 v4。真正移除 revision 或 tx_id 要繼續回退 v4、v3。
     */
    @Override
    public List<String> down() {
        return List.of();
    }

    @Override
    public List<String> backupTables() {
        return List.of();
    }

    @Override
    public boolean downLosesData() {
        return false;
    }
}
