package dev.foila.rpg.resourcepack;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 材質包回應的處理規則（不碰 Bukkit，方便測試）。
 *
 * <p>遊戲端每個階段都會回報狀態。最終狀態的處理：
 * <ul>
 *   <li>SUCCESSFULLY_LOADED：完成。</li>
 *   <li>DECLINED：依 on-decline（踢出、提示或不管）。</li>
 *   <li>FAILED_DOWNLOAD、INVALID_URL：還有下一個站就改用下一個站重送（同一個 ID，會取代失敗的那筆）；
 *       沒有就依 on-fail。</li>
 *   <li>FAILED_RELOAD：檔案下載到了但套用失敗，換站也是同一個檔案，直接依 on-fail。</li>
 *   <li>DISCARDED：遊戲端丟掉這筆（例如被同 ID 的新請求取代），不處理，避免重送迴圈。</li>
 * </ul>
 * ID 和目前送出的不同（舊 build、別的插件的材質包）一律不處理。
 */
public final class PackPolicy {

    private PackPolicy() {
    }

    /** 對應 Bukkit PlayerResourcePackStatusEvent.Status 的名稱。 */
    public enum Status {
        ACCEPTED, DOWNLOADED, SUCCESSFULLY_LOADED, DECLINED, FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD, DISCARDED;

        public static Optional<Status> of(String name) {
            try {
                return Optional.of(valueOf(name));
            } catch (IllegalArgumentException ex) {
                return Optional.empty();
            }
        }
    }

    /** 處理失敗或拒絕的方式。 */
    public enum Reaction { KICK, WARN, NONE }

    /**
     * 正在等待回應的一次送出。
     *
     * @param packId 送出的材質包 ID
     * @param sites  這次依序要試的站（送出當下的 source 決定）
     * @param index  目前送的是第幾個站
     */
    public record Attempt(UUID packId, List<PackSource.Site> sites, int index) {
        public PackSource.Site site() {
            return sites.get(index);
        }

        public Optional<Attempt> next() {
            return index + 1 < sites.size() ? Optional.of(new Attempt(packId, sites, index + 1)) : Optional.empty();
        }
    }

    public sealed interface Action permits Ignore, Done, Retry, React {
    }

    /** 不處理（進度回報、別的材質包、被丟棄）。 */
    public record Ignore() implements Action {
    }

    /** 載入成功。 */
    public record Done() implements Action {
    }

    /** 改用下一個站重送。 */
    public record Retry(Attempt next) implements Action {
    }

    /**
     * 結束並依設定處理。
     *
     * @param declined true = 玩家拒絕；false = 全部的站都失敗
     */
    public record React(Reaction reaction, boolean declined) implements Action {
    }

    /**
     * @param current  目前等待回應的送出；沒有時為 null
     * @param eventId  遊戲端回報的材質包 ID
     * @param status   回報的狀態
     * @param onDecline 玩家拒絕時的處理
     * @param onFail    所有站都失敗時的處理
     */
    public static Action decide(Attempt current, UUID eventId, Status status, Reaction onDecline, Reaction onFail) {
        if (current == null || !current.packId().equals(eventId)) {
            return new Ignore();
        }
        return switch (status) {
            case ACCEPTED, DOWNLOADED, DISCARDED -> new Ignore();
            case SUCCESSFULLY_LOADED -> new Done();
            case DECLINED -> new React(onDecline, true);
            case FAILED_RELOAD -> new React(onFail, false);
            case FAILED_DOWNLOAD, INVALID_URL -> current.next().<Action>map(Retry::new)
                    .orElseGet(() -> new React(onFail, false));
        };
    }

    /** 依 source 與清單裡有的網址，決定這次要依序試哪些站。沒有可用的站時回傳空清單。 */
    public static List<PackSource.Site> sitesFor(PackSource source, PackManifest manifest) {
        return source.order().stream().filter(manifest::has).toList();
    }
}
