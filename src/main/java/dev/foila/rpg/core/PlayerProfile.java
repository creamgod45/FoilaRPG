package dev.foila.rpg.core;

import java.util.EnumMap;
import java.util.HashSet;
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
            long revision
    ) {
        public Snapshot {
            Objects.requireNonNull(uuid, "uuid");
            name = name == null ? "" : name;
            allocated = EnumCopy.copy(PrimaryAttribute.class, allocated);
            unlocked = Set.copyOf(unlocked == null ? Set.of() : unlocked);
            if (revision < 0) {
                throw new IllegalArgumentException("revision 不可為負數");
            }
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
    }

    public UUID uuid() {
        return uuid;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(uuid, name, classId, level, xp, skillPoints, attributePoints,
                Map.copyOf(allocated), Set.copyOf(unlocked), revision);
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

    public synchronized SkillTree.UnlockResult unlock(SkillTree tree, String skillId) {
        SkillTree.Skill skill = tree.find(skillId).orElse(null);
        SkillTree.UnlockResult result = tree.check(skill, classId, unlocked, skillPoints);
        if (result == SkillTree.UnlockResult.OK) {
            unlocked.add(skill.id());
            skillPoints -= skill.cost();
            revision++;
        }
        return result;
    }

    public synchronized String classId() {
        return classId;
    }

    public synchronized int level() {
        return level;
    }
}
