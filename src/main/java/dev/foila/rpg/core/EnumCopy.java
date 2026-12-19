package dev.foila.rpg.core;

import java.util.EnumMap;
import java.util.Map;

/**
 * 安全地複製 enum 鍵的 Map。
 *
 * <p>直接 {@code new EnumMap<>(map)} 在來源為空 Map 時會拋出例外，
 * 而空的係數、空的基礎值都是合法設定，因此統一由這裡處理。
 */
final class EnumCopy {

    private EnumCopy() {
    }

    static <K extends Enum<K>, V> Map<K, V> copy(Class<K> type, Map<K, V> source) {
        EnumMap<K, V> out = new EnumMap<>(type);
        if (source != null) {
            out.putAll(source);
        }
        return Map.copyOf(out);
    }
}
