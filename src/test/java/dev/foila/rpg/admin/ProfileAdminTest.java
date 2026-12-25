package dev.foila.rpg.admin;

import dev.foila.rpg.core.ActiveSkill;
import dev.foila.rpg.core.LevelCurve;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.ResourceKind;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillEffect;
import dev.foila.rpg.core.SkillTree;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 重設職業、管理員調整職業／屬性／經驗／等級／技能點：保留什麼、退回什麼、驗證失敗時不改資料。 */
class ProfileAdminTest {

    private static final ActiveSkill HIT = new ActiveSkill(10, 5,
            List.of(new SkillEffect.Damage(SkillEffect.Scale.ATK, 1.5, 0, SkillEffect.Target.SINGLE, 4, 4, false)));

    private static SkillTree.Skill node(String id, String cls, String branch, int cost, SkillTree.Type type) {
        return new SkillTree.Skill(id, cls, id, cost, List.of(), List.of(), branch, 1, type, 1,
                type.castable() ? HIT : null, "");
    }

    private static final RpgClass.Registry CLASSES = new RpgClass.Registry(List.of(
            new RpgClass("warrior", "戰士", "", true, null, 60, Map.of(), Map.of()),
            new RpgClass("mage", "法師", "", true, null, 60, Map.of(), Map.of()),
            new RpgClass("guardian", "守護者", "", false, "warrior", 60, Map.of(), Map.of(), ResourceKind.RAGE, 30)));

    private static final SkillTree TREE = new SkillTree(List.of(
            node("w1", "warrior", "a", 2, SkillTree.Type.ACTIVE),
            node("w2", "warrior", "a", 1, SkillTree.Type.PASSIVE),
            node("g1", "guardian", "g", 3, SkillTree.Type.ACTIVE),
            node("m1", "mage", "m", 1, SkillTree.Type.ACTIVE)
    ), Set.of("warrior", "mage", "guardian"), Map.of("guardian", "warrior"), Map.of(1, 0), 1);

    private static final LevelCurve CURVE = new LevelCurve(60, 50, 12);
    private static final ProfileAdmin ADMIN = new ProfileAdmin(new ProfileAdmin.Context(TREE, CLASSES, CURVE, 1, 3, 60));

    /** 35 級守護者：學了 w1、w2、g1（共 6 點）、技能列放 w1 與 g1、分配了 STR 10、VIT 5。 */
    private static PlayerProfile guardian() {
        long xp = CURVE.totalXpForLevel(35) + 7;
        return new PlayerProfile(new PlayerProfile.Snapshot(UUID.randomUUID(), "p", "guardian", 35, xp, 4, 2,
                Map.of(PrimaryAttribute.STR, 10, PrimaryAttribute.VIT, 5), Set.of("w1", "w2", "g1"), 7,
                List.of("w1", "", "g1"), 2));
    }

    @Test
    void resetClassKeepsLevelAndXpAndRefundsEverything() {
        PlayerProfile p = guardian();
        long xp = p.xp();
        ProfileAdmin.Result r = ADMIN.resetClass(p, true);
        Assertions.assertTrue(r.ok() && r.classChanged(), r.message());
        PlayerProfile.Snapshot s = p.snapshot();
        Assertions.assertNull(s.classId());
        Assertions.assertEquals(35, s.level());
        Assertions.assertEquals(xp, s.xp());
        Assertions.assertEquals(4 + 6, s.skillPoints(), "技能點退回");
        Assertions.assertEquals(2 + 15, s.attributePoints(), "屬性點退回");
        Assertions.assertEquals(Set.of(), s.unlocked());
        Assertions.assertTrue(s.loadout().stream().allMatch(String::isEmpty));
        Assertions.assertEquals(8, s.loadout().size());
        Assertions.assertEquals(2, s.skillResets(), "重設職業不算技能重置次數");
        Assertions.assertEquals(8, s.revision());
        Assertions.assertTrue(s.allocated().values().stream().allMatch(v -> v == 0));
    }

    @Test
    void resetClassCanKeepAttributesAndChooseAgain() {
        PlayerProfile p = guardian();
        ADMIN.resetClass(p, false);
        Assertions.assertEquals(2, p.snapshot().attributePoints());
        Assertions.assertEquals(10, p.allocated(PrimaryAttribute.STR));
        Assertions.assertTrue(p.chooseClass(CLASSES.find("mage").orElseThrow()), "重設後可以重新選初始職業");
        Assertions.assertFalse(ADMIN.resetClass(new PlayerProfile(UUID.randomUUID(), "x"), true).ok(), "沒有職業不能重設");
    }

    @Test
    void setClassPrunesSkillsOutsideNewLineage() {
        PlayerProfile p = guardian();
        ProfileAdmin.Result r = ADMIN.setClass(p, "warrior");
        Assertions.assertTrue(r.ok(), r.message());
        PlayerProfile.Snapshot s = p.snapshot();
        Assertions.assertEquals("warrior", s.classId());
        Assertions.assertEquals(Set.of("w1", "w2"), s.unlocked(), "守護者的 g1 退回");
        Assertions.assertEquals(4 + 3, s.skillPoints());
        Assertions.assertEquals(List.of("w1", "", "", "", "", "", "", ""), s.loadout());
        Assertions.assertFalse(ADMIN.setClass(p, "nope").ok());
        Assertions.assertFalse(ADMIN.setClass(p, "warrior").ok(), "同一個職業");
    }

