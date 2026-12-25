package dev.foila.rpg.inventory;

import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * {@link WorldInventoryService.LivePlayer} 的 Paper／Folia 實作。
 *
 * <p>群組標記、revision 與待寫入副本都放在玩家的 PersistentDataContainer，
 * 和背包一起寫在原版玩家存檔（playerdata）裡，兩者永遠一致。
 */
public final class PaperLivePlayer implements WorldInventoryService.LivePlayer {

    private static final byte[] EMPTY = new byte[0];

    private final Plugin plugin;
    private final Player player;
    private final Logger log;
    private final NamespacedKey groupKey;
    private final NamespacedKey revisionKey;
    private final NamespacedKey outboxKey;

    public PaperLivePlayer(Plugin plugin, Player player, Logger log) {
        this.plugin = plugin;
        this.player = player;
        this.log = log;
        this.groupKey = new NamespacedKey(plugin, "winv_group");
        this.revisionKey = new NamespacedKey(plugin, "winv_revision");
        this.outboxKey = new NamespacedKey(plugin, "winv_outbox");
    }

    @Override
    public UUID uuid() {
        return player.getUniqueId();
    }

    @Override
    public String name() {
        return player.getName();
    }

    @Override
    public void runOnPlayerThread(Runnable task, Runnable retired) {
        if (player.getScheduler().run(plugin, t -> task.run(), retired) == null) {
            retired.run();
        }
    }

    @Override
    public void runOnPlayerThreadLater(Runnable task, Runnable retired, long ticks) {
        if (player.getScheduler().runDelayed(plugin, t -> task.run(), retired, Math.max(1L, ticks)) == null) {
            retired.run();
        }
    }

    @Override
    public boolean ready() {
        return player.isOnline() && player.isValid() && !player.isDead();
    }

    @Override
    public String worldName() {
        return player.getWorld().getName();
    }

    @Override
    public String liveGroup() {
        return player.getPersistentDataContainer().get(groupKey, PersistentDataType.STRING);
    }

    @Override
    public void setLiveGroup(String group) {
        player.getPersistentDataContainer().set(groupKey, PersistentDataType.STRING, group);
    }

    @Override
    public long lastRevision() {
        Long v = player.getPersistentDataContainer().get(revisionKey, PersistentDataType.LONG);
        return v == null ? 0L : v;
    }

    @Override
    public void setLastRevision(long revision) {
        player.getPersistentDataContainer().set(revisionKey, PersistentDataType.LONG, revision);
    }

    @Override
    public Map<String, byte[]> outbox() {
        PersistentDataContainer box = player.getPersistentDataContainer()
                .get(outboxKey, PersistentDataType.TAG_CONTAINER);
        Map<String, byte[]> out = new HashMap<>();
        if (box != null) {
            for (NamespacedKey k : box.getKeys()) {
                byte[] data = box.get(k, PersistentDataType.BYTE_ARRAY);
                if (data != null) {
                    out.put(k.getKey(), data);
                }
            }
        }
        return out;
    }

