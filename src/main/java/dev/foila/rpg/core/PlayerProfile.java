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
        /** 技能列格數（技能模式下的快捷欄 1 到 8；第 9 格固定放技能模式物品）。 */
        public static final int LOADOUT_SLOTS = 8;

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


    // ---- 重設職業與管理員調整（皆會遞增 revision；呼叫端負責驗證與稽核紀錄） ----

    /** 重設職業的結果。 */
    public record ClassReset(String oldClass, int skillPointsRefunded, int attributePointsRefunded) {
    }

    /**
     * 重設職業：職業清空（可以重新選初始職業）、已學技能全部忘掉並退回技能點、技能列清空。
     * 等級與經驗保留。{@code refundAttributes} 為 true 時已分配的屬性點也全部退回。技能重置次數不變。
     */
    public synchronized ClassReset resetClass(SkillTree tree, boolean refundAttributes) {
        String old = classId;
        int sp = tree.pointsSpent(unlocked);
        unlocked.clear();
        skillPoints += sp;
        clearLoadout();
        int ap = refundAttributes ? refundAllocatedLocked() : 0;
        classId = null;
        revision++;
        return new ClassReset(old, sp, ap);
    }

    /** 已分配的屬性點全部退回成可分配點數；回傳退回的點數。 */
    public synchronized int refundAttributes() {
        int n = refundAllocatedLocked();
        if (n > 0) {
            revision++;
        }
        return n;
    }

    private int refundAllocatedLocked() {
        int n = 0;
        for (int v : allocated.values()) {
            n += Math.max(0, v);
        }
        allocated.clear();
        attributePoints += n;
        return n;
    }

    private void clearLoadout() {
        for (int i = 0; i < loadout.size(); i++) {
            loadout.set(i, "");
        }
    }

    /**
     * 管理員直接指定職業（可以是 null＝沒有職業）。{@code lineage} 是新職業與來源職業：
     * 不屬於新職業範圍的已學技能會忘掉並退回技能點，技能列上不再學會的技能會清掉。回傳退回的技能點。
     */
    public synchronized int setClassAndPrune(String newClassId, java.util.Set<String> lineage, SkillTree tree) {
        java.util.Set<String> keep = lineage == null ? java.util.Set.of() : lineage;
        java.util.Set<String> drop = new HashSet<>();
        for (String id : unlocked) {
            SkillTree.Skill s = tree.find(id).orElse(null);
            if (s == null || !keep.contains(s.classId())) {
                drop.add(id);
            }
        }
        int refund = tree.pointsSpent(drop);
        unlocked.removeAll(drop);
        skillPoints += refund;
        for (int i = 0; i < loadout.size(); i++) {
            if (!loadout.get(i).isEmpty() && !unlocked.contains(loadout.get(i))) {
                loadout.set(i, "");
            }
        }
        classId = newClassId;
        revision++;
        return refund;
    }

    /** 管理員：把某個屬性的已分配點數直接設成 value（0 以上，不動可分配點數）。 */
    public synchronized void setAllocated(PrimaryAttribute attr, int value) {
        if (value < 0) {
            throw new IllegalArgumentException("屬性數值不可為負數");
        }
        if (value == 0) {
            allocated.remove(attr);
        } else {
            allocated.put(attr, value);
        }
        revision++;
    }

    public synchronized int allocated(PrimaryAttribute attr) {
        return allocated.getOrDefault(attr, 0);
    }

    /** 管理員：直接設定可分配的屬性點（0 以上）。 */
    public synchronized void setAttributePoints(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("屬性點不可為負數");
        }
        attributePoints = value;
        revision++;
    }

    /** 管理員：直接設定技能點（0 以上）。 */
    public synchronized void setSkillPoints(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("技能點不可為負數");
        }
        skillPoints = value;
        revision++;
    }

    public synchronized int skillPoints() {
        return skillPoints;
    }

    public synchronized long xp() {
        return xp;
    }

    /** 管理員：忘掉全部技能、退回技能點、清空技能列（不算玩家的重置次數、不收費）。回傳退回的點數。 */
    public synchronized int adminResetSkills(SkillTree tree) {
        int refund = tree.pointsSpent(unlocked);
        unlocked.clear();
        skillPoints += refund;
        clearLoadout();
        revision++;
        return refund;
    }

    /** 管理員改等級的結果。{@code refunded} 為 true 表示降級時先退回了全部技能與屬性點。 */
    public record LevelChange(int fromLevel, int toLevel, long fromXp, long toXp, boolean refunded,
                              int skillPointsLost, int attributePointsLost) {
    }

    /**
     * 管理員直接設定經驗，等級依經驗曲線重算（不超過職業與全域上限）。
     * 升級：每升一級照常給技能點與屬性點。降級：先把技能與屬性全部退回成點數，再扣掉降掉的等級給過的點數（扣到 0 為止）。
     */
    public synchronized LevelChange setXp(long newXp, LevelCurve curve, int classMaxLevel,
                                          int skillPointsPerLevel, int attributePointsPerLevel, SkillTree tree) {
        if (newXp < 0) {
            throw new IllegalArgumentException("經驗不可為負數");
        }
        int cap = Math.min(curve.levelCap(), classMaxLevel);
        int target = Math.min(curve.levelForXp(newXp), cap);
        return changeLevel(target, newXp, skillPointsPerLevel, attributePointsPerLevel, tree);
    }

    /** 管理員直接設定等級（1 到上限），經驗設成剛好到達這一級的累計經驗。點數的增減同 {@link #setXp}。 */
    public synchronized LevelChange setLevel(int newLevel, LevelCurve curve, int classMaxLevel,
                                             int skillPointsPerLevel, int attributePointsPerLevel, SkillTree tree) {
        int cap = Math.min(curve.levelCap(), classMaxLevel);
        if (newLevel < 1 || newLevel > cap) {
            throw new IllegalArgumentException("等級必須介於 1 與 " + cap);
        }
        return changeLevel(newLevel, curve.totalXpForLevel(newLevel), skillPointsPerLevel, attributePointsPerLevel, tree);
    }

    private LevelChange changeLevel(int target, long newXp, int spPer, int apPer, SkillTree tree) {
        int fromLevel = level;
        long fromXp = xp;
        boolean refunded = false;
        int spLost = 0;
        int apLost = 0;
        if (target > level) {
            int gained = target - level;
            skillPoints += gained * spPer;
            attributePoints += gained * apPer;
        } else if (target < level) {
            int lost = level - target;
            // 先全部退回，避免已花掉的點數超過新等級能拿到的點數
            int sp = tree.pointsSpent(unlocked);
            unlocked.clear();
            skillPoints += sp;
            clearLoadout();
            refundAllocatedLocked();
            refunded = true;
            spLost = Math.min(skillPoints, lost * spPer);
            apLost = Math.min(attributePoints, lost * apPer);
            skillPoints -= spLost;
            attributePoints -= apLost;
        }
        level = target;
        xp = newXp;
        revision++;
        return new LevelChange(fromLevel, target, fromXp, newXp, refunded, spLost, apLost);
    }

    public synchronized String classId() {
        return classId;
    }

    public synchronized int level() {
        return level;
    }
}
