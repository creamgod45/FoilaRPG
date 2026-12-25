package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v9：等級與屬性依進度群組分開（RPG 世界與末日城市各一份）。
 * <ul>
 *   <li>{@code foila_player.prog_group}、{@code foila_player_skill.prog_group}：進度群組，既有資料全部歸 {@code rpg}
 *       （末日城市從 1 級開始）。</li>
 *   <li>主鍵改為 {@code (uuid, prog_group)}，技能表改為 {@code (uuid, prog_group, skill_id)}，
 *       技能表的外鍵改指向 {@code (uuid, prog_group)}。約束名稱寫死，全新安裝與升級的結構相同。</li>
 * </ul>
 * 已發布後內容不可修改。
 */
public final class V9ProgressionPerWorldGroup extends Migration {

    @Override
    public int version() {
        return 9;
    }

    @Override
    public String description() {
        return "等級、經驗、屬性點、職業與技能依進度群組分開（RPG 世界與末日城市各一份；既有資料歸 rpg）";
    }

    @Override
    public List<String> up() {
        return List.of(
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS prog_group VARCHAR(32) NOT NULL DEFAULT 'rpg'",
                "ALTER TABLE foila_player_skill ADD COLUMN IF NOT EXISTS prog_group VARCHAR(32) NOT NULL DEFAULT 'rpg'",
                """
                DO $$
                DECLARE r record;
                BEGIN
                    FOR r IN SELECT conname FROM pg_constraint
                             WHERE conrelid = 'foila_player_skill'::regclass AND contype IN ('f', 'p') LOOP
                        EXECUTE format('ALTER TABLE foila_player_skill DROP CONSTRAINT %I', r.conname);
                    END LOOP;
                    FOR r IN SELECT conname FROM pg_constraint
                             WHERE conrelid = 'foila_player'::regclass AND contype = 'p' LOOP
                        EXECUTE format('ALTER TABLE foila_player DROP CONSTRAINT %I', r.conname);
                    END LOOP;
                END
                $$""",
                "ALTER TABLE foila_player ADD CONSTRAINT foila_player_pkey PRIMARY KEY (uuid, prog_group)",
                "ALTER TABLE foila_player_skill ADD CONSTRAINT foila_player_skill_pkey PRIMARY KEY (uuid, prog_group, skill_id)",
                "ALTER TABLE foila_player_skill ADD CONSTRAINT foila_player_skill_player_fkey"
                        + " FOREIGN KEY (uuid, prog_group) REFERENCES foila_player (uuid, prog_group) ON DELETE CASCADE");
    }

    @Override
    public List<String> down() {
        return List.of(
                "DELETE FROM foila_player WHERE prog_group <> 'rpg'",
                "ALTER TABLE foila_player_skill DROP CONSTRAINT IF EXISTS foila_player_skill_player_fkey",
                "ALTER TABLE foila_player_skill DROP CONSTRAINT IF EXISTS foila_player_skill_pkey",
                "ALTER TABLE foila_player DROP CONSTRAINT IF EXISTS foila_player_pkey",
                "ALTER TABLE foila_player_skill DROP COLUMN IF EXISTS prog_group",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS prog_group",
                "ALTER TABLE foila_player ADD CONSTRAINT foila_player_pkey PRIMARY KEY (uuid)",
                "ALTER TABLE foila_player_skill ADD CONSTRAINT foila_player_skill_pkey PRIMARY KEY (uuid, skill_id)",
                "ALTER TABLE foila_player_skill ADD CONSTRAINT foila_player_skill_uuid_fkey"
                        + " FOREIGN KEY (uuid) REFERENCES foila_player (uuid) ON DELETE CASCADE");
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
        return "rpg 以外的進度群組（例如末日城市）的等級、經驗、屬性點與技能會被刪除，只留下 RPG 世界的資料";
    }
}
