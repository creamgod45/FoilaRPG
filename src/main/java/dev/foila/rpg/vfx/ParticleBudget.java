package dev.foila.rpg.vfx;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * 全伺服器每刻（50 毫秒）的粒子封包預算，所有區域執行緒共用。
 *
 * <p>花費 = 這個圖層的點數 × 收到的玩家數（大約等於送出的封包數）。一般圖層只能用到 soft，
 * 命中、暴擊、閃避、治療等重要圖層可以用到 hard，讓伺服器很忙時至少還看得出有沒有打中。
 * 超過就整個圖層不畫（不會只畫一半）。
 */
public final class ParticleBudget {

    private static final long WINDOW_NANOS = 50_000_000L;

    private final AtomicLong window = new AtomicLong(Long.MIN_VALUE);
    private final AtomicInteger used = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong();
    private final LongSupplier clock;
    private volatile int soft;
    private volatile int hard;

    public ParticleBudget(int soft, int hard) {
        this(soft, hard, System::nanoTime);
    }

    ParticleBudget(int soft, int hard, LongSupplier clock) {
        this.clock = clock;
        set(soft, hard);
    }

    public void set(int soft, int hard) {
        this.soft = Math.max(0, soft);
        this.hard = Math.max(this.soft, hard);
    }

    /** 嘗試花掉 cost；成功回傳 true。 */
    public boolean tryTake(int cost, boolean important) {
        if (cost <= 0) {
            return true;
        }
        long w = clock.getAsLong() / WINDOW_NANOS;
        long cur = window.get();
        if (cur != w && window.compareAndSet(cur, w)) {
            used.set(0);
        }
        int limit = important ? hard : soft;
        int after = used.addAndGet(cost);
        if (after > limit) {
            used.addAndGet(-cost);
            dropped.incrementAndGet();
            return false;
        }
        return true;
    }

    /** 這一刻已用掉的量。 */
    public int usedNow() {
        return window.get() == clock.getAsLong() / WINDOW_NANOS ? used.get() : 0;
    }

    /** 啟動以來因超過預算而沒畫的圖層數。 */
    public long dropped() {
        return dropped.get();
    }

    public int soft() {
        return soft;
    }

    public int hard() {
        return hard;
    }
}
