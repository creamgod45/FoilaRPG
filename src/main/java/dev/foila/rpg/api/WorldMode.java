package dev.foila.rpg.api;

import java.util.Locale;
import java.util.Optional;

/**
 * 世界模式：一個世界玩的是哪一種規則。由 FoilaRPG 依 config.yml 的 {@code world-modes}（背包群組 → 模式）決定，
 * 其他插件透過 {@link WorldModeService} 查詢，不要自己用世界名稱判斷。
 *
 * <ul>
 *   <li>{@link #RPG}：冷兵器 RPG 世界。職業、技能、技能樹、全部六種屬性都生效。</li>
 *   <li>{@link #CITY}：末日城市（CityGen）。不能選職業、不能學或放技能，也不帶 RPG 那邊的職業與技能加成；
 *       屬性點保留，但只有體能類屬性（預設力量、體力、敏捷）生效，魔力上限是 0。</li>
 * </ul>
 */
public enum WorldMode {
    RPG("rpg", "RPG 世界"),
    CITY("city", "末日城市");

    private final String id;
    private final String displayName;

    WorldMode(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    /** 設定檔與跨插件查詢用的代號（rpg、city）。 */
    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public static Optional<WorldMode> find(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String k = raw.trim().toLowerCase(Locale.ROOT);
        for (WorldMode m : values()) {
            if (m.id.equals(k)) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }
}
