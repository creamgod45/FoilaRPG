package dev.foila.rpg.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 技能樹（純邏輯）。技能由資料檔定義，載入時一次驗證：
 * id 唯一、所屬職業存在、前置技能存在且屬於同一條職業線、無循環前置、點數成本 >= 1、層級有門檻設定。
 *
 * <p>結構（設計文件「技能樹」）：每個職業 3 條分支（branch），節點分層（tier）；
 * 某分支第 N 層的節點要在<b>同一分支</b>投入 {@link #tierPoints()} 指定的點數後才能學。
 * 進階職業（30 級轉職）可以學來源職業的技能，也有自己的技能。
 */
public final class SkillTree {

    /** 技能種類。 */
    public enum Type {
        /** 被動：學會後永久套用屬性修飾。 */
        PASSIVE,
        /** 主動：裝到技能列，在技能模式按 1 到 8 施放。 */
        ACTIVE,
        /** 終極：同主動，通常放在分支最後一層。 */
        ULTIMATE;

        public static Type parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return PASSIVE;
            }
            return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "passive" -> PASSIVE;
                case "active" -> ACTIVE;
                case "ultimate" -> ULTIMATE;
                default -> throw new IllegalArgumentException("未知的技能種類：" + raw + "（passive、active、ultimate）");
            };
        }

        public boolean castable() {
            return this != PASSIVE;
        }
    }

    /**
     * 技能定義。
     *
     * @param branch   分支 id（同一職業內的分支名稱，例如 guard、fury）
     * @param tier     層級（1 起算）
     * @param minLevel 學習需要的角色等級
     * @param active   主動與終極技能的施放規格；被動技能為 null
     * @param description 說明文字
     */
    public record Skill(
            String id,
            String classId,
            String name,
            int cost,
            List<String> requires,
            List<StatModifier> modifiers,
            String branch,
            int tier,
            Type type,
            int minLevel,
            ActiveSkill active,
            String description
    ) {
        public Skill {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(classId, "classId");
            name = name == null ? id : name;
            requires = List.copyOf(requires == null ? List.of() : requires);
            modifiers = List.copyOf(modifiers == null ? List.of() : modifiers);
            branch = branch == null || branch.isBlank() ? "core" : branch;
            type = type == null ? Type.PASSIVE : type;
            description = description == null ? "" : description;
            if (tier < 1) {
                throw new IllegalArgumentException("技能 " + id + " 的 tier 必須 >= 1");
            }
            if (minLevel < 1) {
                throw new IllegalArgumentException("技能 " + id + " 的 level 必須 >= 1");
            }
            if (type.castable() && active == null) {
                throw new IllegalArgumentException("技能 " + id + " 是 " + type + "，缺少 cost、cooldown 與 effects");
            }
            if (!type.castable() && active != null) {
                throw new IllegalArgumentException("被動技能 " + id + " 不能有 effects");
            }
        }

        /** 舊格式（只有被動屬性修飾）：分支 core、第 1 層、被動、1 級可學。 */
        public Skill(String id, String classId, String name, int cost, List<String> requires,
                     List<StatModifier> modifiers) {
            this(id, classId, name, cost, requires, modifiers, "core", 1, Type.PASSIVE, 1, null, "");
        }
    }

    /** 解鎖結果。 */
    public enum UnlockResult {
        OK, UNKNOWN_SKILL, WRONG_CLASS, ALREADY_UNLOCKED, MISSING_PREREQUISITE, NOT_ENOUGH_POINTS,
        /** 角色等級不足。 */
        LEVEL_TOO_LOW,
        /** 同一分支投入的點數還不夠開這一層。 */
        TIER_LOCKED,
        /** 已經學了上限數量的終極技能（每條分支一個終極技能，只能選一個）。 */
        ULTIMATE_LIMIT
    }

    /** 預設層級門檻：第 1 層 0 點、第 2 層 5 點、第 3 層 10 點、第 4 層（終極）20 點。 */
    public static final Map<Integer, Integer> DEFAULT_TIER_POINTS = Map.of(1, 0, 2, 5, 3, 10, 4, 20);

    private final Map<String, Skill> byId;
    private final Map<Integer, Integer> tierPoints;
    private final int maxUltimates;

    public SkillTree(List<Skill> skills, Set<String> classIds) {
        this(skills, classIds, Map.of(), DEFAULT_TIER_POINTS, Integer.MAX_VALUE);
    }

    public SkillTree(List<Skill> skills, Set<String> classIds, Map<String, String> parents,
                     Map<Integer, Integer> tierPoints) {
        this(skills, classIds, parents, tierPoints, Integer.MAX_VALUE);
    }

    /**
     * @param parents    職業 → 來源職業（進階職業的前置技能可以屬於來源職業）
     * @param tierPoints 層級 → 該分支需要先投入的點數
     * @param maxUltimates 一個角色最多學幾個終極技能
     */
    public SkillTree(List<Skill> skills, Set<String> classIds, Map<String, String> parents,
                     Map<Integer, Integer> tierPoints, int maxUltimates) {
        var map = new HashMap<String, Skill>();
        var problems = new ArrayList<String>();
        this.maxUltimates = maxUltimates;
        if (maxUltimates < 0) {
            problems.add("max-ultimates 不可為負數");
        }
        this.tierPoints = Map.copyOf(new TreeMap<>(tierPoints));
        if (!this.tierPoints.containsKey(1)) {
            problems.add("tier-points 缺少第 1 層");
        }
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
            if (!this.tierPoints.containsKey(s.tier())) {
                problems.add("技能 " + s.id() + " 的 tier " + s.tier() + " 沒有設定門檻（tier-points）");
            }
            Set<String> line = lineage(s.classId(), parents);
            for (String req : s.requires()) {
                Skill r = map.get(req);
                if (r == null) {
                    problems.add("技能 " + s.id() + " 的前置 " + req + " 不存在");
                } else if (!line.contains(r.classId())) {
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

    private static Set<String> lineage(String classId, Map<String, String> parents) {
        Set<String> out = new LinkedHashSet<>();
        String cur = classId;
        while (cur != null && out.add(cur)) {
            cur = parents.get(cur);
        }
        return out;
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

    public Map<Integer, Integer> tierPoints() {
        return tierPoints;
    }

    public int maxUltimates() {
        return maxUltimates;
    }

    public List<Skill> forClass(String classId) {
        return byId.values().stream()
                .filter(s -> s.classId().equals(classId))
                .sorted((a, b) -> a.branch().equals(b.branch())
                        ? (a.tier() != b.tier() ? Integer.compare(a.tier(), b.tier()) : a.id().compareTo(b.id()))
                        : a.branch().compareTo(b.branch()))
                .toList();
    }

    /** 職業線上（職業本身與來源職業）所有技能。 */
    public List<Skill> forLineage(Collection<String> classIds) {
        List<Skill> out = new ArrayList<>();
        for (String c : classIds) {
            out.addAll(forClass(c));
        }
        return out;
    }

    public List<Skill> all() {
        return List.copyOf(byId.values());
    }

    /** 在某職業的某分支已投入的技能點（已學會技能的 cost 總和）。 */
    public int pointsInBranch(String classId, String branch, Set<String> unlocked) {
        int sum = 0;
        for (String id : unlocked) {
            Skill s = byId.get(id);
            if (s != null && s.classId().equals(classId) && s.branch().equals(branch)) {
                sum += s.cost();
            }
        }
        return sum;
    }

    /** 已學會技能的點數總和（重置時退回這麼多點）。 */
    public int pointsSpent(Set<String> unlocked) {
        int sum = 0;
        for (String id : unlocked) {
            Skill s = byId.get(id);
            if (s != null) {
                sum += s.cost();
            }
        }
        return sum;
    }

    /** 判斷玩家能否解鎖技能（舊介面：只看職業本身、不檢查等級）。 */
    public UnlockResult check(Skill skill, String playerClass, Set<String> unlocked, int points) {
        return check(skill, playerClass == null ? Set.of() : Set.of(playerClass), Integer.MAX_VALUE, unlocked, points);
    }

    /**
     * 判斷玩家能否解鎖技能（不修改狀態）。
     *
     * @param lineage 玩家職業與其來源職業的 id
     * @param level   玩家等級
     */
    public UnlockResult check(Skill skill, Set<String> lineage, int level, Set<String> unlocked, int points) {
        if (skill == null) {
            return UnlockResult.UNKNOWN_SKILL;
        }
        if (lineage == null || !lineage.contains(skill.classId())) {
            return UnlockResult.WRONG_CLASS;
        }
        if (unlocked.contains(skill.id())) {
            return UnlockResult.ALREADY_UNLOCKED;
        }
        if (level < skill.minLevel()) {
            return UnlockResult.LEVEL_TOO_LOW;
        }
        int need = tierPoints.getOrDefault(skill.tier(), Integer.MAX_VALUE);
        if (pointsInBranch(skill.classId(), skill.branch(), unlocked) < need) {
            return UnlockResult.TIER_LOCKED;
        }
        if (!unlocked.containsAll(skill.requires())) {
            return UnlockResult.MISSING_PREREQUISITE;
        }
        if (skill.type() == Type.ULTIMATE && unlocked.stream().map(byId::get)
                .filter(u -> u != null && u.type() == Type.ULTIMATE).count() >= maxUltimates) {
            return UnlockResult.ULTIMATE_LIMIT;
        }
        if (points < skill.cost()) {
            return UnlockResult.NOT_ENOUGH_POINTS;
        }
        return UnlockResult.OK;
    }
}
