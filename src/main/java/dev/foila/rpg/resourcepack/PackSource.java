package dev.foila.rpg.resourcepack;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 玩家從哪個站下載材質包（resourcepack.yml 的 source，或 /foilapack source 切換）。
 *
 * <ul>
 *   <li>{@code auto}：先主站（Cloudflare），下載失敗改用備援（AWS）</li>
 *   <li>{@code auto-backup}：先備援，失敗改用主站（主站有狀況時用）</li>
 *   <li>{@code primary}：只用主站，失敗不切換</li>
 *   <li>{@code backup}：只用備援，失敗不切換</li>
 * </ul>
 */
public enum PackSource {
    AUTO("auto", List.of(Site.PRIMARY, Site.BACKUP)),
    AUTO_BACKUP("auto-backup", List.of(Site.BACKUP, Site.PRIMARY)),
    PRIMARY("primary", List.of(Site.PRIMARY)),
    BACKUP("backup", List.of(Site.BACKUP));

    /** 下載站：主站（Cloudflare R2）或備援（AWS S3）。 */
    public enum Site { PRIMARY, BACKUP }

    private final String key;
    private final List<Site> order;

    PackSource(String key, List<Site> order) {
        this.key = key;
        this.order = order;
    }

    public String key() {
        return key;
    }

    /** 依序嘗試的站。 */
    public List<Site> order() {
        return order;
    }

    public static Optional<PackSource> parse(String s) {
        if (s == null) {
            return Optional.empty();
        }
        String k = s.trim().toLowerCase(Locale.ROOT);
        for (PackSource p : values()) {
            if (p.key.equals(k)) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    public static List<String> keys() {
        return java.util.Arrays.stream(values()).map(PackSource::key).toList();
    }
}