    @Test
    void advanceFollowsRulesUnlessForced() {
        PlayerProfile low = new PlayerProfile(new PlayerProfile.Snapshot(UUID.randomUUID(), "p", "warrior", 10, 0, 0, 0,
                Map.of(), Set.of("w1"), 0, List.of(), 0));
        Assertions.assertFalse(ADMIN.advance(low, "guardian", false).ok(), "等級不夠");
        Assertions.assertEquals("warrior", low.classId());
        Assertions.assertTrue(ADMIN.advance(low, "guardian", true).ok(), "force 略過等級");
        Assertions.assertEquals("guardian", low.classId());
        Assertions.assertEquals(Set.of("w1"), low.unlocked(), "轉職保留來源職業技能");
        Assertions.assertFalse(ADMIN.advance(low, "mage", true).ok(), "不是進階職業");

        PlayerProfile g = guardian();
        ProfileAdmin.Result r = ADMIN.revertAdvance(g);
        Assertions.assertTrue(r.ok(), r.message());
        Assertions.assertEquals("warrior", g.classId());
        Assertions.assertEquals(Set.of("w1", "w2"), g.unlocked());
        Assertions.assertFalse(ADMIN.revertAdvance(g).ok(), "已經不是進階職業");
    }

    @Test
    void attributesAndPointsAreValidated() {
        PlayerProfile p = guardian();
        Assertions.assertTrue(ADMIN.allocated(p, PrimaryAttribute.STR, ProfileAdmin.Change.ADD, 5).ok());
        Assertions.assertEquals(15, p.allocated(PrimaryAttribute.STR));
        long rev = p.revision();
        Assertions.assertFalse(ADMIN.allocated(p, PrimaryAttribute.STR, ProfileAdmin.Change.TAKE, 16).ok(), "不可變負數");
        Assertions.assertFalse(ADMIN.attributePoints(p, ProfileAdmin.Change.SET, ProfileAdmin.MAX_AMOUNT + 1L).ok());
        Assertions.assertEquals(rev, p.revision(), "驗證失敗不改資料");
        Assertions.assertTrue(ADMIN.attributePoints(p, ProfileAdmin.Change.SET, 50).ok());
        Assertions.assertEquals(50, p.attributePoints());
        Assertions.assertTrue(ADMIN.refundAttributes(p).ok());
        Assertions.assertEquals(50 + 20, p.attributePoints());
        Assertions.assertFalse(ADMIN.refundAttributes(p).ok(), "沒有可退的");
        Assertions.assertTrue(ADMIN.skillPoints(p, ProfileAdmin.Change.TAKE, 4).ok());
        Assertions.assertEquals(0, p.skillPoints());
        Assertions.assertFalse(ADMIN.skillPoints(p, ProfileAdmin.Change.TAKE, 1).ok());
    }

    @Test
    void levelUpGivesPointsAndLevelDownRefundsThenTakes() {
        PlayerProfile p = guardian();
        ProfileAdmin.Result up = ADMIN.level(p, ProfileAdmin.Change.ADD, 5);
        Assertions.assertTrue(up.ok(), up.message());
        Assertions.assertEquals(40, p.level());
        Assertions.assertEquals(CURVE.totalXpForLevel(40), p.xp());
        Assertions.assertEquals(4 + 5, p.skillPoints());
        Assertions.assertEquals(2 + 15, p.attributePoints());

        ProfileAdmin.Result down = ADMIN.level(p, ProfileAdmin.Change.SET, 30);
        Assertions.assertTrue(down.ok() && down.classChanged(), down.message());
        PlayerProfile.Snapshot s = p.snapshot();
        Assertions.assertEquals(30, s.level());
        Assertions.assertEquals(Set.of(), s.unlocked(), "降級先退回全部技能");
        Assertions.assertEquals(9 + 6 - 10, s.skillPoints());
        Assertions.assertEquals(17 + 15 - 30, s.attributePoints());
        Assertions.assertFalse(ADMIN.level(p, ProfileAdmin.Change.SET, 61).ok(), "超過上限");
        Assertions.assertFalse(ADMIN.level(p, ProfileAdmin.Change.SET, 0).ok());
    }

    @Test
    void xpRecomputesLevel() {
        PlayerProfile p = new PlayerProfile(UUID.randomUUID(), "x");
        Assertions.assertTrue(ADMIN.xp(p, ProfileAdmin.Change.SET, CURVE.totalXpForLevel(10) + 3).ok());
        Assertions.assertEquals(10, p.level());
        Assertions.assertEquals(9, p.skillPoints());
        Assertions.assertEquals(27, p.attributePoints());
        Assertions.assertFalse(ADMIN.xp(p, ProfileAdmin.Change.TAKE, p.xp() + 1).ok(), "經驗不可負");
        Assertions.assertTrue(ADMIN.xp(p, ProfileAdmin.Change.SET, 0).ok());
        Assertions.assertEquals(1, p.level());
        Assertions.assertEquals(0, p.skillPoints());
        Assertions.assertEquals(0, p.attributePoints());
    }

    @Test
    void summaryNamesTheImportantFields() {
        String s = ProfileAdmin.summary(guardian().snapshot());
        Assertions.assertTrue(s.contains("class=guardian") && s.contains("lv=35") && s.contains("STR=10"), s);
        Assertions.assertEquals("2 小時 5 分鐘", ClassResetService.duration(125 * 60_000L));
        Assertions.assertEquals("1 分鐘", ClassResetService.duration(1));
    }
}
