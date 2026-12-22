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
 * 測試用的記憶體內持久化層。以指定的執行緒池模擬非同步 I/O，語意與 {@link EconomyRepository} 相同：
 * 以 txId 略過已寫入的紀錄，並檢查餘額與帳本是否連續（不連續時拋出 {@link LedgerConflictException}）。
 *
 * <p>可注入：{@link #failNext}（寫入前失敗）與 {@link #ackLostNext}（已寫入，但呼叫端收到失敗，
 * 模擬提交後連線中斷）。
 */
final class FakeEconomyStore implements EconomyStore {

    /** {@link CurrencyDef#LEGACY}（rpg）的餘額；其他貨幣在 {@link #byCurrency}。 */
    final Map<UUID, Long> balances = new ConcurrentHashMap<>();
    final Map<String, Map<UUID, Long>> byCurrency = new ConcurrentHashMap<>(Map.of(CurrencyDef.LEGACY, balances));
    final List<LedgerEntry> ledger = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger failNext = new AtomicInteger();
    final AtomicInteger ackLostNext = new AtomicInteger();
    final AtomicInteger conflicts = new AtomicInteger();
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
    public CompletableFuture<Map<String, Long>> loadBalances(UUID player) {
        return CompletableFuture.supplyAsync(() -> {
            Map<String, Long> out = new java.util.HashMap<>();
            byCurrency.forEach((c, m) -> {
                Long b = m.get(player);
                if (b != null) {
                    out.put(c, b);
                }
            });
            return out;
        }, pool);
    }

    Map<UUID, Long> of(String currency) {
        return byCurrency.computeIfAbsent(currency, k -> new ConcurrentHashMap<>());
    }

    @Override
    public CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries) {
        return CompletableFuture.runAsync(() -> {
            if (failNext.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                throw new CompletionException(new SQLException("模擬寫入失敗"));
            }
            synchronized (ledger) {
                java.util.Set<UUID> existing = new java.util.HashSet<>();
                for (LedgerEntry e : ledger) {
                    existing.add(e.txId());
                }
                int written = 0;
                while (written < entries.size() && existing.contains(entries.get(written).txId())) {
                    written++;
                }
                if (written < entries.size()) {
                    Map<String, Long> expected = new java.util.LinkedHashMap<>();
                    Map<String, Long> lastWritten = new java.util.HashMap<>();
                    Map<String, Long> last = new java.util.LinkedHashMap<>();
                    for (int i = 0; i < entries.size(); i++) {
                        LedgerEntry e = entries.get(i);
                        if (i < written) {
                            lastWritten.put(e.currency(), e.balanceAfterCents());
                        } else if (!expected.containsKey(e.currency())) {
                            Long prev = lastWritten.get(e.currency());
                            expected.put(e.currency(), prev != null ? prev : e.balanceAfterCents() - e.amountCents());
                        }
                        last.put(e.currency(), e.balanceAfterCents());
                    }
                    for (Map.Entry<String, Long> e : expected.entrySet()) {
                        long actual = of(e.getKey()).getOrDefault(player, 0L);
                        if (actual != e.getValue()) {
                            conflicts.incrementAndGet();
                            throw new CompletionException(new LedgerConflictException(
                                    e.getKey() + " 餘額 " + actual + " 與預期 " + e.getValue() + " 不連續"));
                        }
                    }
                    ledger.addAll(entries.subList(written, entries.size()));
                    for (String c : expected.keySet()) {
                        of(c).put(player, last.get(c));
                    }
                }
            }
            if (ackLostNext.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                throw new CompletionException(new SQLException("模擬提交後連線中斷（已寫入，但沒有收到回應）"));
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
