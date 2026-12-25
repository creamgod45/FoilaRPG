package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 線上玩家目前在哪個世界、哪種模式、哪個進度群組（純資料，不依賴 Bukkit，可在任何執行緒查詢）。
 *
 * <p>{@link #observe} 用玩家「實際所在的世界」更新紀錄，並回傳跟上一次紀錄比起來變了什麼。
 * 不靠事件帶來的世界名稱：Folia 的跨世界傳送、死亡重生有時不觸發 PlayerChangedWorldEvent，
 * 或觸發時玩家還沒放進新世界；所以換世界事件、重生、傳送之後，以及每隔幾秒，都用實際所在的世界再比對一次。
 * 比對沒變就什麼都不做，重複呼叫沒有副作用。
 */
public final class PlayerModeTracker {

    /**
     * 一次比對的結果。
     *
     * @param fromWorld      上一次紀錄的世界；第一次紀錄時是 null
     * @param modeBefore     上一次紀錄的模式；第一次紀錄時是 null
     * @param progBefore     上一次紀錄的進度群組；第一次紀錄時是 null
     */
    public record Change(String fromWorld, String toWorld, WorldMode modeBefore, WorldMode modeNow,
                         String progBefore, String progNow) {

        /** 模式換了（第一次紀錄不算）。 */
        public boolean modeChanged() {
            return modeBefore != null && modeBefore != modeNow;
        }

        /** 進度群組跟紀錄不同（第一次紀錄也算，讓呼叫端確認玩家生效的那份資料是這個群組）。 */
        public boolean progressionChanged() {
            return !progNow.equals(progBefore);
        }

        public boolean worldChanged() {
            return !toWorld.equals(fromWorld);
        }
    }

    private record State(String world, WorldMode mode, String progression) {
    }

    private final Function<String, WorldMode> modeOfWorld;
    private final Function<String, String> progressionOfWorld;
    private final Map<UUID, State> players = new ConcurrentHashMap<>();

    /**
     * @param modeOfWorld        世界名稱 → 模式
     * @param progressionOfWorld 世界名稱 → 進度群組
     */
    public PlayerModeTracker(Function<String, WorldMode> modeOfWorld, Function<String, String> progressionOfWorld) {
        this.modeOfWorld = Objects.requireNonNull(modeOfWorld);
        this.progressionOfWorld = Objects.requireNonNull(progressionOfWorld);
    }

    /** 用玩家實際所在的世界更新紀錄（世界分組重新載入後，同一個世界也可能換了模式或進度群組）。 */
    public Change observe(UUID player, String world) {
        String w = world == null ? "" : world;
        State now = new State(w, modeOfWorld.apply(w), progressionOfWorld.apply(w));
        State before = players.put(player, now);
        return new Change(before == null ? null : before.world(), w, before == null ? null : before.mode(),
                now.mode(), before == null ? null : before.progression(), now.progression());
    }

    public void forget(UUID player) {
        players.remove(player);
    }

    public Optional<WorldMode> mode(UUID player) {
        State s = players.get(player);
        return s == null ? Optional.empty() : Optional.of(s.mode());
    }

    public Optional<String> progression(UUID player) {
        State s = players.get(player);
        return s == null ? Optional.empty() : Optional.of(s.progression());
    }

    public Optional<String> world(UUID player) {
        State s = players.get(player);
        return s == null ? Optional.empty() : Optional.of(s.world());
    }
}
