package dev.foila.rpg.economy;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一種貨幣。代號與世界群組相同（見 config.yml 的 world-inventories.groups），
 * 玩家在哪個群組的世界，就使用哪種貨幣；不同貨幣之間沒有任何兌換。
 *
 * @param id                   代號（小寫英數、底線、連字號，1 到 32 字），也是資料庫的 currency 欄位
 * @param singular             單數名稱（Vault 與顯示用）
 * @param plural               複數名稱
 * @param startingBalanceCents 玩家第一次載入這種貨幣（資料庫沒有該貨幣的帳戶）時的初始餘額，單位為分
 */
public record CurrencyDef(String id, String singular, String plural, long startingBalanceCents) {

    /** 分貨幣之前（資料庫 v6 以前）的餘額都屬於這個代號；資料庫 v7 的遷移把舊資料標成它。 */
    public static final String LEGACY = "rpg";

    /** 代號格式（與世界群組相同）。 */
    public static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,32}");

    public CurrencyDef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(singular, "singular");
        Objects.requireNonNull(plural, "plural");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("貨幣代號只能用小寫英數、底線、連字號（1 到 32 字）：" + id);
        }
        if (startingBalanceCents < 0) {
            throw new IllegalArgumentException("初始餘額不可為負數");
        }
    }

    /** 顯示用字串，例如 {@code 12.50 金幣}。 */
    public String format(long cents) {
        return Money.format(cents, singular, plural);
    }
}
