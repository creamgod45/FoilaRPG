package dev.foila.rpg.skill.mode;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * 技能模式中死亡：技能模式物品絕不掉落；還原的物品只會在「背包」或「掉落」其中一邊（不遺失、不複製），
 * 不管其他插件（墓碑、PvP 掉落規則）之後有沒有改「保留背包」。
 */
class DeathDropsTest {

    private static final Predicate<String> MARKER = s -> s.startsWith("skill:");

    @Test
    void lethalCountsAbsorption() {
        Assertions.assertTrue(DeathDrops.lethal(20, 20, 0));
        Assertions.assertTrue(DeathDrops.lethal(Float.MAX_VALUE, 20, 4), "/kill");
        Assertions.assertFalse(DeathDrops.lethal(19.9, 20, 0));
        Assertions.assertFalse(DeathDrops.lethal(22, 20, 4), "吸收護盾擋得住");
        Assertions.assertFalse(DeathDrops.lethal(0, 0, 0));
        Assertions.assertTrue(DeathDrops.lethal(5, 2, -3), "負的吸收值當 0");
    }

    /** 死亡結束時，每件還原的物品恰好在背包或掉落其中一邊：保留背包 → 背包；不保留 → 掉落（伺服器清背包）。 */
    private static void assertExactlyOnce(List<String> restored, List<String> drops, boolean keep) {
        for (String r : restored) {
            long inDrops = drops.stream().filter(d -> d == r).count();
            Assertions.assertEquals(keep ? 0 : 1, inDrops, r + "（keep=" + keep + "）");
        }
        Assertions.assertTrue(drops.stream().noneMatch(MARKER), "技能模式物品不掉落：" + drops);
    }

    @Test
    void everyCombinationOfKeepInventoryEndsWithoutLossOrDuplicate() {
        for (boolean first : new boolean[]{true, false}) {
            for (boolean last : new boolean[]{true, false}) {
                List<String> restored = List.of(new String("sword"), new String("potion"));
                List<String> drops = new ArrayList<>(List.of("skill:1", "skill:mode", "skill:2"));
                DeathDrops<String> plan = DeathDrops.first(drops, MARKER, restored, first);
                // 其他插件在中間又塞了一件技能模式物品（不該發生）
                drops.add("skill:3");
                plan.last(drops, MARKER, last);
                assertExactlyOnce(restored, drops, last);
            }
        }
    }

    @Test
    void otherDropsAreUntouched() {
        List<String> drops = new ArrayList<>(List.of("armor", "skill:1"));
        DeathDrops<String> plan = DeathDrops.first(drops, MARKER, List.of("sword"), false);
        plan.last(drops, MARKER, true);
        Assertions.assertEquals(List.of("armor"), drops, "盔甲照原本的規則掉落，只拿掉還原的物品");
    }
}
