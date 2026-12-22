package dev.foila.rpg.command;

import dev.foila.rpg.economy.CurrencyDef;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.EconomyStore;
import dev.foila.rpg.economy.LedgerEntry;
import dev.foila.rpg.economy.TxResult;
import dev.foila.rpg.economy.WorldGroupCurrencyResolver;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

class PayCommandTest {

    @Test
    void amountsAcceptAtMostTwoDecimalsAndMustBePositive() {
        Assertions.assertEquals(Optional.of(1050L), PayCommand.parseAmount("10.5"));
        Assertions.assertEquals(Optional.of(1L), PayCommand.parseAmount("0.01"));
        Assertions.assertEquals(Optional.of(100000L), PayCommand.parseAmount("1e3"));
        Assertions.assertTrue(PayCommand.parseAmount("0.001").isEmpty());
        Assertions.assertTrue(PayCommand.parseAmount("0").isEmpty());
        Assertions.assertTrue(PayCommand.parseAmount("-5").isEmpty());
        Assertions.assertTrue(PayCommand.parseAmount("abc").isEmpty());
    }

    @Test
    void payBetweenWorldGroupsWithDifferentCurrenciesIsRefused() throws Exception {
        Map<UUID, String> worlds = new ConcurrentHashMap<>();
        WorldGroupCurrencyResolver resolver = new WorldGroupCurrencyResolver(
                w -> w.equals("city") ? "city" : "rpg", Set.of("rpg", "city"), "rpg",
                id -> Optional.ofNullable(worlds.get(id)));
        EconomyStore store = new EconomyStore() {
            @Override
            public CompletableFuture<OptionalLong> loadBalance(UUID player) {
                return CompletableFuture.completedFuture(OptionalLong.empty());
            }

            @Override
            public CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries) {
                return CompletableFuture.completedFuture(null);
            }
        };
        EconomyService eco = new EconomyService(store, Executors.newSingleThreadScheduledExecutor(), 5,
                List.of(new CurrencyDef("rpg", "金幣", "金幣", 1000), new CurrencyDef("city", "城市幣", "城市幣", 1000)),
                resolver, Logger.getLogger("test"));
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        eco.load(a).get(5, TimeUnit.SECONDS);
        eco.load(b).get(5, TimeUnit.SECONDS);

        worlds.put(a, "world");
        worlds.put(b, "city");
        TxResult refused = PayCommand.pay(eco, a, b, 100);
        Assertions.assertEquals(TxResult.Status.CURRENCY_MISMATCH, refused.status());
        Assertions.assertEquals(1000L, eco.balance(a, "rpg").getAsLong());
        Assertions.assertEquals(1000L, eco.balance(b, "city").getAsLong());

        worlds.put(b, "world_nether");
        Assertions.assertTrue(PayCommand.pay(eco, a, b, 100).ok());
        Assertions.assertEquals(900L, eco.balance(a, "rpg").getAsLong());
        Assertions.assertEquals(1100L, eco.balance(b, "rpg").getAsLong());
        Assertions.assertEquals(1000L, eco.balance(b, "city").getAsLong());
    }
}
