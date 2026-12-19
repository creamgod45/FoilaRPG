package dev.foila.rpg.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 職業定義（純資料）：五個基本屬性的起始值與每級成長。
 *
 * @param id          內部 id，例如 warrior
 * @param name        顯示名稱
 * @param description 說明文字
 * @param defaultClass 是否為玩家可直接選擇的初始職業
 * @param parentClass 進階來源職業 id，沒有則為 null
 * @param maxLevel    此職業可達到的等級（不可超過全域 levelCap）
 * @param base        1 級時的基本屬性值
 * @param growth      每升 1 級增加的基本屬性值（可為小數）
 */
public record RpgClass(
        String id,
        String name,
        String description,
        boolean defaultClass,
        String parentClass,
        int maxLevel,
        Map<PrimaryAttribute, Double> base,
        Map<PrimaryAttribute, Double> growth
) {

    public RpgClass {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        if (id.isBlank()) {
            throw new IllegalArgumentException("職業 id 不可為空");
        }
        if (maxLevel < 1) {
            throw new IllegalArgumentException("職業 " + id + " 的 maxLevel 必須 >= 1");
        }
        description = description == null ? "" : description;
        base = EnumCopy.copy(PrimaryAttribute.class, base);
        growth = EnumCopy.copy(PrimaryAttribute.class, growth);
    }

    /** 1 級起的基本屬性值（不含玩家自行分配的點數）。 */
    public double baseValue(PrimaryAttribute attr, int level) {
        int levelsAbove = Math.max(0, level - 1);
        return base.getOrDefault(attr, 0.0) + growth.getOrDefault(attr, 0.0) * levelsAbove;
    }

    /** 職業登記表；建立時檢查 id 重複與進階來源是否存在。 */
    public static final class Registry {
        private final Map<String, RpgClass> byId;

        public Registry(List<RpgClass> classes) {
            var map = new LinkedHashMap<String, RpgClass>();
            for (RpgClass c : classes) {
                if (map.put(c.id(), c) != null) {
                    throw new IllegalArgumentException("職業 id 重複：" + c.id());
                }
            }
            List<String> problems = new ArrayList<>();
            for (RpgClass c : map.values()) {
                if (c.parentClass() != null && !map.containsKey(c.parentClass())) {
                    problems.add("職業 " + c.id() + " 的進階來源 " + c.parentClass() + " 不存在");
                }
            }
            if (!problems.isEmpty()) {
                throw new IllegalArgumentException(String.join("；", problems));
            }
            this.byId = Map.copyOf(map);
        }

        public Optional<RpgClass> find(String id) {
            return Optional.ofNullable(byId.get(id));
        }

        public boolean exists(String id) {
            return byId.containsKey(id);
        }

        public List<RpgClass> all() {
            return List.copyOf(byId.values());
        }
    }
}
