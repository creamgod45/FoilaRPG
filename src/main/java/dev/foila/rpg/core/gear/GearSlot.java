package dev.foila.rpg.core.gear;

import java.util.Locale;
import java.util.Optional;

/** 裝備部位：決定物品放在哪裡時才生效（主手武器、四件護甲、副手）。 */
public enum GearSlot {
    WEAPON("武器"),
    HELMET("頭盔"),
    CHEST("胸甲"),
    LEGS("護腿"),
    BOOTS("靴子"),
    OFFHAND("副手");

    private final String displayName;

    GearSlot(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public boolean armor() {
        return this == HELMET || this == CHEST || this == LEGS || this == BOOTS;
    }

    public static Optional<GearSlot> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        for (GearSlot s : values()) {
            if (s.name().equalsIgnoreCase(raw.trim())) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
