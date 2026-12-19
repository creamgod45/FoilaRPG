package dev.foila.rpg.storage;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 依鍵（例如玩家 UUID）串接非同步工作：同一個鍵的工作嚴格依提交順序執行，
 * 前一個完成（成功或失敗）後才啟動下一個；不同鍵之間互不等待。
 *
 * <p>用途：同一玩家的讀檔與存檔不能在資料庫工作執行緒上平行或亂序執行，
 * 否則較舊的快照可能比較新的快照晚寫入（回檔），或重新登入時讀到尚未寫入的舊資料。
 *
 * <p>前一個工作失敗不會中斷後面的工作；失敗只回報給該工作自己的 future。
 */
public final class KeyedSequencer<K> {

    private final Map<K, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();

    /**
     * 排入一個工作。{@code task} 會在同鍵的前一個工作結束後才被呼叫（呼叫它的執行緒
     * 是前一個工作完成的執行緒，或在沒有前一個工作時為目前執行緒），它應該只負責
     * 投遞非同步工作並回傳 future，不要在裡面阻塞。
     */
    public <T> CompletableFuture<T> submit(K key, Supplier<CompletableFuture<T>> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        CompletableFuture<Void> gate = new CompletableFuture<>();
        CompletableFuture<Void> previous = tails.put(key, gate);
        CompletableFuture<Void> start = previous == null ? CompletableFuture.completedFuture(null) : previous;
        start.whenComplete((ignored, ignoredError) -> {
            CompletableFuture<T> work;
            try {
                work = task.get();
                if (work == null) {
                    work = CompletableFuture.failedFuture(new NullPointerException("工作回傳了 null future"));
                }
            } catch (Throwable t) {
                work = CompletableFuture.failedFuture(t);
            }
            work.whenComplete((value, error) -> {
                // 先放行下一個工作並清掉尾端，再通知呼叫端，避免呼叫端的回呼看到過期的尾端。
                tails.remove(key, gate);
                gate.complete(null);
                if (error != null) {
                    result.completeExceptionally(unwrap(error));
                } else {
                    result.complete(value);
                }
            });
        });
        return result;
    }

    /** 回傳在目前已提交的所有工作都結束後完成的 future（之後才提交的工作不包含在內）。 */
    public CompletableFuture<Void> drain() {
        return CompletableFuture.allOf(tails.values().toArray(CompletableFuture[]::new));
    }

    /** 目前仍有工作未完成的鍵數（測試與除錯用）。 */
    public int pendingKeys() {
        return tails.size();
    }

    private static Throwable unwrap(Throwable t) {
        return t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
    }
}
