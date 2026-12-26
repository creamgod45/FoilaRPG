package dev.foila.rpg.mythic;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.logging.Logger;

/**
 * MythicMobs 物品（官方版，閉源例外）：認出物品是哪一種 MythicMobs 物品、依名稱產生物品、查物品的 Group。
 * 跟傷害整合一樣只用反射呼叫，沒有編譯期依賴；MythicMobs 沒裝或 API 對不上時，各功能回傳空值並記一次警告。
 *
 * <p>用到的 API（MythicMobs 5.x 的 {@code ItemExecutor}）：{@code getItemStack(String)}、
 * {@code getMythicTypeFromItem(ItemStack)}、{@code getItem(String)}（回傳 {@code Optional<MythicItem>}，
 * 用它的 {@code getGroup()}）、{@code getItemNames()}。認物品時找不到方法就改讀物品上的
 * {@code mythicmobs:type} 標籤。
 */
public final class MythicItems {

    private static final NamespacedKey TYPE_KEY = new NamespacedKey("mythicmobs", "type");

    private final Logger log;
    private volatile Object manager;
    private volatile boolean resolved;
    private volatile Method getItemStack;
    private volatile Method typeFromItem;
    private volatile Method getItem;
    private volatile Method getItemNames;
    private final java.util.Set<String> warned = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public MythicItems(Logger log) {
        this.log = log;
    }

    /** MythicMobs 是否已啟用。 */
    public boolean available() {
        return Bukkit.getPluginManager().isPluginEnabled("MythicMobs") && manager() != null;
    }

    private Object manager() {
        if (resolved) {
            return manager;
        }
        synchronized (this) {
            if (resolved) {
                return manager;
            }
            if (!Bukkit.getPluginManager().isPluginEnabled("MythicMobs")) {
                return null; // 還沒啟用：下次再試
            }
            try {
                Class<?> mb = Class.forName("io.lumine.mythic.bukkit.MythicBukkit");
                Object inst = mb.getMethod("inst").invoke(null);
                Object m = inst.getClass().getMethod("getItemManager").invoke(inst);
                Class<?> c = m.getClass();
                getItemStack = find(c, "getItemStack", String.class);
                typeFromItem = find(c, "getMythicTypeFromItem", ItemStack.class);
                getItem = find(c, "getItem", String.class);
                getItemNames = find(c, "getItemNames");
                manager = m;
                log.info("MythicMobs 物品整合：已連上（產生物品 " + ok(getItemStack) + "、認物品 " + ok(typeFromItem)
                        + "、Group " + ok(getItem) + "、名稱清單 " + ok(getItemNames) + "）");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                log.warning("MythicMobs 物品整合失敗，MythicMobs 素材與兌換暫時不能用：" + ex);
            }
            resolved = true;
            return manager;
        }
    }

    private static String ok(Method m) {
        return m == null ? "無" : "有";
    }

    private static Method find(Class<?> c, String name, Class<?>... args) {
        try {
            Method m = c.getMethod(name, args);
            m.setAccessible(true);
            return m;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    private void warnOnce(String key, String msg) {
        if (warned.add(key)) {
            log.warning(msg);
        }
    }

    /** 物品是哪一種 MythicMobs 物品（內部名稱）；不是 MythicMobs 物品時 empty。 */
    public Optional<String> typeOf(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return Optional.empty();
        }
        Object m = manager();
        if (m != null && typeFromItem != null) {
            try {
                Object r = typeFromItem.invoke(m, item);
                if (r instanceof String s && !s.isBlank()) {
                    return Optional.of(s);
                }
                return Optional.empty();
            } catch (ReflectiveOperationException | RuntimeException ex) {
                warnOnce("type", "MythicMobs getMythicTypeFromItem 失敗，改讀物品標籤：" + ex);
            }
        }
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        String t = pdc.get(TYPE_KEY, PersistentDataType.STRING);
        return t == null || t.isBlank() ? Optional.empty() : Optional.of(t);
    }

    /** 依內部名稱產生物品；沒有這種物品或 MythicMobs 不能用時 empty。 */
    public Optional<ItemStack> create(String type, int amount) {
        Object m = manager();
        if (m == null || getItemStack == null) {
            warnOnce("create", "MythicMobs 不能產生物品（沒裝、還沒啟用或 API 不同）");
            return Optional.empty();
        }
        try {
            Object r = getItemStack.invoke(m, type);
            if (r instanceof ItemStack it && !it.getType().isAir()) {
                ItemStack out = it.clone();
                out.setAmount(Math.max(1, Math.min(amount, out.getMaxStackSize())));
                return Optional.of(out);
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            warnOnce("create:" + type, "MythicMobs 產生物品 " + type + " 失敗：" + ex);
        }
        return Optional.empty();
    }

    /** MythicMobs 物品設定裡的 Group；沒有設定或查不到時 empty。 */
    public Optional<String> groupOf(String type) {
        Object m = manager();
        if (m == null || getItem == null) {
            return Optional.empty();
        }
        try {
            Object r = getItem.invoke(m, type);
            Object item = r instanceof Optional<?> o ? o.orElse(null) : r;
            if (item == null) {
                return Optional.empty();
            }
            Method g = find(item.getClass(), "getGroup");
            if (g == null) {
                return Optional.empty();
            }
            Object grp = g.invoke(item);
            return grp instanceof String s && !s.isBlank() ? Optional.of(s) : Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            warnOnce("group", "MythicMobs 查物品 Group 失敗：" + ex);
            return Optional.empty();
        }
    }

    /** 所有 MythicMobs 物品的內部名稱（管理員指令補完用）；不能用時空清單。 */
    public List<String> names() {
        Object m = manager();
        if (m == null || getItemNames == null) {
            return List.of();
        }
        try {
            Object r = getItemNames.invoke(m);
            if (r instanceof Collection<?> c) {
                List<String> out = new ArrayList<>();
                for (Object o : c) {
                    out.add(String.valueOf(o));
                }
                return out;
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            warnOnce("names", "MythicMobs 取物品清單失敗：" + ex);
        }
        return List.of();
    }
}
