package dev.foila.rpg.admin;

import dev.foila.rpg.core.LevelCurve;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;

import java.util.Map;
import java.util.Set;

/**
 * 管理員對一份進度資料（某位玩家在某個進度群組）的操作。純資料邏輯，不依賴 Bukkit：
 * 由誰、在哪個執行緒、線上或離線套用，見 {@link AdminPlayerService}。
 *
 * <p>每個操作都先驗證，驗證失敗不改任何資料（回傳 {@link Result#ok()} 為 false）。
 */
public final class ProfileAdmin {

    /** 單次調整的上限（避免打錯字多打幾個 0）。 */
    public static final int MAX_AMOUNT = 1_000_000;
    public static final long MAX_XP = 10_000_000_000L;

    /** 操作需要的設定。 */
    public record Context(SkillTree tree, RpgClass.Registry classes, LevelCurve curve, int skillPointsPerLevel,
                          int attributePointsPerLevel, int levelCap) {
        int classMax(String classId) {
            RpgClass c = classId == null ? null : classes.find(classId).orElse(null);
            return c == null ? levelCap : Math.min(levelCap, c.maxLevel());
        }
    }

    /**
     * 操作結果。{@code classChanged} 表示職業或技能列變了（線上玩家要離開技能模式重畫圖示）。
     */
    public record Result(boolean ok, String message, boolean classChanged) {
        static Result fail(String msg) {
            return new Result(false, msg, false);
        }

        static Result ok(String msg) {
            return new Result(true, msg, false);
        }

        static Result okClass(String msg) {
            return new Result(true, msg, true);
        }
    }

    /** 增減方式。 */
    public enum Change {
        SET, ADD, TAKE;

        public static Change parse(String raw) {
            return switch (raw.toLowerCase(java.util.Locale.ROOT)) {
                case "set" -> SET;
                case "add", "give" -> ADD;
                case "take", "remove" -> TAKE;
                default -> null;
            };
        }

        long apply(long current, long amount) {
            return switch (this) {
                case SET -> amount;
                case ADD -> current + amount;
                case TAKE -> current - amount;
            };
        }

        String label() {
            return switch (this) {
                case SET -> "設成";
                case ADD -> "加";
                case TAKE -> "減";
            };
        }
    }

    private final Context ctx;

    public ProfileAdmin(Context ctx) {
        this.ctx = ctx;
    }

    public Context context() {
        return ctx;
    }

    /** 稽核紀錄用的一行摘要。 */
    public static String summary(PlayerProfile.Snapshot s) {
        StringBuilder sb = new StringBuilder();
        sb.append("class=").append(s.classId() == null ? "-" : s.classId())
                .append(" lv=").append(s.level()).append(" xp=").append(s.xp())
                .append(" sp=").append(s.skillPoints()).append(" ap=").append(s.attributePoints()).append(" alloc={");
        boolean first = true;
        for (Map.Entry<PrimaryAttribute, Integer> e : s.allocated().entrySet()) {
            if (e.getValue() == 0) {
                continue;
            }
            sb.append(first ? "" : ",").append(e.getKey().name()).append('=').append(e.getValue());
            first = false;
        }
        sb.append("} skills=").append(s.unlocked().size()).append(" rev=").append(s.revision());
        return sb.toString();
    }

    // ---- 職業 ----

    /** 重設職業（等級、經驗保留；技能退回；屬性依參數退回）。 */
    public Result resetClass(PlayerProfile p, boolean refundAttributes) {
        if (p.classId() == null) {
            return Result.fail("這位玩家還沒有職業");
        }
        PlayerProfile.ClassReset r = p.resetClass(ctx.tree(), refundAttributes);
        return Result.okClass("已重設職業（原本 " + className(r.oldClass()) + "）：退回技能點 " + r.skillPointsRefunded()
                + (refundAttributes ? "、屬性點 " + r.attributePointsRefunded() : "") + "，等級與經驗保留");
    }

    /** 代選職業：任何職業都可以（包含進階職業）；不屬於新職業範圍的技能退回點數。 */
    public Result setClass(PlayerProfile p, String classId) {
        RpgClass target = ctx.classes().find(classId).orElse(null);
        if (target == null) {
            return Result.fail("沒有這個職業：" + classId);
        }
        if (target.id().equals(p.classId())) {
            return Result.fail("已經是 " + target.name());
        }
        Set<String> lineage = ctx.classes().lineage(target.id());
        int refund = p.setClassAndPrune(target.id(), lineage, ctx.tree());
        String warn = target.advanced() && p.level() < target.advanceLevel()
                ? "（注意：等級 " + p.level() + " 低於轉職等級 " + target.advanceLevel() + "）" : "";
        return Result.okClass("職業改成 " + target.name() + (refund > 0 ? "，不屬於新職業的技能退回 " + refund + " 點" : "")
                + warn);
    }

    /** 轉職：照一般規則（來源職業、等級）；{@code force} 時略過等級與來源職業檢查（仍必須是進階職業）。 */
    public Result advance(PlayerProfile p, String classId, boolean force) {
        RpgClass target = ctx.classes().find(classId).orElse(null);
        if (target == null || !target.advanced()) {
            return Result.fail("不是進階職業：" + classId);
        }
        if (!force) {
            PlayerProfile.AdvanceResult r = p.checkAdvance(target);
            switch (r) {
                case WRONG_SOURCE_CLASS -> {
                    return Result.fail("目前職業 " + className(p.classId()) + " 不能轉成 " + target.name()
                            + "（要從 " + className(target.parentClass()) + " 轉，或加 force）");
                }
                case LEVEL_TOO_LOW -> {
                    return Result.fail("等級不夠（需要 " + target.advanceLevel() + "，或加 force）");
                }
                case NOT_ADVANCED_CLASS -> {
                    return Result.fail("不是進階職業：" + classId);
                }
                default -> {
                }
            }
            p.advance(target);
            return Result.okClass("已轉職為 " + target.name() + "（技能與點數保留）");
        }
        return setClass(p, target.id());
    }

