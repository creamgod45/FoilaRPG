package dev.foila.rpg.api.event;

import dev.foila.rpg.api.WorldMode;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

import java.util.Objects;

/**
 * 玩家換到另一種模式的世界（例如 RPG 世界 → 末日城市）。在玩家的區域執行緒上、換世界之後同步觸發，
 * FoilaRPG 已經換好屬性（重算過、技能模式與技能增益已清掉）。不能取消；只是通知。
 *
 * <p>同一種模式的世界之間移動（city → city_pvp）不會觸發。玩家剛進服時也不會觸發：需要的話直接查
 * {@link dev.foila.rpg.api.WorldModeService#modeOf(Player)}。沒有編譯期相依的插件可以用類別名稱
 * {@code dev.foila.rpg.api.event.WorldModeChangeEvent} 註冊，讀 {@link #getFromId()}、{@link #getToId()}。
 */
public final class WorldModeChangeEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final WorldMode from;
    private final WorldMode to;
    private final String fromWorld;
    private final String toWorld;

    public WorldModeChangeEvent(Player player, WorldMode from, WorldMode to, String fromWorld, String toWorld) {
        super(player);
        this.from = Objects.requireNonNull(from, "from");
        this.to = Objects.requireNonNull(to, "to");
        this.fromWorld = fromWorld == null ? "" : fromWorld;
        this.toWorld = toWorld == null ? "" : toWorld;
    }

    public WorldMode getFrom() {
        return from;
    }

    public WorldMode getTo() {
        return to;
    }

    /** 反射友善：{@code "rpg"} 或 {@code "city"}。 */
    public String getFromId() {
        return from.id();
    }

    /** 反射友善：{@code "rpg"} 或 {@code "city"}。 */
    public String getToId() {
        return to.id();
    }

    public String getFromWorld() {
        return fromWorld;
    }

    public String getToWorld() {
        return toWorld;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
