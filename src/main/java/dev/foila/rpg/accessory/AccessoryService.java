package dev.foila.rpg.accessory;

import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.storage.KeyedSequencer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * 飾品欄：戴上、卸下、屬性加成、藥水效果。
 * <ul>
 *   <li>戴著的飾品存在資料庫（{@link AccessoryRepository}），依進度群組分開；不佔原版的盔甲欄，死亡也不會掉。</li>
 *   <li>只在 accessories.yml 的 groups（預設 rpg）生效；在城市戴著的飾品不帶任何加成，也打不開飾品欄。</li>
 *   <li>需求等級還沒到的飾品可以先戴，到等級才生效。</li>
 *   <li>藥水效果每秒檢查一次（{@link #tick}，在玩家的執行緒上）：沒有或快到期就補上 15 秒的「環境」效果
 *       （不冒粒子），卸下或離開 RPG 世界時把自己給的效果拿掉；玩家身上有喝藥水等其他來源的效果時不蓋掉。</li>
 * </ul>
 * 戴上時先把物品從背包拿掉再存檔，存檔失敗就還回去；卸下時先存檔，成功才把物品還給玩家。
 * 同一位玩家一次只處理一個動作。
 */
public final class AccessoryService {

    /** 效果持續時間（tick）與低於多少時補上。 */
    private static final int EFFECT_TICKS = 300;
    private static final int REFRESH_BELOW = 220;

    private static final class Worn {
        final String group;
        final Map<String, ItemStack> items = new LinkedHashMap<>();
        volatile boolean loaded;
        volatile boolean busy;
        volatile List<StatModifier> modifiers = List.of();
        volatile String signature = "";
        final Set<PotionEffectType> applied = new HashSet<>();

        Worn(String group) {
            this.group = group;
        }
    }

    private final Plugin plugin;
    private final Logger log;
    private final AccessoryItems items;
    private final AccessoryRepository repo;
    private final Function<UUID, String> groupOf;
    private final Function<UUID, Integer> levelOf;
    private volatile java.util.function.Consumer<Player> refreshStats = p -> { };
    private final KeyedSequencer<UUID> seq = new KeyedSequencer<>();
    private final Map<UUID, Worn> worn = new ConcurrentHashMap<>();

    public AccessoryService(Plugin plugin, Logger log, AccessoryItems items, AccessoryRepository repo,
                            Function<UUID, String> groupOf, Function<UUID, Integer> levelOf) {
        this.plugin = plugin;
        this.log = log;
        this.items = items;
        this.repo = repo;
        this.groupOf = groupOf;
        this.levelOf = levelOf;
    }

    public void setRefreshStats(java.util.function.Consumer<Player> f) {
        this.refreshStats = f == null ? p -> { } : f;
    }

    public AccessoryItems items() {
        return items;
    }

    public AccessorySettings settings() {
        return items.settings();
    }

    public boolean usable(Player p) {
        return settings().allowed(groupOf.apply(p.getUniqueId()));
    }

    /** 屬性重算用（任何執行緒）：目前生效的飾品屬性。 */
    public List<StatModifier> modifiers(UUID uuid) {
        Worn w = worn.get(uuid);
        return w == null ? List.of() : w.modifiers;
    }

    // ------------------------------------------------------------------ 載入

    /** 讀取玩家目前群組的飾品（任何執行緒）。 */
    public void load(Player p) {
        UUID id = p.getUniqueId();
        String grp = groupOf.apply(id);
        Worn w = new Worn(grp);
        Worn old = worn.put(id, w);
        if (old != null) {
            // 換群組：前一份的效果在下一次 tick 清掉
            synchronized (old) {
                w.applied.addAll(old.applied);
            }
        }
        if (!settings().enabled()) {
            w.loaded = true;
            return;
        }
        seq.submit(id, () -> repo.load(id, grp)).whenComplete((rows, err) -> {
            if (err != null) {
                log.warning("飾品讀取失敗（" + p.getName() + "，" + grp + "）：" + err);
                return; // loaded 保持 false：選單會說資料載入中；下次換世界或重新上線再讀
            }
            synchronized (w) {
                for (Map.Entry<String, byte[]> e : rows.entrySet()) {
                    try {
                        w.items.put(e.getKey(), ItemStack.deserializeBytes(e.getValue()));
                    } catch (RuntimeException ex) {
                        log.severe("飾品資料壞了（" + p.getName() + "，欄位 " + e.getKey() + "），先略過：" + ex);
                    }
                }
                w.loaded = true;
            }
        });
    }

    public void forget(UUID id) {
        worn.remove(id);
    }

    /** 每秒在玩家的執行緒上呼叫：群組變了就重讀；更新屬性與藥水效果。 */
    public void tick(Player p) {
        UUID id = p.getUniqueId();
        String grp = groupOf.apply(id);
        Worn w = worn.get(id);
        if (w == null || !w.group.equals(grp)) {
            load(p);
            w = worn.get(id);
        }
        boolean active = w.loaded && settings().allowed(grp);
        List<StatModifier> mods = new ArrayList<>();
        Map<PotionEffectType, Integer> effects = new HashMap<>();
        StringBuilder sig = new StringBuilder();
        if (active) {
            int level = levelOf.apply(id);
            sig.append(level);
            synchronized (w) {
                for (Map.Entry<String, ItemStack> e : w.items.entrySet()) {
                    Optional<AccessorySettings.Def> d = items.read(e.getValue());
                    if (d.isEmpty() || level < d.get().level()) {
                        continue;
                    }
                    sig.append('|').append(e.getKey()).append('=').append(d.get().id());
                    mods.addAll(d.get().stats());
                    for (AccessorySettings.Effect ef : d.get().effects()) {
                        PotionEffectType t = potionType(ef.type());
                        if (t != null) {
                            effects.merge(t, ef.amplifier(), Math::max);
                        }
                    }
                }
            }
        }
        if (!sig.toString().equals(w.signature)) {
            w.signature = sig.toString();
            w.modifiers = List.copyOf(mods);
            refreshStats.accept(p);
        }
        applyEffects(p, w, effects);
    }

    private void applyEffects(Player p, Worn w, Map<PotionEffectType, Integer> effects) {
        synchronized (w) {
            for (Map.Entry<PotionEffectType, Integer> e : effects.entrySet()) {
                PotionEffect cur = p.getPotionEffect(e.getKey());
                boolean ours = cur != null && cur.isAmbient() && !cur.hasParticles() && cur.getDuration() <= EFFECT_TICKS
                        && !cur.isInfinite();
                if (cur == null || (ours && (cur.getAmplifier() != e.getValue() || cur.getDuration() < REFRESH_BELOW))) {
                    p.addPotionEffect(new PotionEffect(e.getKey(), EFFECT_TICKS, e.getValue(), true, false, true));
                    w.applied.add(e.getKey());
                } else if (ours) {
                    w.applied.add(e.getKey());
                }
            }
            for (java.util.Iterator<PotionEffectType> it = w.applied.iterator(); it.hasNext(); ) {
                PotionEffectType t = it.next();
                if (effects.containsKey(t)) {
                    continue;
                }
                PotionEffect cur = p.getPotionEffect(t);
                if (cur != null && cur.isAmbient() && !cur.hasParticles() && !cur.isInfinite()
                        && cur.getDuration() <= EFFECT_TICKS) {
                    p.removePotionEffect(t);
                }
                it.remove();
            }
        }
    }

    public static PotionEffectType potionType(String name) {
        return Registry.EFFECT.get(NamespacedKey.minecraft(name.toLowerCase(java.util.Locale.ROOT)));
    }

    // ------------------------------------------------------------------ 選單用

    /** 選單用的快照：欄位 → 物品（複本）；還沒載入時 empty。在玩家的執行緒上。 */
    public Optional<Map<String, ItemStack>> snapshot(Player p) {
        Worn w = worn.get(p.getUniqueId());
        if (w == null || !w.loaded || !w.group.equals(groupOf.apply(p.getUniqueId()))) {
            return Optional.empty();
        }
        synchronized (w) {
            Map<String, ItemStack> out = new LinkedHashMap<>();
            w.items.forEach((k, v) -> out.put(k, v.clone()));
            return Optional.of(out);
        }
    }

    /** 這件飾品對這位玩家是否生效（等級夠）。 */
    public boolean levelOk(Player p, AccessorySettings.Def d) {
        return levelOf.apply(p.getUniqueId()) >= d.level();
    }

    /** 把背包某一格的飾品戴上（在玩家的執行緒上）。after 完成後在玩家的執行緒上執行。 */
    public void equip(Player p, int invSlot, Runnable after) {
        UUID id = p.getUniqueId();
        Worn w = ready(p);
        if (w == null) {
            return;
        }
        ItemStack it = p.getInventory().getItem(invSlot);
        Optional<AccessorySettings.Def> def = items.read(it);
        if (def.isEmpty()) {
            if (it != null && !it.getType().isAir()) {
                p.sendMessage(Component.text("這不是飾品", NamedTextColor.RED));
            }
            return;
        }
        AccessorySettings.Def d = def.get();
        String target;
        ItemStack swapped = null;
        synchronized (w) {
            if (d.unique() && w.items.values().stream().anyMatch(x -> items.read(x).map(AccessorySettings.Def::id)
                    .filter(d.id()::equals).isPresent())) {
                p.sendMessage(Component.text(d.name() + " 同時只能戴一個", NamedTextColor.RED));
                return;
            }
            List<AccessorySettings.Slot> fit = settings().slots().stream().filter(s -> s.type().equals(d.type())).toList();
            if (fit.isEmpty()) {
                p.sendMessage(Component.text("沒有可以戴這種飾品的欄位", NamedTextColor.RED));
                return;
            }
            target = fit.stream().map(AccessorySettings.Slot::id).filter(s -> !w.items.containsKey(s)).findFirst()
                    .orElse(fit.get(0).id());
            swapped = w.items.get(target);
            ItemStack one = it.clone();
            one.setAmount(1);
            if (it.getAmount() > 1) {
                it.setAmount(it.getAmount() - 1);
                p.getInventory().setItem(invSlot, it);
            } else {
                p.getInventory().setItem(invSlot, swapped == null ? null : swapped.clone());
                swapped = null; // 換下來的已經放回同一格
            }
            w.items.put(target, one);
            w.busy = true;
        }
        final ItemStack toGive = swapped;
        final String slot = target;
        save(p, w, ok -> {
            if (ok) {
                if (toGive != null) {
                    give(p, toGive);
                }
                p.sendMessage(Component.text("戴上 " + d.name() + (levelOk(p, d) ? "" : "（等級不足，" + d.level() + " 級才生效）"),
                        NamedTextColor.GREEN));
            } else {
                // 還原：拿回這件、放回換下來的
                ItemStack back;
                synchronized (w) {
                    back = w.items.remove(slot);
                    if (toGive != null) {
                        w.items.put(slot, toGive);
                    }
                }
                if (back != null) {
                    give(p, back);
                }
                p.sendMessage(Component.text("戴上失敗，請稍後再試", NamedTextColor.RED));
            }
            tick(p);
            if (after != null) {
                after.run();
            }
        });
    }

    /** 卸下某個欄位的飾品（在玩家的執行緒上）。 */
    public void unequip(Player p, String slot, Runnable after) {
        Worn w = ready(p);
        if (w == null) {
            return;
        }
        ItemStack removed;
        synchronized (w) {
            removed = w.items.remove(slot);
            if (removed == null) {
                return;
            }
            w.busy = true;
        }
        save(p, w, ok -> {
            if (ok) {
                give(p, removed);
                p.sendMessage(Component.text("卸下 " + items.read(removed).map(AccessorySettings.Def::name).orElse("飾品"),
                        NamedTextColor.YELLOW));
            } else {
                synchronized (w) {
                    w.items.put(slot, removed);
                }
                p.sendMessage(Component.text("卸下失敗，請稍後再試", NamedTextColor.RED));
            }
            tick(p);
            if (after != null) {
                after.run();
            }
        });
    }

    private Worn ready(Player p) {
        if (!usable(p)) {
            p.sendMessage(Component.text("飾品欄只在 RPG 世界能用", NamedTextColor.RED));
            return null;
        }
        Worn w = worn.get(p.getUniqueId());
        if (w == null || !w.loaded || !w.group.equals(groupOf.apply(p.getUniqueId()))) {
            p.sendMessage(Component.text("飾品資料載入中，請稍後再試", NamedTextColor.YELLOW));
            return null;
        }
        if (w.busy) {
            p.sendMessage(Component.text("上一個動作還在處理，請稍等", NamedTextColor.YELLOW));
            return null;
        }
        return w;
    }

    private void save(Player p, Worn w, java.util.function.Consumer<Boolean> done) {
        UUID id = p.getUniqueId();
        Map<String, byte[]> data = new LinkedHashMap<>();
        synchronized (w) {
            w.items.forEach((k, v) -> data.put(k, v.serializeAsBytes()));
        }
        seq.submit(id, () -> repo.save(id, w.group, data)).whenComplete((v, err) -> {
            if (err != null) {
                log.warning("飾品存檔失敗（" + p.getName() + "）：" + err);
            }
            boolean scheduled = p.getScheduler().run(plugin, t -> {
                w.busy = false;
                done.accept(err == null);
            }, () -> {
                w.busy = false;
                if (err != null) {
                    log.severe("飾品存檔失敗而且玩家已下線，物品狀態以資料庫為準（" + id + "）");
                }
            }) != null;
            if (!scheduled) {
                w.busy = false;
            }
        });
    }

    private static void give(Player p, ItemStack it) {
        p.getInventory().addItem(it).values().forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
    }
}
