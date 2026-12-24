package dev.foila.rpg.core.guild;

import java.util.Locale;
import java.util.Optional;

/** 公會階級（設計文件：會長、副會長、幹部、成員、見習五階）。數字越小越高。 */
public enum GuildRank {
    LEADER("會長"),
    VICE("副會長"),
    OFFICER("幹部"),
    MEMBER("成員"),
    RECRUIT("見習");

    private final String displayName;

    GuildRank(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** 是否比 other 高（不含同階）。 */
    public boolean above(GuildRank other) {
        return ordinal() < other.ordinal();
    }

    public static Optional<GuildRank> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        for (GuildRank r : values()) {
            if (r.name().equalsIgnoreCase(raw.trim()) || r.displayName.equals(raw.trim())) {
                return Optional.of(r);
            }
        }
        return Optional.empty();
    }
}
