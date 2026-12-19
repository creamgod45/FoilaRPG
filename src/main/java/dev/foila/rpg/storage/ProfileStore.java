package dev.foila.rpg.storage;

import dev.foila.rpg.core.PlayerProfile;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 玩家資料的非同步存取介面（正式實作為 {@link ProfileRepository}，測試可替換）。 */
public interface ProfileStore {

    /** 讀取玩家；資料不存在時回傳 revision 為 0 的初始狀態。 */
    CompletableFuture<PlayerProfile.Snapshot> load(UUID uuid, String name);

    /**
     * 寫入玩家快照。只有快照的 revision 大於資料庫中的 revision 時才會套用；
     * 回傳 true 表示已寫入，false 表示資料庫已有相同或更新的資料（略過）。
     */
    CompletableFuture<Boolean> save(PlayerProfile.Snapshot snapshot);
}
