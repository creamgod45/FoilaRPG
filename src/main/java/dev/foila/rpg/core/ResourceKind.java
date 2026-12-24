package dev.foila.rpg.core;

import java.util.Locale;
import java.util.Optional;

/**
 * 職業的技能資源（設計文件「職業」表）。
 *
 * <ul>
 *   <li>RAGE 怒氣：攻擊與受傷時累積，脫離戰鬥後慢慢消退（戰士）。</li>
 *   <li>ENERGY 能量：固定速度自然回復（遊俠）。</li>
 *   <li>MANA 法力：上限是衍生數值 MP，依 MP 比例回復（法師、祭司）。</li>
 * </ul>
 */
public enum ResourceKind {
    RAGE("怒氣"),
    ENERGY("能量"),
    MANA("法力");

    private final String displayName;

    ResourceKind(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<ResourceKind> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        for (ResourceKind k : values()) {
            if (k.name().equalsIgnoreCase(raw.trim())) {
                return Optional.of(k);
            }
        }
        return Optional.empty();
    }
}
