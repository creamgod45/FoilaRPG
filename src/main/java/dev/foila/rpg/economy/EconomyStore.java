package dev.foila.rpg.economy;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 經濟資料的持久化介面。實作必須在非 tick 執行緒上完成 I/O（見 {@link EconomyRepository}）。
 */
public interface EconomyStore {

    /** 讀取 {@link CurrencyDef#LEGACY} 貨幣的餘額快照（分）；沒有帳戶時為 empty。 */
    CompletableFuture<OptionalLong> loadBalance(UUID player);

    /**
     * 讀取玩家每種貨幣的餘額快照（貨幣代號 → 分）；沒有帳戶的貨幣不會出現在結果裡。
     * 預設實作只讀 {@link CurrencyDef#LEGACY}（給單一貨幣的測試替身用）。
     */
    default CompletableFuture<Map<String, Long>> loadBalances(UUID player) {
        return loadBalance(player).thenApply(b -> b.isPresent()
                ? Map.of(CurrencyDef.LEGACY, b.getAsLong()) : Map.of());
    }

    /**
     * 在同一個交易內寫入一批交易紀錄，並把每種貨幣的餘額快照更新為該貨幣最後一筆的 balanceAfter。
     * 任一步失敗則整批回滾。{@code entries} 不會是空的，且依時間順序排列（可混合多種貨幣）。
     */
    CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries);
}
