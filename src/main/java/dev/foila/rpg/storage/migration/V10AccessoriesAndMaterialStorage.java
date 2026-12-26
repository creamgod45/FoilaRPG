package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v10：飾品欄與素材倉庫。
 * <ul>
 *   <li>{@code foila_accessory}：戴著的飾品，一位玩家、一個進度群組、一個飾品欄一列，item 是物品的位元組。</li>
 *   <li>{@code foila_material_storage}：素材倉庫，只記每種素材的數量（不可為負）。</li>
 *   <li>{@code foila_material_log}：素材每次增減的紀錄（存入、取出、兌換、管理員），不會自動刪除。</li>
 * </ul>
 * 已發布後內容不可修改。
 */
public final class V10AccessoriesAndMaterialStorage extends Migration {

    @Override
    public int version() {
        return 10;
    }

    @Override
    public String description() {
        return "飾品欄 foila_accessory、素材倉庫 foila_material_storage 與紀錄 foila_material_log";
    }

    @Override
    public List<String> up() {
        return List.of(
                """
                CREATE TABLE IF NOT EXISTS foila_accessory (
                    uuid UUID NOT NULL,
                    grp VARCHAR(32) NOT NULL,
                    slot VARCHAR(32) NOT NULL,
                    item BYTEA NOT NULL,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    PRIMARY KEY (uuid, grp, slot)
                )""",
                """
                CREATE TABLE IF NOT EXISTS foila_material_storage (
                    uuid UUID NOT NULL,
                    grp VARCHAR(32) NOT NULL,
                    material VARCHAR(128) NOT NULL,
                    amount BIGINT NOT NULL CHECK (amount >= 0),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    PRIMARY KEY (uuid, grp, material)
                )""",
                """
                CREATE TABLE IF NOT EXISTS foila_material_log (
                    id BIGSERIAL PRIMARY KEY,
                    uuid UUID NOT NULL,
                    grp VARCHAR(32) NOT NULL,
                    material VARCHAR(128) NOT NULL,
                    delta BIGINT NOT NULL,
                    reason VARCHAR(64) NOT NULL,
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )""",
                "CREATE INDEX IF NOT EXISTS foila_material_log_uuid ON foila_material_log (uuid, created_at)");
    }

    @Override
    public List<String> down() {
        return List.of(
                "DROP TABLE IF EXISTS foila_material_log",
                "DROP TABLE IF EXISTS foila_material_storage",
                "DROP TABLE IF EXISTS foila_accessory");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_accessory", "foila_material_storage", "foila_material_log");
    }

    @Override
    public boolean downLosesData() {
        return true;
    }

    @Override
    public String downWarning() {
        return "刪除 foila_accessory、foila_material_storage、foila_material_log：玩家戴著的飾品與素材倉庫裡的素材都會消失"
                + "（回退前的備份裡還找得到）";
    }
}
