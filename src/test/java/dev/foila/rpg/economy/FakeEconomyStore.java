package dev.foila.rpg.economy;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 測試用的記憶體內持久化層。以指定的執行緒池模擬非同步 I/O，
 * 並可注入寫入失敗（{@link #failNext}）以測試重試行為。
 */
final class FakeEconomyStore implements EconomyStore {

    final Map<UUID, Long> balances = new ConcurrentHashMap<>();
    final List<LedgerEntry> ledger = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger failNext = new AtomicInteger();
    private final ExecutorService pool;

    FakeEconomyStore(ExecutorService pool) {
        this.pool = pool;
    }

    @Override
    public CompletableFuture<OptionalLong> loadBalance(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            Long b = balances.get(player);
            return b == null ? OptionalLong.empty() : OptionalLong.of(b);
        }, pool);
    }

    @Override
    public CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries) {
        return CompletableFuture.runAsync(() -> {
            if (failNext.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                throw new CompletionException(new SQLException("模擬寫入失敗"));
            }
            synchronized (ledger) {
                ledger.addAll(entries);
                balances.put(player, entries.get(entries.size() - 1).balanceAfterCents());
            }
        }, pool);
    }

    /** 某玩家在 ledger 中的紀錄（依寫入順序）。 */
    List<LedgerEntry> ledgerOf(UUID player) {
        synchronized (ledger) {
            return ledger.stream().filter(e -> e.player().equals(player)).toList();
        }
    }
}
