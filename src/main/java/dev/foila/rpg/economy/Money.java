package dev.foila.rpg.economy;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 金錢換算。內部一律以「分」（1/100 貨幣單位）的 long 儲存與計算，避免浮點誤差；
 * double 只在 Vault 與設定檔的邊界上出現。
 */
public final class Money {

    /** 小數位數（固定為 2）。 */
    public static final int FRACTIONAL_DIGITS = 2;

    private Money() {
    }

    /**
     * 十進位金額 → 分。四捨五入採銀行家捨入（HALF_EVEN）。
     *
     * @throws IllegalArgumentException 非有限數字（NaN、無限大）或超出 long 範圍
     */
    public static long fromDecimal(double amount) {
        if (!Double.isFinite(amount)) {
            throw new IllegalArgumentException("金額必須是有限數字：" + amount);
        }
        try {
            return BigDecimal.valueOf(amount)
                    .setScale(FRACTIONAL_DIGITS, RoundingMode.HALF_EVEN)
                    .movePointRight(FRACTIONAL_DIGITS)
                    .longValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("金額超出範圍：" + amount, ex);
        }
    }

    /** 分 → 十進位金額（給 Vault 使用）。 */
    public static double toDecimal(long cents) {
        return BigDecimal.valueOf(cents, FRACTIONAL_DIGITS).doubleValue();
    }

    /** 顯示用字串，例如 {@code 12.50 金幣}；恰好 1 個單位時使用單數名稱。 */
    public static String format(long cents, String singular, String plural) {
        String number = BigDecimal.valueOf(cents, FRACTIONAL_DIGITS).toPlainString();
        return number + " " + (cents == 100 ? singular : plural);
    }
}
