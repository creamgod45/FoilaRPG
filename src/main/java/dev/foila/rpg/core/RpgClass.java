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
 * @param resource    技能資源（怒氣、能量、法力）；進階職業沒寫時沿用來源職業
 * @param advanceLevel 進階職業：從來源職業轉職需要的等級（初始職業為 1）
 */
public record RpgClass(
        String id,
        String name,
        String description,
        boolean defaultClass,
        String parentClass,
        int maxLevel,
        Map<PrimaryAttribute, Double> base,
        Map<PrimaryAttribute, Double> growth,
        ResourceKind resource,
        int advanceLevel
) {

    /** 沒有資源與轉職等級的舊寫法（測試用）：資源為怒氣，轉職等級 1。 */
    public RpgClass(String id, String name, String description, boolean defaultClass, String parentClass,
                    int maxLevel, Map<PrimaryAttribute, Double> base, Map<PrimaryAttribute, Double> growth) {
        this(id, name, description, defaultClass, parentClass, maxLevel, base, growth, ResourceKind.RAGE, 1);
    }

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
        resource = resource == null ? ResourceKind.RAGE : resource;
        if (advanceLevel < 1) {
            throw new IllegalArgumentException("職業 " + id + " 的 advance-level 必須 >= 1");
        }
    }

    /** 是否為進階職業（有來源職業）。 */
    public boolean advanced() {
        return parentClass != null;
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
            for (RpgClass c : map.values()) {
                var seen = new java.util.HashSet<String>();
                String cur = c.id();
                while (cur != null && map.containsKey(cur)) {
                    if (!seen.add(cur)) {
                        problems.add("職業 " + c.id() + " 的進階來源形成循環");
                        break;
                    }
                    cur = map.get(cur).parentClass();
                }
                if (c.parentClass() != null && c.defaultClass()) {
                    problems.add("進階職業 " + c.id() + " 不能同時是初始職業（default: true）");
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

        /** 職業本身加上所有來源職業的 id（進階職業可以學來源職業的技能）。 */
        public java.util.Set<String> lineage(String classId) {
            var out = new java.util.LinkedHashSet<String>();
            String cur = classId;
            while (cur != null && byId.containsKey(cur) && out.add(cur)) {
                cur = byId.get(cur).parentClass();
            }
            return java.util.Set.copyOf(out);
        }

        /** 這個職業可以轉成的進階職業。 */
        public List<RpgClass> advancementsOf(String classId) {
            return byId.values().stream().filter(c -> classId != null && classId.equals(c.parentClass())).toList();
        }
    }
}