    @Override
    public void putOutbox(String group, byte[] data) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        PersistentDataContainer box = pdc.get(outboxKey, PersistentDataType.TAG_CONTAINER);
        if (box == null) {
            box = pdc.getAdapterContext().newPersistentDataContainer();
        }
        box.set(new NamespacedKey(plugin, group), PersistentDataType.BYTE_ARRAY, data);
        pdc.set(outboxKey, PersistentDataType.TAG_CONTAINER, box);
    }

    @Override
    public void removeOutbox(String group) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        PersistentDataContainer box = pdc.get(outboxKey, PersistentDataType.TAG_CONTAINER);
        if (box == null) {
            return;
        }
        box.remove(new NamespacedKey(plugin, group));
        if (box.isEmpty()) {
            pdc.remove(outboxKey);
        } else {
            pdc.set(outboxKey, PersistentDataType.TAG_CONTAINER, box);
        }
    }

    @Override
    public void prepareCapture() {
        player.closeInventory();
    }

    @Override
    public GroupSnapshot capture(String group, long revision, Set<InventoryAspect> aspects) {
        List<byte[]> inventory = null;
        List<byte[]> ender = null;
        GroupSnapshot.Experience exp = null;
        Double health = null;
        GroupSnapshot.Food food = null;
        List<GroupSnapshot.Effect> effects = null;
        for (InventoryAspect a : aspects) {
            switch (a) {
                case INVENTORY -> inventory = items(player.getInventory().getContents());
                case ENDER_CHEST -> ender = items(player.getEnderChest().getContents());
                case EXPERIENCE -> exp = new GroupSnapshot.Experience(player.getLevel(), player.getExp(),
                        player.getTotalExperience());
                case HEALTH -> health = player.getHealth();
                case FOOD -> food = new GroupSnapshot.Food(player.getFoodLevel(), player.getSaturation(),
                        player.getExhaustion());
                case POTION_EFFECTS -> {
                    effects = new ArrayList<>();
                    for (PotionEffect e : player.getActivePotionEffects()) {
                        effects.add(new GroupSnapshot.Effect(e.getType().getKey().toString(), e.getDuration(),
                                e.getAmplifier(), e.isAmbient(), e.hasParticles(), e.hasIcon()));
                    }
                }
            }
        }
        return new GroupSnapshot(group, revision, aspects, inventory, ender, exp, health, food, effects);
    }

    /**
     * 這個群組存的血量比目前的最大生命高：通常是 FoilaRPG 還沒把這個群組的最大生命套上去（換世界時兩邊的處理順序不定），
     * 例如從城市（最大生命 100）回 RPG 世界（最大生命 180）。等最大生命套上後補回存的血量；
     * 期間血量有變（受傷、補血）就不動。
     */
    private void restoreAfterMaxHealth(double wanted, double setTo) {
        for (long delay : new long[]{2L, 10L, 40L}) {
            player.getScheduler().runDelayed(plugin, t -> {
                if (!player.isValid() || player.isDead() || player.getHealth() != setTo) {
                    return;
                }
                AttributeInstance max = player.getAttribute(Attribute.MAX_HEALTH);
                double cap = max == null ? 20.0 : max.getValue();
                if (cap > setTo) {
                    player.setHealth(Math.min(wanted, cap));
                }
            }, null, delay);
        }
    }

    @Override
    public void apply(GroupSnapshot s, Set<InventoryAspect> aspects) {
        for (InventoryAspect a : aspects) {
            boolean has = s != null && s.has(a);
            switch (a) {
                case INVENTORY -> player.getInventory().setContents(
                        has ? stacks(s.inventory(), player.getInventory().getSize()) : new ItemStack[player.getInventory().getSize()]);
                case ENDER_CHEST -> player.getEnderChest().setContents(
                        has ? stacks(s.enderChest(), player.getEnderChest().getSize()) : new ItemStack[player.getEnderChest().getSize()]);
                case EXPERIENCE -> {
                    player.setLevel(has ? Math.max(0, s.experience().level()) : 0);
                    player.setExp(has ? Math.max(0f, Math.min(1f, s.experience().progress())) : 0f);
                    player.setTotalExperience(has ? Math.max(0, s.experience().total()) : 0);
                }
                case HEALTH -> {
                    AttributeInstance max = player.getAttribute(Attribute.MAX_HEALTH);
                    double cap = max == null ? 20.0 : max.getValue();
                    double h = has ? s.health() : cap;
                    if (!(h > 0) || Double.isNaN(h)) {
                        h = cap;
                    }
                    double set = Math.min(h, cap);
                    player.setHealth(set);
                    if (h > cap) {
                        restoreAfterMaxHealth(h, set);
                    }
                }
                case FOOD -> {
                    player.setFoodLevel(has ? Math.max(0, Math.min(20, s.food().level())) : 20);
                    player.setSaturation(has ? Math.max(0f, s.food().saturation()) : 5f);
                    player.setExhaustion(has ? Math.max(0f, s.food().exhaustion()) : 0f);
                }
                case POTION_EFFECTS -> {
                    for (PotionEffect e : new ArrayList<>(player.getActivePotionEffects())) {
                        player.removePotionEffect(e.getType());
                    }
                    if (has) {
                        for (GroupSnapshot.Effect e : s.effects()) {
                            NamespacedKey key = NamespacedKey.fromString(e.type());
                            PotionEffectType type = key == null ? null : Registry.EFFECT.get(key);
                            if (type == null) {
                                log.warning(player.getName() + " 的藥水效果 " + e.type() + " 已不存在，略過");
                                continue;
                            }
                            player.addPotionEffect(new PotionEffect(type, e.duration(), e.amplifier(),
                                    e.ambient(), e.particles(), e.icon()));
                        }
                    }
                }
            }
        }
    }

    @Override
    public void saveFile() {
        player.saveData();
    }

    private static List<byte[]> items(ItemStack[] contents) {
        List<byte[]> out = new ArrayList<>(contents.length);
        for (ItemStack it : contents) {
            out.add(it == null || it.getType().isAir() || it.getAmount() <= 0 ? EMPTY : it.serializeAsBytes());
        }
        return out;
    }

    private static ItemStack[] stacks(List<byte[]> items, int size) {
        if (items.size() > size) {
            // 格數比目前背包多（不應發生）：拒絕套用，避免默默丟掉物品
            throw new IllegalStateException("快照有 " + items.size() + " 格，背包只有 " + size + " 格");
        }
        ItemStack[] out = new ItemStack[size];
        for (int i = 0; i < items.size(); i++) {
            byte[] b = items.get(i);
            out[i] = b.length == 0 ? null : ItemStack.deserializeBytes(b);
        }
        return out;
    }
}
