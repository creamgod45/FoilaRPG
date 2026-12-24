package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v2（b9a9594）：六大基礎屬性與未分配屬性點（欄位以 attr_ 前綴，避開 PostgreSQL 保留字）。
 * 已發布，內容不可修改。原本以迴圈產生，這裡逐條列出，SQL 與原本完全相同。
 */
public final class V2PrimaryAttributes extends Migration {

    @Override
    public int version() {
        return 2;
    }

    @Override
    public String description() {
        return "foila_player 加入 attribute_points 與六大屬性欄位 attr_*";
    }

    @Override
    public List<String> up() {
        return List.of(
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attribute_points INT NOT NULL DEFAULT 0",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_str INT NOT NULL DEFAULT 0",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_vit INT NOT NULL DEFAULT 0",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_agi INT NOT NULL DEFAULT 0",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_dex INT NOT NULL DEFAULT 0",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_int INT NOT NULL DEFAULT 0",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS attr_luk INT NOT NULL DEFAULT 0");
    }

    @Override
    public List<String> down() {
        return List.of(
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attr_luk",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attr_int",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attr_dex",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attr_agi",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attr_vit",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attr_str",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS attribute_points");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_player");
    }

    @Override
    public boolean downLosesData() {
        return true;
    }

    @Override
    public String downWarning() {
        return "刪除 foila_player 的 attribute_points 與 attr_* 欄位：所有玩家已分配與未分配的屬性點都會消失";
    }
}
