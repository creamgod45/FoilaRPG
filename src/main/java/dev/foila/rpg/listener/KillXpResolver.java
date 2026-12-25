package dev.foila.rpg.listener;

import dev.foila.rpg.world.KillXpTable;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.logging.Logger;

/**
 * 依 {@link KillXpTable} 算殺死一隻怪的經驗。辨識順序：CityGen 敵對 NPC → MythicMobs → EliteMobs → 原版類型 → default。
 *
 * <ul>
 *   <li>CityGen：讀實體的 PDC。{@code citygen:patrol} = {@code hostile} 是敵對巡邏隊，有 {@code citygen:guard} 是敵對避難者的守衛。</li>
 *   <li>MythicMobs：反射 {@code MythicBukkit.inst().getAPIHelper().getMythicMobInstance(Entity).getMobType()}（內部名稱）。</li>
 *   <li>EliteMobs：反射 {@code EntityTracker.getEliteMobEntity(Entity).getLevel()}。</li>
 * </ul>
 * 沒有編譯期相依；插件沒裝或版本不合時那一項跳過（第一次失敗寫一行 log）。在死亡事件的執行緒上呼叫。
 */
public final class KillXpResolver {

    private static final NamespacedKey PATROL = new NamespacedKey("citygen", "patrol");
    private static final NamespacedKey GUARD = new NamespacedKey("citygen", "guard");

    private final Plugin plugin;
    private final Logger log;
    private volatile Object mythicHelper;
    private volatile Method mythicInstance;
    private volatile Method eliteEntity;
    private volatile boolean mythicTried;
    private volatile boolean eliteTried;

    public KillXpResolver(Plugin plugin, Logger log) {
        this.plugin = plugin;
        this.log = log;
    }

    public long xp(KillXpTable t, LivingEntity dead) {
        PersistentDataContainer pdc = dead.getPersistentDataContainer();
        if (t.citygen().containsKey(KillXpTable.HOSTILE_PATROL)
                && "hostile".equals(pdc.get(PATROL, PersistentDataType.STRING))) {
            return t.citygen().get(KillXpTable.HOSTILE_PATROL);
        }
        if (t.citygen().containsKey(KillXpTable.HOSTILE_SURVIVOR) && pdc.has(GUARD, PersistentDataType.STRING)) {
            return t.citygen().get(KillXpTable.HOSTILE_SURVIVOR);
        }
        Object mythic = mythicMob(dead);
        if (mythic != null) {
            return t.ofMythic(mythicName(mythic));
        }
        int eliteLevel = eliteLevel(dead);
        if (eliteLevel >= 0) {
            return t.ofElite(eliteLevel);
        }
        return t.ofType(dead.getType().name());
    }

    /** MythicMobs 的 ActiveMob；不是 MythicMobs 的怪或沒裝 MythicMobs 時 null。 */
    private Object mythicMob(Entity e) {
        if (!mythicTried) {
            mythicTried = true;
            Plugin mm = plugin.getServer().getPluginManager().getPlugin("MythicMobs");
            if (mm != null && mm.isEnabled()) {
                try {
                    Class<?> mb = Class.forName(MythicMobsDamageBridge.MYTHIC_BUKKIT, true, mm.getClass().getClassLoader());
                    Object helper = mb.getMethod("getAPIHelper").invoke(mb.getMethod("inst").invoke(null));
                    mythicInstance = helper.getClass().getMethod("getMythicMobInstance", Entity.class);
                    mythicHelper = helper;
                } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                    log.warning("MythicMobs 版本不相容，殺 MythicMobs 怪的經驗改用原版類型計算：" + ex);
                }
            }
        }
        Method m = mythicInstance;
        if (m == null) {
            return null;
        }
        try {
            return m.invoke(mythicHelper, e);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    private static String mythicName(Object activeMob) {
        try {
            Object name = activeMob.getClass().getMethod("getMobType").invoke(activeMob);
            return name == null ? null : name.toString();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    /** EliteMobs 精英怪的等級；不是精英怪或沒裝 EliteMobs 時 -1。 */
    private int eliteLevel(Entity e) {
        if (!eliteTried) {
            eliteTried = true;
            Plugin em = plugin.getServer().getPluginManager().getPlugin("EliteMobs");
            if (em != null && em.isEnabled()) {
                try {
                    Class<?> tracker = Class.forName(EliteMobsDamageBridge.TRACKER, true, em.getClass().getClassLoader());
                    eliteEntity = tracker.getMethod("getEliteMobEntity", Entity.class);
                } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                    log.warning("EliteMobs 版本不相容，殺精英怪的經驗改用原版類型計算：" + ex);
                }
            }
        }
        Method m = eliteEntity;
        if (m == null) {
            return -1;
        }
        try {
            Object elite = m.invoke(null, e);
            if (elite == null) {
                return -1;
            }
            Object level = elite.getClass().getMethod("getLevel").invoke(elite);
            return level instanceof Number n ? Math.max(0, n.intValue()) : -1;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return -1;
        }
    }
}
