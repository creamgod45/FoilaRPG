package dev.foila.rpg.core.guild;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 公會權限（設計文件：邀請、踢人、提款、領地建造、宣戰；會長可逐階調整）。
 * 存進資料庫時是位元遮罩，位元位置就是 {@link #bit()}，已發布後不可改順序。
 */
public enum GuildPerm {
    INVITE("邀請", 0),
    KICK("踢人", 1),
    WITHDRAW("提款", 2),
    BUILD("領地建造", 3),
    DECLARE_WAR("宣戰", 4),
    PROMOTE("升降階級", 5),
    UPGRADE("公會升級", 6);

    private final String displayName;
    private final int bit;

    GuildPerm(String displayName, int bit) {
        this.displayName = displayName;
        this.bit = bit;
    }

    public String displayName() {
        return displayName;
    }

    public int bit() {
        return bit;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static int mask(Set<GuildPerm> perms) {
        int m = 0;
        for (GuildPerm p : perms) {
            m |= 1 << p.bit;
        }
        return m;
    }

    public static Set<GuildPerm> fromMask(int mask) {
        Set<GuildPerm> out = EnumSet.noneOf(GuildPerm.class);
        for (GuildPerm p : values()) {
            if ((mask & (1 << p.bit)) != 0) {
                out.add(p);
            }
        }
        return out;
    }

    public static Optional<GuildPerm> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        for (GuildPerm p : values()) {
            if (p.name().equalsIgnoreCase(raw.trim().replace('-', '_')) || p.displayName.equals(raw.trim())) {
                return Optional.of(p);
            }
        }
        return Optional.empty();
    }

    /** 各階級的預設權限。會長永遠擁有全部權限（不可調整）。 */
    public static Set<GuildPerm> defaults(GuildRank rank) {
        return switch (rank) {
            case LEADER, VICE -> EnumSet.allOf(GuildPerm.class);
            case OFFICER -> EnumSet.of(INVITE, KICK, WITHDRAW, BUILD);
            case MEMBER -> EnumSet.of(INVITE);
            case RECRUIT -> EnumSet.noneOf(GuildPerm.class);
        };
    }
}
