package dev.foila.rpg.resourcepack;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「返回剛才的位置」的憑證：每位玩家最多一張，只能用一次，只能在同一個世界用（不跨世界、不跨背包群組）。
 * 材質包載入中時還不能用；載入結束（或等太久）後開始計時。不碰 Bukkit，方便測試。
 *
 * @param <L> 位置型別（伺服器上是 Location）
 */
public final class ReturnTickets<L> {

    /**
     * @param origin    原位置
     * @param worldId   原位置所在世界
     * @param expiresAt 到期時間（毫秒）；0 = 材質包還在載入，尚未開放
     */
    public record Ticket<L>(L origin, UUID worldId, long expiresAt) {
        public boolean open() {
            return expiresAt > 0;
        }
    }

    /** 嘗試返回的結果。 */
    public enum Check { OK, NONE, LOADING, EXPIRED, OTHER_WORLD }

    private final Map<UUID, Ticket<L>> tickets = new ConcurrentHashMap<>();

    /** 傳送到安全點時建立（取代舊的）。 */
    public void issue(UUID player, L origin, UUID worldId) {
        tickets.put(player, new Ticket<>(origin, worldId, 0));
    }

    /**
     * 材質包載入結束時開放返回。
     *
     * @return true = 這次才開放（應該通知玩家）；false = 沒有憑證或已經開放
     */
    public boolean open(UUID player, long now, long validMillis) {
        boolean[] opened = {false};
        tickets.computeIfPresent(player, (k, t) -> {
            if (t.open()) {
                return t;
            }
            opened[0] = true;
            return new Ticket<>(t.origin(), t.worldId(), now + validMillis);
        });
        return opened[0];
    }

    /** 檢查能不能返回（不消耗）。過期的憑證會被移除。 */
    public Check check(UUID player, UUID currentWorld, long now) {
        Ticket<L> t = tickets.get(player);
        if (t == null) {
            return Check.NONE;
        }
        if (!t.open()) {
            return Check.LOADING;
        }
        if (now > t.expiresAt()) {
            tickets.remove(player, t);
            return Check.EXPIRED;
        }
        if (!t.worldId().equals(currentWorld)) {
            return Check.OTHER_WORLD;
        }
        return Check.OK;
    }

    public Optional<Ticket<L>> get(UUID player) {
        return Optional.ofNullable(tickets.get(player));
    }

    /** 用掉（傳送成功後）。 */
    public void consume(UUID player) {
        tickets.remove(player);
    }

    public void clear(UUID player) {
        tickets.remove(player);
    }
}
