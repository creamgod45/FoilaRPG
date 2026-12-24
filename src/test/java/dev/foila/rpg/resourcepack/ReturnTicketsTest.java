package dev.foila.rpg.resourcepack;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class ReturnTicketsTest {

    final UUID player = UUID.randomUUID();
    final UUID world = UUID.randomUUID();

    @Test
    void returnOpensOnlyAfterLoadingAndExpires() {
        ReturnTickets<String> t = new ReturnTickets<>();
        Assertions.assertEquals(ReturnTickets.Check.NONE, t.check(player, world, 0));
        t.issue(player, "origin", world);
        Assertions.assertEquals(ReturnTickets.Check.LOADING, t.check(player, world, 1000));
        Assertions.assertTrue(t.open(player, 1000, 300_000));
        Assertions.assertFalse(t.open(player, 2000, 300_000), "只通知一次，也不延長期限");
        Assertions.assertEquals(ReturnTickets.Check.OK, t.check(player, world, 301_000));
        Assertions.assertEquals(ReturnTickets.Check.EXPIRED, t.check(player, world, 301_001));
        Assertions.assertEquals(ReturnTickets.Check.NONE, t.check(player, world, 301_002), "過期後移除");
    }

    @Test
    void oneUseAndSameWorldOnly() {
        ReturnTickets<String> t = new ReturnTickets<>();
        t.issue(player, "origin", world);
        t.open(player, 0, 60_000);
        Assertions.assertEquals(ReturnTickets.Check.OTHER_WORLD, t.check(player, UUID.randomUUID(), 10));
        Assertions.assertEquals(ReturnTickets.Check.OK, t.check(player, world, 10));
        Assertions.assertEquals("origin", t.get(player).orElseThrow().origin());
        t.consume(player);
        Assertions.assertEquals(ReturnTickets.Check.NONE, t.check(player, world, 20));
    }

    @Test
    void openWithoutTicketDoesNothing() {
        Assertions.assertFalse(new ReturnTickets<String>().open(player, 0, 1000));
    }
}
