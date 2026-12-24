package dev.foila.editor;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 常用的欄位元件（文字、數值、是非、從清單選擇）。拿手上物品見 {@link Editors#heldItem}。 */
public final class Fields {

    private Fields() {
    }

    /** 文字：長度 min 到 max；pattern 為 null 時不檢查格式。 */
    public static Field<String> text(String name, int min, int max, Pattern pattern) {
        String hint = "輸入 " + min + " 到 " + max + " 個字" + (pattern == null ? "" : "（格式：" + pattern.pattern() + "）");
        return new Field<>(name, hint, s -> {
            int len = s.codePointCount(0, s.length());
            if (len < min || len > max) {
                return Field.Parsed.fail("長度要 " + min + " 到 " + max + " 個字");
            }
            if (pattern != null && !pattern.matcher(s).matches()) {
                return Field.Parsed.fail("格式不對");
            }
            return Field.Parsed.ok(s);
        });
    }

    /** 數值（可有小數），夾在 min 到 max。 */
    public static Field<Double> number(String name, double min, double max) {
        return new Field<>(name, "輸入 " + fmt(min) + " 到 " + fmt(max) + " 的數字", s -> {
            double v = Double.parseDouble(s.replace(",", ""));
            if (!Double.isFinite(v) || v < min || v > max) {
                return Field.Parsed.fail("要介於 " + fmt(min) + " 與 " + fmt(max));
            }
            return Field.Parsed.ok(v);
        });
    }

    /** 整數，夾在 min 到 max。 */
    public static Field<Integer> integer(String name, int min, int max) {
        return new Field<>(name, "輸入 " + min + " 到 " + max + " 的整數", s -> {
            int v = Integer.parseInt(s.replace(",", ""));
            if (v < min || v > max) {
                return Field.Parsed.fail("要介於 " + min + " 與 " + max);
            }
            return Field.Parsed.ok(v);
        });
    }

    /** 是非：是／否、y／n、true／false、on／off。（GUI 上通常直接用切換按鈕） */
    public static Field<Boolean> bool(String name) {
        return new Field<>(name, "輸入 是 或 否", s -> switch (s.toLowerCase(Locale.ROOT)) {
            case "是", "y", "yes", "true", "on", "開" -> Field.Parsed.ok(true);
            case "否", "n", "no", "false", "off", "關" -> Field.Parsed.ok(false);
            default -> Field.Parsed.fail("請輸入 是 或 否");
        });
    }

    /** 從清單選擇（不分大小寫）；選項多時建議改用 {@link Editors#choose} 的 GUI。 */
    public static Field<String> choice(String name, List<String> options) {
        return new Field<>(name, "可以輸入：" + String.join("、", options), s -> options.stream()
                .filter(o -> o.equalsIgnoreCase(s)).findFirst()
                .map(Field.Parsed::ok).orElse(Field.Parsed.fail("不在選項裡")));
    }

    static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
