package dev.foila.rpg.storage;

import dev.foila.rpg.core.PlayerProfile;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 玩家資料的非同步存取介面（正式實作為 {@link ProfileRepository}，測試可替換）。
 *
 * <p>每位玩家在每個「進度群組」各有一份資料（等級、經驗、屬性點、職業、技能）：RPG 世界與末日城市分開計算。
 * 進度群組由 world-modes 決定（見 {@code WorldModes#progressionGroupOf}）；v9 以前的資料都屬於 {@link #DEFAULT_GROUP}。
 */
public interface ProfileStore {

    /** v9 以前的資料（以及沒有設定時）所屬的進度群組。 */
    String DEFAULT_GROUP = "rpg";

    /** 讀取玩家所有進度群組的資料（進度群組 → 快照）；一筆都沒有時回傳空表。 */
    CompletableFuture<Map<String, PlayerProfile.Snapshot>> loadAll(UUID uuid, String name);

    /**
     * 寫入玩家某個進度群組的快照。只有快照的 revision 大於資料庫中同一群組的 revision 時才會套用；
     * 回傳 true 表示已寫入，false 表示資料庫已有相同或更新的資料（略過）。
     */
    CompletableFuture<Boolean> save(String group, PlayerProfile.Snapshot snapshot);

    /** 讀取 {@link #DEFAULT_GROUP} 的資料；不存在時回傳 revision 為 0 的初始狀態。 */
    default CompletableFuture<PlayerProfile.Snapshot> load(UUID uuid, String name) {
        return loadAll(uuid, name).thenApply(all -> all.getOrDefault(DEFAULT_GROUP,
                new PlayerProfile.Snapshot(uuid, name, null, 1, 0L, 0, 0, Map.of(), null)));
    }

    /** 寫入 {@link #DEFAULT_GROUP} 的資料。 */
    default CompletableFuture<Boolean> save(PlayerProfile.Snapshot snapshot) {
        return save(DEFAULT_GROUP, snapshot);
    }
}
