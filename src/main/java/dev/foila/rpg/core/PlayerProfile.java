package dev.foila.rpg.core;

import java.util.EnumMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 玩家的 RPG 狀態。變更方法皆 synchronized：經驗與屬性可能來自不同區域執行緒，
 * 外部讀取一律透過 {@link #snapshot()} 取得不可變副本。
 */
public final class PlayerProfile {

    /**
     * 不可變快照。{@code allocated} 是玩家用屬性點分配的數值（不含職業的起始值與成長）。
     *
     * <p>{@code revision} 是資料版本：每次變更都會遞增，存檔時只有比資料庫中更新的版本才會寫入，
     * 防止較舊的快照晚到而蓋掉較新的資料。新玩家（資料庫中沒有資料）為 0。
     */
    public record Snapshot(
            UUID uuid,
            String name,
            String classId,
            int level,
            long xp,
            int skillPoints,
            int attributePoints,
            Map<PrimaryAttribute, Integer> allocated,
            Set<String> unlocked,
            long revision,
            List<String> loadout,
            int skillResets
    ) {
        /** 技能列格數（技能模式下的快捷欄 1 到 4）。 */
        public static final int LOADOUT_SLOTS = 4;

        public Snapshot {
            Objects.requireNonNull(uuid, "uuid");
            name = name == null ? "" : name;
            allocated = EnumCopy.copy(PrimaryAttribute.class, allocated);
            unlocked = Set.copyOf(unlocked == null ? Set.of() : unlocked);
            if (revision < 0) {
                throw new IllegalArgumentException("revision 不可為負數");
            }
            loadout = normalizeLoadout(loadout);
            skillResets = Math.max(0, skillResets);
        }

        /** 沒有技能列與重置次數的舊寫法。 */
        public Snapshot(UUID uuid, String name, String classId, int level, long xp, int skillPoints,
                        int attributePoints, Map<PrimaryAttribute, Integer> allocated, Set<String> unlocked,
                        long revision) {
            this(uuid, name, classId, level, xp, skillPoints, attributePoints, allocated, unlocked, revision,
                    List.of(), 0);
        }

        /** 不含資料版本的快照（revision 0），供推算與測試使用。 */
        public Snapshot(UUID uuid, String name, String classId, int level, long xp, int skillPoints,
                        int attributePoints, Map<PrimaryAttribute, Integer> allocated, Set<String> unlocked) {
            this(uuid, name, classId, level, xp, skillPoints, attributePoints, allocated, unlocked, 0L);
        }
    }

    private final UUID uuid;
    private String name;
    private String classId;
    private int level;
    private long xp;
    private int skillPoints;
    private int attributePoints;
    private final Map<PrimaryAttribute, Integer> allocated = new EnumMap<>(PrimaryAttribute.class);
    private final Set<String> unlocked;
    private long revision;
    private final List<String> loadout;
    private int skillResets;

    /** 技能列固定 {@link Snapshot#LOADOUT_SLOTS} 格，空格是 ""。 */
    static List<String> normalizeLoadout(List<String> raw) {
        List<String> out = new ArrayList<>(Snapshot.LOADOUT_SLOTS);
        for (int i = 0; i < Snapshot.LOADOUT_SLOTS; i++) {
            String v = raw != null && i < raw.size() && raw.get(i) != null ? raw.get(i).trim() : "";
            out.add(v);
        }
        return List.copyOf(out);
    }

    public PlayerProfile(UUID uuid, String name) {
        this(new Snapshot(uuid, name, null, 1, 0L, 0, 0, Map.of(), Set.of()));
    }

    public PlayerProfile(Snapshot s) {
        this.uuid = s.uuid();
        this.name = s.name();
        this.classId = s.classId();
        this.level = Math.max(1, s.level());
        this.xp = Math.max(0L, s.xp());
        this.skillPoints = Math.max(0, s.skillPoints());
        this.attributePoints = Math.max(0, s.attributePoints());
        this.allocated.putAll(s.allocated());
        this.unlocked = new HashSet<>(s.unlocked());
        this.revision = s.revision();
        this.loadout = new ArrayList<>(s.loadout());
        this.skillResets = s.skillResets();
    }

    public UUID uuid() {
        return uuid;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(uuid, name, classId, level, xp, skillPoints, attributePoints,
                Map.copyOf(allocated), Set.copyOf(unlocked), revision, List.copyOf(loadout), skillResets);
    }

    /** 目前的資料版本。 */
    public synchronized long revision() {
        return revision;
    }

    /** 更新玩家名稱（改名後登入時使用）；名稱有變才遞增版本。 */
    public synchronized void updateName(String newName) {
        String n = newName == null ? "" : newName;
        if (!n.equals(this.name)) {
            this.name = n;
            revision++;
        }
    }

    /** 選擇初始職業。只能在尚未選過職業時進行，且目標必須是 defaultClass。 */
    public synchronized boolean chooseClass(RpgClass target) {
        if (classId != null || target == null || !target.defaultClass()) {
            return false;
        }
        this.classId = target.id();
        revision++;
        return true;
    }

    /**
     * 增加經驗並重算等級。回傳本次升上的級數。每升一級獲得技能點與屬性點。
     */
    public synchronized int addXp(long amount, LevelCurve curve, int classMaxLevel,
                                  int skillPointsPerLevel, int attributePointsPerLevel) {
        if (amount <= 0) {
            return 0;
        }
        int cap = Math.min(curve.levelCap(), classMaxLevel);
        this.xp += amount;
        revision++;
        int newLevel = Math.min(curve.levelForXp(xp), cap);
        int gained = Math.max(0, newLevel - level);
        if (gained > 0) {
            this.level = newLevel;
            this.skillPoints += gained * skillPointsPerLevel;
            this.attributePoints += gained * attributePointsPerLevel;
        }
        return gained;
    }

    /** 把一點屬性點分配到指定基本屬性。 */
    public synchronized boolean spendAttributePoint(PrimaryAttribute attr) {
        if (attributePoints < 1) {
            return false;
        }
        attributePoints--;
        allocated.merge(attr, 1, Integer::sum);
        revision++;
        return true;
    }

    /** 一次把最多 {@code count} 點屬性點分配到同一個屬性；回傳實際分配的點數（屬性點不夠時分配剩下的）。 */
    public synchronized int spendAttributePoints(PrimaryAttribute attr, int count) {
        int n = Math.min(Math.max(0, count), attributePoints);
        if (n == 0) {
            return 0;
        }
        attributePoints -= n;
        allocated.merge(attr, n, Integer::sum);
        revision++;
        return n;
    }

    /** 屬性點剩幾點。 */
    public synchronized int attributePoints() {
        return attributePoints;
    }

    public synchronized SkillTree.UnlockResult unlock(SkillTree tree, String skillId) {
        return unlock(tree, skillId, classId == null ? Set.of() : Set.of(classId));
    }

    /** 學技能。{@code lineage} 是玩家職業與來源職業（進階職業可學來源職業的技能）。 */
    public synchronized SkillTree.UnlockResult unlock(SkillTree tree, String skillId, Set<String> lineage) {
        SkillTree.Skill skill = tree.find(skillId).orElse(null);
        SkillTree.UnlockResult result = tree.check(skill, lineage, level, unlocked, skillPoints);
        if (result == SkillTree.UnlockResult.OK) {
            unlocked.add(skill.id());
            skillPoints -= skill.cost();
            revision++;
        }
        return result;
    }

    /** 轉職結果。 */
    public enum AdvanceResult { OK, NOT_ADVANCED_CLASS, WRONG_SOURCE_CLASS, LEVEL_TOO_LOW }

    /** 30 級進階：目前職業必須是 target 的來源職業，等級達到 target 的 advance-level。技能與點數保留。 */
    public synchronized AdvanceResult advance(RpgClass target) {
        AdvanceResult r = checkAdvance(target);
        if (r != AdvanceResult.OK) {
            return r;
        }
        classId = target.id();
        revision++;
        return AdvanceResult.OK;
    }

    /** 檢查能不能轉成 target（不改變任何資料）。 */
    public synchronized AdvanceResult checkAdvance(RpgClass target) {
        if (target == null || target.parentClass() == null) {
            return AdvanceResult.NOT_ADVANCED_CLASS;
        }
        if (!target.parentClass().equals(classId)) {
            return AdvanceResult.WRONG_SOURCE_CLASS;
        }
        if (level < target.advanceLevel()) {
            return AdvanceResult.LEVEL_TOO_LOW;
        }
        return AdvanceResult.OK;
    }

    /** 把技能放進技能列的某一格（0 起算）；skillId 為空字串表示清空。呼叫端負責檢查技能可施放且已學會。 */
    public synchronized boolean bind(int slot, String skillId) {
        if (slot < 0 || slot >= Snapshot.LOADOUT_SLOTS) {
            return false;
        }
        String id = skillId == null ? "" : skillId;
        if (!id.isEmpty() && !unlocked.contains(id)) {
            return false;
        }
        // 同一個技能只放一格
        for (int i = 0; i < loadout.size(); i++) {
            if (!id.isEmpty() && id.equals(loadout.get(i))) {
                loadout.set(i, "");
            }
        }
        loadout.set(slot, id);
        revision++;
        return true;
    }

    public synchronized List<String> loadout() {
        return List.copyOf(loadout);
    }

    public synchronized int skillResets() {
        return skillResets;
    }

    public synchronized Set<String> unlocked() {
        return Set.copyOf(unlocked);
    }

    /**
     * 重置技能樹：已學會的技能全部忘掉、技能點退回、技能列清空，重置次數 + 1。
     * 回傳退回的點數。費用由呼叫端先扣（價格依 {@link #skillResets()} 計算）。
     */
    public synchronized int resetSkills(SkillTree tree) {
        int refund = tree.pointsSpent(unlocked);
        unlocked.clear();
        skillPoints += refund;
        for (int i = 0; i < loadout.size(); i++) {
            loadout.set(i, "");
        }
        skillResets++;
        revision++;
        return refund;
    }

    public synchronized String classId() {
        return classId;
    }

    public synchronized int level() {
        return level;
    }
}