    /** 取消轉職：回到來源職業，進階職業的技能退回點數。 */
    public Result revertAdvance(PlayerProfile p) {
        RpgClass cur = p.classId() == null ? null : ctx.classes().find(p.classId()).orElse(null);
        if (cur == null || !cur.advanced()) {
            return Result.fail("目前不是進階職業");
        }
        String parent = cur.parentClass();
        int refund = p.setClassAndPrune(parent, ctx.classes().lineage(parent), ctx.tree());
        return Result.okClass("已從 " + cur.name() + " 退回 " + className(parent) + "，退回技能點 " + refund);
    }

    // ---- 屬性 ----

    /** 某個屬性的已分配點數（不動可分配點數）。 */
    public Result allocated(PlayerProfile p, PrimaryAttribute attr, Change change, long amount) {
        Result bad = checkAmount(amount);
        if (bad != null) {
            return bad;
        }
        long next = change.apply(p.allocated(attr), amount);
        if (next < 0 || next > MAX_AMOUNT) {
            return Result.fail(attr.displayName() + "會變成 " + next + "，必須介於 0 與 " + MAX_AMOUNT);
        }
        p.setAllocated(attr, (int) next);
        return Result.ok(attr.displayName() + "（" + attr.name() + "）已分配點數" + change.label() + " " + amount
                + " → " + next);
    }

    /** 可分配的屬性點。 */
    public Result attributePoints(PlayerProfile p, Change change, long amount) {
        Result bad = checkAmount(amount);
        if (bad != null) {
            return bad;
        }
        long next = change.apply(p.attributePoints(), amount);
        if (next < 0 || next > MAX_AMOUNT) {
            return Result.fail("屬性點會變成 " + next + "，必須介於 0 與 " + MAX_AMOUNT);
        }
        p.setAttributePoints((int) next);
        return Result.ok("屬性點" + change.label() + " " + amount + " → " + next);
    }

    /** 已分配的屬性全部退回成屬性點。 */
    public Result refundAttributes(PlayerProfile p) {
        int n = p.refundAttributes();
        return n == 0 ? Result.fail("沒有已分配的屬性點") : Result.ok("退回 " + n + " 點屬性點");
    }

    // ---- 經驗與等級 ----

    public Result xp(PlayerProfile p, Change change, long amount) {
        if (amount < 0 || amount > MAX_XP) {
            return Result.fail("數值必須介於 0 與 " + MAX_XP);
        }
        long next = change.apply(p.xp(), amount);
        if (next < 0) {
            return Result.fail("經驗會變成負數（目前 " + p.xp() + "）");
        }
        PlayerProfile.LevelChange c = p.setXp(next, ctx.curve(), ctx.classMax(p.classId()), ctx.skillPointsPerLevel(),
                ctx.attributePointsPerLevel(), ctx.tree());
        return levelResult("經驗" + change.label() + " " + amount + "：", c);
    }

    public Result level(PlayerProfile p, Change change, long amount) {
        Result bad = checkAmount(amount);
        if (bad != null) {
            return bad;
        }
        long next = change.apply(p.level(), amount);
        int cap = ctx.classMax(p.classId());
        if (next < 1 || next > cap) {
            return Result.fail("等級會變成 " + next + "，必須介於 1 與 " + cap);
        }
        PlayerProfile.LevelChange c = p.setLevel((int) next, ctx.curve(), cap, ctx.skillPointsPerLevel(),
                ctx.attributePointsPerLevel(), ctx.tree());
        return levelResult("等級" + change.label() + " " + amount + "：", c);
    }

    private static Result levelResult(String head, PlayerProfile.LevelChange c) {
        StringBuilder sb = new StringBuilder(head).append("等級 ").append(c.fromLevel()).append(" → ").append(c.toLevel())
                .append("，經驗 ").append(c.fromXp()).append(" → ").append(c.toXp());
        if (c.refunded()) {
            sb.append("。降級：技能與屬性已全部退回成點數，再扣掉 ").append(c.skillPointsLost()).append(" 技能點、")
                    .append(c.attributePointsLost()).append(" 屬性點");
        }
        return c.refunded() ? Result.okClass(sb.toString()) : Result.ok(sb.toString());
    }

    // ---- 技能 ----

    public Result skillPoints(PlayerProfile p, Change change, long amount) {
        Result bad = checkAmount(amount);
        if (bad != null) {
            return bad;
        }
        long next = change.apply(p.skillPoints(), amount);
        if (next < 0 || next > MAX_AMOUNT) {
            return Result.fail("技能點會變成 " + next + "，必須介於 0 與 " + MAX_AMOUNT);
        }
        p.setSkillPoints((int) next);
        return Result.ok("技能點" + change.label() + " " + amount + " → " + next);
    }

    /** 免費重置技能樹（不算進玩家的重置次數）。 */
    public Result resetSkills(PlayerProfile p) {
        int refund = p.adminResetSkills(ctx.tree());
        return Result.okClass("技能樹已重置，退回 " + refund + " 點技能點（不收費、不算重置次數）");
    }

    private static Result checkAmount(long amount) {
        if (amount < 0 || amount > MAX_AMOUNT) {
            return Result.fail("數值必須介於 0 與 " + MAX_AMOUNT);
        }
        return null;
    }

    private String className(String id) {
        if (id == null) {
            return "沒有職業";
        }
        return ctx.classes().find(id).map(RpgClass::name).orElse(id);
    }
}
