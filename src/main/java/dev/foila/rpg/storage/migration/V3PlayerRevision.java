package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v3（27890e7，main）：玩家資料版本 revision。upsert 只套用比資料庫中更新的快照，防止舊快照晚到造成回檔。
 * 已發布，內容不可修改。
 *
 * <p>注意：經濟分支的 e47f63c 曾把 v3 用於經濟資料表（版本號撞號）。從那個狀態升上來的資料庫
 * 已記錄 v3，不會執行這一步；缺的 revision 欄位由 {@link V5RepairRevisionAndTxId} 補上。
 */
public final class V3PlayerRevision extends Migration {

    @Override
    public int version() {
        return 3;
    }

    @Override
    public String description() {
        return "foila_player 加入資料版本 revision（防回檔）";
    }

    @Override
    public List<String> up() {
        return List.of("ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS revision BIGINT NOT NULL DEFAULT 0");
    }

    @Override
    public List<String> down() {
        return List.of("ALTER TABLE foila_player DROP COLUMN IF EXISTS revision");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_player");
    }

    /**
     * revision 只是寫入順序的保護，不是玩家可見的資料；重新升級時一律從 0 開始，與第一次升級相同，
     * 所以不視為丟失資料（仍會先備份）。
     */
    @Override
    public boolean downLosesData() {
        return false;
    }
}
