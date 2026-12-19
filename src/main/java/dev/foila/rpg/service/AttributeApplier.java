package dev.foila.rpg.service;

import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.StatCalculator;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Locale;

/**
 * 把推算出的衍生數值寫入實體。
 *
 * <p>映射到 Minecraft 原生屬性的數值直接設為基礎值（setBaseValue），不用修飾疊加：
 * HP→最大生命、ATK→攻擊力、DEF→護甲、MOVE_SPEED→移動速度、ATTACK_SPEED→攻速、
 * TOUGHNESS→擊退抗性、ATTACK_RANGE→互動距離。其餘數值由插件自行結算（見 Combat）。
 *
 * <p>必須在該實體的區域執行緒上呼叫（Folia 規定）。
 */
public final class AttributeApplier {

    private static final String KEY_PREFIX = "rpg_";

    private final Plugin plugin;

    public AttributeApplier(Plugin plugin) {
        this.plugin = plugin;
    }

    public void apply(LivingEntity entity, StatCalculator.Result r) {
        setBase(entity, Attribute.MAX_HEALTH, r.derived(DerivedStat.HP));
        setBase(entity, Attribute.ATTACK_DAMAGE, r.derived(DerivedStat.ATK));
        setBase(entity, Attribute.ARMOR, r.derived(DerivedStat.DEF));
        setBase(entity, Attribute.MOVEMENT_SPEED, r.derived(DerivedStat.MOVE_SPEED));
        setBase(entity, Attribute.ATTACK_SPEED, r.derived(DerivedStat.ATTACK_SPEED));
        setBase(entity, Attribute.KNOCKBACK_RESISTANCE, r.derived(DerivedStat.TOUGHNESS));
        setBase(entity, Attribute.ENTITY_INTERACTION_RANGE, r.derived(DerivedStat.ATTACK_RANGE));
        clampHealth(entity);
    }

    /** 還原為原版預設（職業未選或插件停用時使用）。 */
    public void reset(LivingEntity entity) {
        setBase(entity, Attribute.MAX_HEALTH, 20.0);
        setBase(entity, Attribute.ATTACK_DAMAGE, 1.0);
        setBase(entity, Attribute.ARMOR, 0.0);
        setBase(entity, Attribute.MOVEMENT_SPEED, 0.1);
        setBase(entity, Attribute.ATTACK_SPEED, 4.0);
        setBase(entity, Attribute.KNOCKBACK_RESISTANCE, 0.0);
        setBase(entity, Attribute.ENTITY_INTERACTION_RANGE, 3.0);
        clampHealth(entity);
    }

    /** 給 Boss 狂暴等特殊修飾使用的固定 key。 */
    public NamespacedKey key(String path) {
        return new NamespacedKey(plugin, KEY_PREFIX + path);
    }

    /** 移除本插件加上的所有修飾（狂暴等），基礎值不受影響。 */
    public void clearModifiers(LivingEntity entity) {
        for (Attribute attr : new Attribute[]{Attribute.ATTACK_DAMAGE}) {
            AttributeInstance inst = entity.getAttribute(attr);
            if (inst == null) {
                continue;
            }
            for (AttributeModifier m : new ArrayList<>(inst.getModifiers())) {
                NamespacedKey k = m.getKey();
                if (k != null && k.getNamespace().equals(plugin.getName().toLowerCase(Locale.ROOT))
                        && k.getKey().startsWith(KEY_PREFIX)) {
                    inst.removeModifier(m);
                }
            }
        }
    }

    private static void setBase(LivingEntity entity, Attribute attr, double value) {
        AttributeInstance inst = entity.getAttribute(attr);
        if (inst != null) {
            inst.setBaseValue(value);
        }
    }

    private static void clampHealth(LivingEntity entity) {
        AttributeInstance max = entity.getAttribute(Attribute.MAX_HEALTH);
        if (max != null && entity.getHealth() > max.getValue()) {
            entity.setHealth(max.getValue());
        }
    }
}
