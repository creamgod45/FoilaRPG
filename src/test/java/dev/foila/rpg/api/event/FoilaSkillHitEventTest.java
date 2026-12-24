package dev.foila.rpg.api.event;

import dev.foila.rpg.core.ActiveSkill;
import dev.foila.rpg.core.SkillEffect;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Boss 腳本用的技能命中事件：標籤正規化、傷害改寫與取消；EliteMobs 以反射讀的 getter 要維持存在。 */
class FoilaSkillHitEventTest {

    private static org.bukkit.entity.LivingEntity target() {
        return (org.bukkit.entity.LivingEntity) Proxy.newProxyInstance(FoilaSkillHitEventTest.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.LivingEntity.class}, (p, m, a) -> null);
    }

    @Test
    void tagsAreLowercasedAndTrimmed() {
        ActiveSkill s = new ActiveSkill(10, 5,
                List.of(new SkillEffect.Damage(SkillEffect.Scale.ATK, 1, 0, SkillEffect.Target.SINGLE, 4, 4, false)),
                Set.of(" Fire ", "HOLY", ""));
        Assertions.assertEquals(Set.of("fire", "holy"), s.tags());
        Assertions.assertEquals(Set.of(), new ActiveSkill(10, 5, s.effects()).tags());
    }

    @Test
    void damageCanBeRewrittenAndCancelled() {
        FoilaSkillHitEvent e = new FoilaSkillHitEvent(null, UUID.randomUUID(), target(), "fireball", "mage", "fire",
                Set.of("fire"), FoilaSkillHitEvent.Effect.DAMAGE, true, 40, null);
        Assertions.assertTrue(e.hasTag("FIRE"));
        Assertions.assertEquals("damage", e.getEffectKey());
        e.setDamage(e.getDamage() * 2);
        Assertions.assertEquals(80, e.getDamage(), 1e-9);
        e.setDamage(-5);
        Assertions.assertEquals(0, e.getDamage(), 1e-9);
        e.setDamage(Double.NaN);
        Assertions.assertEquals(0, e.getDamage(), 1e-9);
        Assertions.assertFalse(e.isCancelled());
        e.setCancelled(true);
        Assertions.assertTrue(e.isCancelled());
    }

    @Test
    void gettersReadByEliteMobsExist() throws Exception {
        for (String name : List.of("getCaster", "getCasterId", "getTarget", "getSkillId", "getClassId", "getBranch",
                "getTags", "getEffectKey", "isMagic", "getPotion", "getDamage", "isCancelled")) {
            Assertions.assertNotNull(FoilaSkillHitEvent.class.getMethod(name), name);
        }
        Assertions.assertNotNull(FoilaSkillHitEvent.class.getMethod("setDamage", double.class));
        Assertions.assertNotNull(FoilaSkillHitEvent.class.getMethod("setCancelled", boolean.class));
    }
}
