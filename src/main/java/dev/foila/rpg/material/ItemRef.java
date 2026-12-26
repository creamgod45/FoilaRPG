package dev.foila.rpg.material;

import java.util.Locale;
import java.util.Optional;

/**
 * 設定檔裡指一種物品的寫法：
 * <ul>
 *   <li>{@code mythic:<內部名稱>}：MythicMobs 物品（大小寫照 MythicMobs 的設定）。</li>
 *   <li>{@code vanilla:<材質>} 或直接寫材質名稱：原版物品（沒有自訂名稱、說明等資料的那種）。</li>
 *   <li>{@code gear:<樣板>[:<稀有度>]}：FoilaRPG 裝備（equipment.yml 的樣板；沒寫稀有度＝隨機）。只能當兌換結果。</li>
 *   <li>{@code accessory:<飾品>}：FoilaRPG 飾品（accessories.yml）。只能當兌換結果。</li>
 * </ul>
 * {@link #key()} 是正規寫法，也是素材倉庫資料表裡的素材代號。
 */
public record ItemRef(Kind kind, String id, String extra) {

    public enum Kind { MYTHIC, VANILLA, GEAR, ACCESSORY }

    public static final int MAX_KEY_LENGTH = 128;

    public ItemRef {
        if (kind == null || id == null || id.isBlank()) {
            throw new IllegalArgumentException("物品寫法不完整");
        }
        extra = extra == null ? "" : extra;
    }

    /** 解析設定檔的寫法；格式不對時丟 IllegalArgumentException。 */
    public static ItemRef parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("物品寫法是空的");
        }
        String s = raw.trim();
        int colon = s.indexOf(':');
        String prefix = colon < 0 ? "" : s.substring(0, colon).toLowerCase(Locale.ROOT);
        String rest = colon < 0 ? s : s.substring(colon + 1).trim();
        ItemRef r = switch (prefix) {
            case "mythic", "mm" -> new ItemRef(Kind.MYTHIC, rest, "");
            case "", "vanilla", "minecraft" -> new ItemRef(Kind.VANILLA, rest.toUpperCase(Locale.ROOT), "");
            case "gear" -> {
                int c2 = rest.indexOf(':');
                yield c2 < 0 ? new ItemRef(Kind.GEAR, rest, "")
                        : new ItemRef(Kind.GEAR, rest.substring(0, c2), rest.substring(c2 + 1).toLowerCase(Locale.ROOT));
            }
            case "accessory", "acc" -> new ItemRef(Kind.ACCESSORY, rest, "");
            default -> throw new IllegalArgumentException("看不懂的物品寫法：" + raw
                    + "（要用 mythic:、vanilla:、gear: 或 accessory: 開頭）");
        };
        if (r.key().length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("物品寫法太長：" + raw);
        }
        return r;
    }

    public static Optional<ItemRef> tryParse(String raw) {
        try {
            return Optional.of(parse(raw));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /** 能不能放進素材倉庫（只有 MythicMobs 物品與原版物品）。 */
    public boolean storable() {
        return kind == Kind.MYTHIC || kind == Kind.VANILLA;
    }

    public String key() {
        return switch (kind) {
            case MYTHIC -> "mythic:" + id;
            case VANILLA -> "vanilla:" + id;
            case GEAR -> extra.isEmpty() ? "gear:" + id : "gear:" + id + ":" + extra;
            case ACCESSORY -> "accessory:" + id;
        };
    }

    @Override
    public String toString() {
        return key();
    }
}
