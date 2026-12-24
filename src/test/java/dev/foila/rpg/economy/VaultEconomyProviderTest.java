package dev.foila.rpg.economy;

import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

class VaultEconomyProviderTest {

    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> daemon(r, "test-db"));

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static ScheduledExecutorService retryTimer() {
        return Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "test-retry"));
    }

    @Test
    void offlinePlayerIsLoadedFromTheDatabaseOnDemand() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(pool);
        UUID id = UUID.randomUUID();
        store.balances.put(id, 250L);
        VaultEconomyProvider vault = vault(store);
        OfflinePlayer op = offline(id);

        Assertions.assertEquals(2.5, vault.getBalance(op), "離線玩家：從資料庫讀出餘額");
        Assertions.assertTrue(vault.hasAccount(op));
        EconomyResponse r = vault.depositPlayer(op, 12.5);
        Assertions.assertEquals(ResponseType.SUCCESS, r.type);
        Assertions.assertEquals(15.0, r.balance);
        Assertions.assertTrue(vault.createPlayerAccount(op));
    }

    @Test
    void depositAndWithdrawFollowVaultResponseRules() throws Exception {
        FakeEconomyStore store = new FakeEconomyStore(pool);
        EconomyService service = new EconomyService(store, retryTimer(), 5, 0, Logger.getLogger("test"));
        UUID id = UUID.randomUUID();
        service.load(id).get(5, TimeUnit.SECONDS);
        VaultEconomyProvider vault = new VaultEconomyProvider(service, "枚", "金幣");
        OfflinePlayer op = offline(id);

        EconomyResponse deposit = vault.depositPlayer(op, 12.5);
        Assertions.assertEquals(ResponseType.SUCCESS, deposit.type);
        Assertions.assertEquals(12.5, deposit.balance);
        Assertions.assertTrue(vault.has(op, 12.5));
        Assertions.assertFalse(vault.has(op, 12.51));

        EconomyResponse tooMuch = vault.withdrawPlayer(op, 20);
        Assertions.assertEquals(ResponseType.FAILURE, tooMuch.type);
        Assertions.assertEquals("餘額不足", tooMuch.errorMessage);
        Assertions.assertEquals(12.5, tooMuch.balance);

        EconomyResponse ok = vault.withdrawPlayer(op, 2.5);
        Assertions.assertEquals(ResponseType.SUCCESS, ok.type);
        Assertions.assertEquals(10.0, vault.getBalance(op));

        Assertions.assertEquals(ResponseType.SUCCESS, vault.withdrawPlayer(op, 0).type);
        Assertions.assertEquals(ResponseType.FAILURE, vault.withdrawPlayer(op, -1).type);
        // 四捨五入後為 0 的負數仍是負數，不可回報成功
        Assertions.assertEquals(ResponseType.FAILURE, vault.withdrawPlayer(op, -0.001).type);
        Assertions.assertEquals(ResponseType.FAILURE, vault.depositPlayer(op, -0.004).type);
        Assertions.assertEquals(ResponseType.FAILURE, vault.depositPlayer(op, Double.NaN).type);

        Assertions.assertEquals("2.50 金幣", vault.format(2.5));
        Assertions.assertEquals("1.00 枚", vault.format(1.0));
        Assertions.assertEquals(2, vault.fractionalDigits());

        service.flushAll().get(5, TimeUnit.SECONDS);
        List<LedgerEntry> rows = store.ledgerOf(id);
        Assertions.assertEquals(List.of("vault-deposit", "vault-withdraw"), rows.stream().map(LedgerEntry::reason).toList());
        Assertions.assertTrue(rows.stream().allMatch(e -> e.sourcePlugin().equals("Vault")));
    }

    @Test
    void bankOperationsAreReportedAsNotImplemented() {
        VaultEconomyProvider vault = vault(new FakeEconomyStore(pool));
        Assertions.assertFalse(vault.hasBankSupport());
        Assertions.assertEquals(ResponseType.NOT_IMPLEMENTED, vault.bankBalance("any").type);
        Assertions.assertEquals(ResponseType.NOT_IMPLEMENTED, vault.createBank("any", "someone").type);
        Assertions.assertTrue(vault.getBanks().isEmpty());
    }

    private VaultEconomyProvider vault(FakeEconomyStore store) {
        EconomyService service = new EconomyService(store, retryTimer(), 5, 0, Logger.getLogger("test"));
        return new VaultEconomyProvider(service, "金幣", "金幣");
    }

    /** 只實作 getUniqueId 的 OfflinePlayer 假物件（測試不需要 Mockito）。 */
    private static OfflinePlayer offline(UUID id) {
        return (OfflinePlayer) Proxy.newProxyInstance(
                OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId":
                            return id;
                        case "hashCode":
                            return id.hashCode();
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "FakeOfflinePlayer(" + id + ")";
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }
}
