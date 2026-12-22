package dev.foila.rpg.world;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** 目前生效的世界分組；重新載入時整份換掉，讀取端每次都拿最新的一份。可以在任何執行緒使用。 */
public final class WorldGroupsRef implements Supplier<WorldGroups> {

    private final AtomicReference<WorldGroups> current;

    public WorldGroupsRef(WorldGroups initial) {
        this.current = new AtomicReference<>(Objects.requireNonNull(initial));
    }

    public static WorldGroupsRef of(WorldGroups groups) {
        return new WorldGroupsRef(groups);
    }

    @Override
    public WorldGroups get() {
        return current.get();
    }

    public void set(WorldGroups groups) {
        current.set(Objects.requireNonNull(groups));
    }
}
