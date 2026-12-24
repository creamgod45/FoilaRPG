package dev.foila.rpg.bag;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 提袋內容與鎖的非同步存取（正式實作為 {@link BagRepository}）。
 *
 * <p>鎖存在資料庫（{@code locked_by}），伺服器重開也不會消失：一個提袋同一時間只有一位玩家能打開；
 * 鎖住它的玩家把最後內容寫回資料庫時才解鎖。玩家當機前的內容若還沒寫進資料庫，
 * 留在他的玩家存檔裡，其他人打不開，直到他重新登入補寫並解鎖（或管理員強制解鎖）。
 */
public interface BagStore {

    /** 補發後舊提袋的種類：打不開、也寫不進去。 */
    String RETIRED = "_retired";

    /** 補發結果；ok 為 false 時 reason 說明原因。 */
    record Reissued(boolean ok, String reason, String type, Optional<byte[]> data) {
    }

    /**
     * 補發：在同一個交易內把舊提袋的內容搬到新編號，舊提袋作廢（種類改為 {@link #RETIRED}、
     * revision 設為最大值，之後任何寫入都會被擋掉）。舊提袋被鎖住（有人開著或有未寫完的內容）時拒絕。
     */
    CompletableFuture<Reissued> reissue(UUID oldId, UUID newId);

    /** 取得鎖的結果；granted 為 false 時 lockedBy 是目前持有者。 */
    record Acquired(boolean granted, UUID lockedBy, String type, long revision, Optional<byte[]> data) {
    }

    /** 提袋的資料（管理員查詢用，不上鎖）。 */
    record Info(UUID bagId, String type, UUID createdBy, UUID lastOpenedBy, UUID lockedBy, long revision,
                java.time.Instant updatedAt, Optional<byte[]> data) {
    }

    /** 讀出提袋（不上鎖）；不存在時回傳 empty。 */
    CompletableFuture<Optional<Info>> find(UUID bagId);

    /** 以編號開頭（至少 4 個十六進位字元）找提袋，最多 10 筆。 */
    CompletableFuture<java.util.List<UUID>> findByPrefix(String prefix);

    /** 這位玩家建立過或最後打開過的提袋（新的在前，最多 limit 筆，不含內容）。 */
    CompletableFuture<java.util.List<Info>> listFor(UUID player, int limit);

    /** 建立提袋（已存在時不動）。 */
    CompletableFuture<Void> create(UUID bagId, String type, UUID creator);

    /**
     * 鎖住提袋並讀出內容。提袋不存在時以 {@code type} 建立；{@code type} 為 null 時不建立
     * （回傳 granted false、type null）。已由同一位玩家鎖住時視為成功（可重入）。
     */
    CompletableFuture<Acquired> acquire(UUID bagId, String type, UUID player);

    /**
     * 寫入內容（revision 必須比資料庫新，且沒有被其他玩家鎖住）；{@code release} 為 true 時，
     * 若鎖是這位玩家的就一併解鎖。回傳內容是否寫入（版本不夠新時為 false，但解鎖照做）。
     */
    CompletableFuture<Boolean> save(UUID bagId, long revision, byte[] data, UUID player, boolean release);

    /** 解除這位玩家對這個提袋的鎖（打開失敗時；不改內容）。 */
    CompletableFuture<Void> release(UUID bagId, UUID player);

    /** 解除這位玩家持有的所有提袋鎖（登入補寫完之後）。回傳解鎖數。 */
    CompletableFuture<Integer> releaseAll(UUID player);

    /** 管理員強制解鎖；回傳原本的持有者（沒有鎖時為 empty）。 */
    CompletableFuture<Optional<UUID>> forceUnlock(UUID bagId);
}
