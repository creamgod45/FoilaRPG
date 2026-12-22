package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v6：依世界群組分開保存的背包（{@code foila_world_inventory}）與提袋（{@code foila_bag}）。
 * <ul>
 *   <li>{@code foila_world_inventory}：一位玩家在每個群組一列，data 是 {@code SnapshotCodec} 格式；
 *       revision 只增不減，寫入時用來擋掉舊快照。</li>
 *   <li>{@code foila_bag}：一個提袋一列，內容只存在這裡（不寫在物品上）。locked_by 是正在使用的玩家，
 *       伺服器重開也保留；data 為 null 代表空提袋；
 *       created_by、last_opened_by 給管理員查詢用。</li>
 * </ul>
 * 已發布後內容不可修改。
 */
public final class V6WorldInventoriesAndBags extends Migration {

    @Override
    public int version() {
        return 6;
    }

    @Override
    public String description() {
        return "依世界群組分割的背包 foila_world_inventory 與提袋 foila_bag";
    }

    @Override
    public List<String> up() {
        return List.of(
                """
                CREATE TABLE IF NOT EXISTS foila_world_inventory (
                    uuid UUID NOT NULL,
                    group_id VARCHAR(32) NOT NULL,
                    revision BIGINT NOT NULL,
                    data BYTEA NOT NULL,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    PRIMARY KEY (uuid, group_id)
                )""",
                """
                CREATE TABLE IF NOT EXISTS foila_bag (
                    bag_id UUID PRIMARY KEY,
                    bag_type VARCHAR(32) NOT NULL,
                    created_by UUID,
                    revision BIGINT NOT NULL DEFAULT 0,
                    data BYTEA,
                    locked_by UUID,
                    locked_at TIMESTAMPTZ,
                    last_opened_by UUID,
                    last_opened_at TIMESTAMPTZ,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )""",
                "CREATE INDEX IF NOT EXISTS foila_bag_locked_by ON foila_bag (locked_by) WHERE locked_by IS NOT NULL",
                "CREATE INDEX IF NOT EXISTS foila_bag_created_by ON foila_bag (created_by)",
                "CREATE INDEX IF NOT EXISTS foila_bag_last_opened_by ON foila_bag (last_opened_by)");
    }

    @Override
    public List<String> down() {
        return List.of(
                "DROP TABLE IF EXISTS foila_bag",
                "DROP TABLE IF EXISTS foila_world_inventory");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_world_inventory", "foila_bag");
    }

    @Override
    public boolean downLosesData() {
        return true;
    }

    @Override
    public String downWarning() {
        return "刪除 foila_world_inventory 與 foila_bag：玩家存在其他世界群組的背包與狀態、所有提袋的內容都會消失"
                + "（只剩玩家身上目前所在群組的那一份）";
    }
}
