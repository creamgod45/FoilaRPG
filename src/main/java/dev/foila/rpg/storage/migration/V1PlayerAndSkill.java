package dev.foila.rpg.storage.migration;

import java.util.List;

/** v1（b9a9594）：玩家主表與已解鎖技能表。已發布，內容不可修改。 */
public final class V1PlayerAndSkill extends Migration {

    @Override
    public int version() {
        return 1;
    }

    @Override
    public String description() {
        return "玩家主表 foila_player 與技能表 foila_player_skill";
    }

    @Override
    public List<String> up() {
        return List.of(
                """
                CREATE TABLE IF NOT EXISTS foila_player (
                    uuid UUID PRIMARY KEY,
                    name VARCHAR(32) NOT NULL,
                    class_id VARCHAR(32),
                    level INT NOT NULL,
                    xp BIGINT NOT NULL,
                    skill_points INT NOT NULL,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                )""",
                """
                CREATE TABLE IF NOT EXISTS foila_player_skill (
                    uuid UUID NOT NULL REFERENCES foila_player(uuid) ON DELETE CASCADE,
                    skill_id VARCHAR(64) NOT NULL,
                    PRIMARY KEY (uuid, skill_id)
                )""");
    }

    @Override
    public List<String> down() {
        return List.of(
                "DROP TABLE IF EXISTS foila_player_skill",
                "DROP TABLE IF EXISTS foila_player");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_player", "foila_player_skill");
    }

    @Override
    public boolean downLosesData() {
        return true;
    }

    @Override
    public String downWarning() {
        return "刪除 foila_player 與 foila_player_skill：所有玩家的職業、等級、經驗、技能都會消失";
    }
}
