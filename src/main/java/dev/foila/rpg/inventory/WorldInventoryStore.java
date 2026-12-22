package dev.foila.rpg.inventory;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 各群組背包快照的非同步存取（正式實作為 {@link WorldInventoryRepository}，測試可替換）。 */
public interface WorldInventoryStore {

    /** 讀取玩家在某群組的快照（{@link SnapshotCodec} 格式）；沒有資料時回傳 empty。 */
    CompletableFuture<Optional<byte[]>> load(UUID uuid, String group);

    /**
     * 寫入快照。只有 revision 大於資料庫中的值才會套用；回傳 true 表示已寫入，
     * false 表示資料庫已有相同或更新的版本（略過，視為已保存）。
     */
    CompletableFuture<Boolean> save(UUID uuid, String group, long revision, byte[] data);
}
