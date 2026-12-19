package dev.foila.rpg.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 技能樹（純邏輯）。技能由資料檔定義，載入時一次驗證：
 * id 唯一、所屬職業存在、前置技能存在且同職業、無循環前置、點數成本 >= 1。
 */
public final class SkillTree {

    /** 技能定義。 */
    public record Skill(
            String id,
            String classId,
            String name,
            int cost,
            List<String> requires,
            List<StatModifier> modifiers
    ) {
        public Skill {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(classId, "classId");
            name = name == null ? id : name;
            requires = List.copyOf(requires == null ? List.of() : requires);
            modifiers = List.copyOf(modifiers == null ? List.of() : modifiers);
        }
    }

    /** 解鎖結果。 */
    public enum UnlockResult {
        OK, UNKNOWN_SKILL, WRONG_CLASS, ALREADY_UNLOCKED, MISSING_PREREQUISITE, NOT_ENOUGH_POINTS
    }

    private final Map<String, Skill> byId;

    public SkillTree(List<Skill> skills, Set<String> classIds) {
        var map = new HashMap<String, Skill>();
        var problems = new ArrayList<String>();
        for (Skill s : skills) {
            if (map.put(s.id(), s) != null) {
                problems.add("技能 id 重複：" + s.id());
            }
        }
        for (Skill s : map.values()) {
            if (!classIds.contains(s.classId())) {
                problems.add("技能 " + s.id() + " 的職業 " + s.classId() + " 不存在");
            }
            if (s.cost() < 1) {
                problems.add("技能 " + s.id() + " 的點數成本必須 >= 1");
            }
            for (String req : s.requires()) {
                Skill r = map.get(req);
                if (r == null) {
                    problems.add("技能 " + s.id() + " 的前置 " + req + " 不存在");
                } else if (!r.classId().equals(s.classId())) {
                    problems.add("技能 " + s.id() + " 的前置 " + req + " 屬於不同職業");
                }
            }
        }
        findCycles(map, problems);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("技能樹設定有誤：" + String.join("；", problems));
        }
        this.byId = Map.copyOf(map);
    }

    private static void findCycles(Map<String, Skill> map, List<String> problems) {
        Set<String> done = new HashSet<>();
        for (String start : map.keySet()) {
            Set<String> onPath = new HashSet<>();
            if (hasCycle(start, map, onPath, done)) {
                problems.add("技能前置出現循環（起點 " + start + "）");
                return;
            }
        }
    }

    private static boolean hasCycle(String id, Map<String, Skill> map, Set<String> onPath, Set<String> done) {
        if (done.contains(id)) {
            return false;
        }
        if (!onPath.add(id)) {
            return true;
        }
        Skill s = map.get(id);
        if (s != null) {
            for (String req : s.requires()) {
                if (map.containsKey(req) && hasCycle(req, map, onPath, done)) {
                    return true;
                }
            }
        }
        onPath.remove(id);
        done.add(id);
        return false;
    }

    public Optional<Skill> find(String id) {
        return Optional.ofNullable(byId.get(id));
    }

    public List<Skill> forClass(String classId) {
        return byId.values().stream()
                .filter(s -> s.classId().equals(classId))
                .sorted((a, b) -> a.id().compareTo(b.id()))
                .toList();
    }

    public List<Skill> all() {
        return List.copyOf(byId.values());
    }

    /** 判斷某職業的玩家能否解鎖技能（不修改狀態）。 */
    public UnlockResult check(Skill skill, String playerClass, Set<String> unlocked, int points) {
        if (skill == null) {
            return UnlockResult.UNKNOWN_SKILL;
        }
        if (playerClass == null || !skill.classId().equals(playerClass)) {
            return UnlockResult.WRONG_CLASS;
        }
        if (unlocked.contains(skill.id())) {
            return UnlockResult.ALREADY_UNLOCKED;
        }
        if (!unlocked.containsAll(skill.requires())) {
            return UnlockResult.MISSING_PREREQUISITE;
        }
        if (points < skill.cost()) {
            return UnlockResult.NOT_ENOUGH_POINTS;
        }
        return UnlockResult.OK;
    }
}
