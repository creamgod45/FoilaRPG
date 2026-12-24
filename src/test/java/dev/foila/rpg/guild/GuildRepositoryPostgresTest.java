package dev.foila.rpg.guild;

import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.guild.Guild;
import dev.foila.rpg.core.guild.GuildPerm;
import dev.foila.rpg.core.guild.GuildRank;
import dev.foila.rpg.storage.Database;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.sql.PreparedStatement;
import java.util.EnumSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 公會資料表（v8）的交易與流水帳。只在設定 FOILA_TEST_DB_URL 時執行。 */
class GuildRepositoryPostgresTest {

    private static Database db;
    private static GuildRepository repo;
    private static final String NAME = "測試公會" + (System.nanoTime() % 100000);

    @BeforeAll
    static void open() throws Exception {
        String url = System.getenv("FOILA_TEST_DB_URL");
        Assumptions.assumeTrue(url != null && !url.isBlank(), "未設定 FOILA_TEST_DB_URL，略過 PostgreSQL 測試");
        db = new Database(new Settings.DbSettings(url,
                System.getenv().getOrDefault("FOILA_TEST_DB_USER", "postgres"),
                System.getenv().getOrDefault("FOILA_TEST_DB_PASSWORD", ""),
                4, 1, 5000, 10000, 30000, 4));
        db.migrator().setBackupStore(new dev.foila.rpg.storage.migration.DbBackupStore(
                java.nio.file.Files.createTempDirectory("foila-db-backup")));
        db.open();
        repo = new GuildRepository(db);
    }

    @AfterAll
    static void close() throws Exception {
        if (db == null) {
            return;
        }
        db.run(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM foila_guild WHERE name LIKE '測試公會%'")) {
                return ps.executeUpdate();
            }
        }).get(10, TimeUnit.SECONDS);
        db.close();
    }

    private static <T> T get(java.util.concurrent.CompletableFuture<T> f) throws Exception {
        return f.get(20, TimeUnit.SECONDS);
    }

    @Test
    void lifecycleWithLedger() throws Exception {
        UUID leader = UUID.randomUUID();
        UUID officer = UUID.randomUUID();
        GuildRepository.Result created = get(repo.create(NAME, "TST", leader, "Leader", "rpg"));
        Assertions.assertTrue(created.ok(), created.status().toString());
        Guild g = created.guild().orElseThrow();
        Assertions.assertEquals(GuildRank.LEADER, g.member(leader).orElseThrow().rank());
        Assertions.assertEquals(GuildRepository.Status.NAME_TAKEN,
                get(repo.create(NAME.toUpperCase(), "TS2", UUID.randomUUID(), "x", "rpg")).status());
        Assertions.assertEquals(GuildRepository.Status.ALREADY_IN_GUILD,
                get(repo.create(NAME + "b", "TS3", leader, "Leader", "rpg")).status());

        Assertions.assertTrue(get(repo.addMember(g.id(), officer, "Officer", GuildRank.RECRUIT, 20)).ok());
        Assertions.assertEquals(GuildRepository.Status.FULL,
                get(repo.addMember(g.id(), UUID.randomUUID(), "Third", GuildRank.RECRUIT, 2)).status());
        Assertions.assertTrue(get(repo.setRank(g.id(), officer, GuildRank.OFFICER)).ok());

        GuildRepository.Result dep = get(repo.deposit(g.id(), officer, 100_000, 1000));
        Assertions.assertEquals(100_000L, dep.guild().orElseThrow().fundsCents());
        Assertions.assertEquals(1000L, dep.guild().orElseThrow().member(officer).orElseThrow().contribution());

        Assertions.assertTrue(get(repo.withdraw(g.id(), officer, 30_000, today -> 50_000 - today)).ok());
        Assertions.assertEquals(GuildRepository.Status.DAILY_LIMIT,
                get(repo.withdraw(g.id(), officer, 30_000, today -> 50_000 - today)).status(), "今天已提 300 元");
        Assertions.assertEquals(GuildRepository.Status.INSUFFICIENT_FUNDS,
                get(repo.withdraw(g.id(), leader, 1_000_000, today -> Long.MAX_VALUE)).status());

        Assertions.assertEquals(GuildRepository.Status.NOT_ENOUGH_CONTRIBUTION,
                get(repo.upgrade(g.id(), leader, 1, 10_000, 5000)).status());
        GuildRepository.Result up = get(repo.upgrade(g.id(), leader, 1, 10_000, 500));
        Assertions.assertEquals(2, up.guild().orElseThrow().level());
        Assertions.assertEquals(60_000L, up.guild().orElseThrow().fundsCents());
        Assertions.assertEquals(GuildRepository.Status.LEVEL_CHANGED,
                get(repo.upgrade(g.id(), leader, 1, 10_000, 500)).status(), "兩人同時升級只算一次");

        Guild permed = get(repo.setPerms(g.id(), GuildRank.OFFICER, EnumSet.of(GuildPerm.INVITE))).guild().orElseThrow();
        Assertions.assertFalse(permed.can(officer, GuildPerm.WITHDRAW));

        Guild moved = get(repo.transferLeader(g.id(), leader, officer)).guild().orElseThrow();
        Assertions.assertEquals(officer, moved.leader());
        Assertions.assertEquals(GuildRank.VICE, moved.member(leader).orElseThrow().rank());

        Assertions.assertTrue(get(repo.loadAll()).stream().anyMatch(x -> x.id() == g.id()));
        var rows = get(repo.ledger(g.id(), 50));
        Assertions.assertEquals(java.util.List.of("leader", "upgrade", "withdraw", "deposit", "create"),
                rows.stream().map(GuildRepository.LedgerRow::kind).toList());

        GuildRepository.Result gone = get(repo.disband(g.id(), officer));
        Assertions.assertEquals(60_000L, gone.amountCents(), "解散時回傳剩餘資金");
        Assertions.assertTrue(get(repo.loadAll()).stream().noneMatch(x -> x.id() == g.id()));
        Assertions.assertEquals("disband", get(repo.ledger(g.id(), 1)).get(0).kind(), "流水帳保留");
        Assertions.assertTrue(get(repo.create(NAME + "c", "TS4", leader, "Leader", "rpg")).ok(), "解散後可以再建");
    }
}
