package dev.foila.rpg.storage.migration;

import java.util.List;

/**
 * v8：主動技能與公會基礎。
 * <ul>
 *   <li>{@code foila_player.skill_loadout}：技能列（技能模式的快捷欄 1 到 4），以逗號分隔的技能 id，空格是空字串。</li>
 *   <li>{@code foila_player.skill_resets}：技能樹重置次數（重置費用隨次數上升）。</li>
 *   <li>{@code foila_guild}、{@code foila_guild_member}、{@code foila_guild_rank_perm}：公會、成員、各階級權限。</li>
 *   <li>{@code foila_guild_ledger}：公會資金的每一筆存提與花費（解散後保留，供稽核）。</li>
 * </ul>
 * 已發布後內容不可修改。
 */
public final class V8SkillLoadoutAndGuilds extends Migration {

    @Override
    public int version() {
        return 8;
    }

    @Override
    public String description() {
        return "主動技能的技能列與重置次數；公會、成員、階級權限與公會資金流水帳";
    }

    @Override
    public List<String> up() {
        return List.of(
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS skill_loadout VARCHAR(512) NOT NULL DEFAULT ''",
                "ALTER TABLE foila_player ADD COLUMN IF NOT EXISTS skill_resets INTEGER NOT NULL DEFAULT 0",
                "CREATE TABLE IF NOT EXISTS foila_guild ("
                        + " id BIGSERIAL PRIMARY KEY,"
                        + " name VARCHAR(32) NOT NULL,"
                        + " name_key VARCHAR(32) NOT NULL,"
                        + " tag VARCHAR(8) NOT NULL,"
                        + " leader UUID NOT NULL,"
                        + " level INTEGER NOT NULL DEFAULT 1,"
                        + " currency VARCHAR(32) NOT NULL,"
                        + " funds_cents BIGINT NOT NULL DEFAULT 0,"
                        + " created_at TIMESTAMPTZ NOT NULL DEFAULT now(),"
                        + " updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),"
                        + " CONSTRAINT foila_guild_name_key_unique UNIQUE (name_key),"
                        + " CONSTRAINT foila_guild_funds_non_negative CHECK (funds_cents >= 0))",
                "CREATE TABLE IF NOT EXISTS foila_guild_member ("
                        + " uuid UUID PRIMARY KEY,"
                        + " guild_id BIGINT NOT NULL REFERENCES foila_guild (id) ON DELETE CASCADE,"
                        + " name VARCHAR(16) NOT NULL,"
                        + " rank VARCHAR(16) NOT NULL,"
                        + " contribution BIGINT NOT NULL DEFAULT 0,"
                        + " joined_at TIMESTAMPTZ NOT NULL DEFAULT now())",
                "CREATE INDEX IF NOT EXISTS foila_guild_member_guild ON foila_guild_member (guild_id)",
                "CREATE TABLE IF NOT EXISTS foila_guild_rank_perm ("
                        + " guild_id BIGINT NOT NULL REFERENCES foila_guild (id) ON DELETE CASCADE,"
                        + " rank VARCHAR(16) NOT NULL,"
                        + " perms INTEGER NOT NULL,"
                        + " PRIMARY KEY (guild_id, rank))",
                "CREATE TABLE IF NOT EXISTS foila_guild_ledger ("
                        + " id BIGSERIAL PRIMARY KEY,"
                        + " guild_id BIGINT NOT NULL,"
                        + " actor UUID,"
                        + " kind VARCHAR(16) NOT NULL,"
                        + " amount_cents BIGINT NOT NULL,"
                        + " balance_after_cents BIGINT NOT NULL,"
                        + " note VARCHAR(128) NOT NULL DEFAULT '',"
                        + " created_at TIMESTAMPTZ NOT NULL DEFAULT now())",
                "CREATE INDEX IF NOT EXISTS foila_guild_ledger_guild_time ON foila_guild_ledger (guild_id, created_at)",
                "CREATE INDEX IF NOT EXISTS foila_guild_ledger_actor_time ON foila_guild_ledger (actor, created_at)");
    }

    @Override
    public List<String> down() {
        return List.of(
                "DROP TABLE IF EXISTS foila_guild_ledger",
                "DROP TABLE IF EXISTS foila_guild_rank_perm",
                "DROP TABLE IF EXISTS foila_guild_member",
                "DROP TABLE IF EXISTS foila_guild",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS skill_resets",
                "ALTER TABLE foila_player DROP COLUMN IF EXISTS skill_loadout");
    }

    @Override
    public List<String> backupTables() {
        return List.of("foila_player", "foila_guild", "foila_guild_member", "foila_guild_rank_perm",
                "foila_guild_ledger");
    }

    @Override
    public boolean downLosesData() {
        return true;
    }

    @Override
    public String downWarning() {
        return "所有公會、成員、公會資金與流水帳會被刪除（公會資金不會退回給玩家），玩家的技能列與技能重置次數也會清掉";
    }
}
