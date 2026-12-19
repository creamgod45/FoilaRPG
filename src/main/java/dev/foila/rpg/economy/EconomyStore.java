package dev.foila.rpg.economy;

import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 經濟資料的持久化介面。實作必須在非 tick 執行緒上完成 I/O（見 {@link EconomyRepository}）。
 */
public interface EconomyStore {

    /** 讀取餘額快照（分）；玩家從未有過帳戶時為 empty。 */
    CompletableFuture<OptionalLong> loadBalance(UUID player);

    /**
     * 在同一個交易內寫入一批交易紀錄，並把餘額快照更新為最後一筆的 balanceAfter。
     * 任一步失敗則整批回滾。{@code entries} 不會是空的，且依時間順序排列。
     */
    CompletableFuture<Void> persist(UUID player, List<LedgerEntry> entries);
}
