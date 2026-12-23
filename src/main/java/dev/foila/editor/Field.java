package dev.foila.editor;

import java.util.function.Function;

/**
 * 一個要從聊天室輸入的欄位：名稱、提示，以及把文字轉成值（或錯誤訊息）的規則。
 *
 * @param <T> 值的型別
 */
public record Field<T>(String name, String hint, Function<String, Parsed<T>> parser) {

    /** 解析結果：成功時 value 有值，失敗時 error 是給玩家看的原因。 */
    public record Parsed<T>(T value, String error) {
        public static <T> Parsed<T> ok(T value) {
            return new Parsed<>(value, null);
        }

        public static <T> Parsed<T> fail(String error) {
            return new Parsed<>(null, error);
        }

        public boolean ok() {
            return error == null;
        }
    }

    public Parsed<T> parse(String raw) {
        try {
            return parser.apply(raw == null ? "" : raw.trim());
        } catch (RuntimeException ex) {
            return Parsed.fail("格式不對：" + ex.getMessage());
        }
    }
}
