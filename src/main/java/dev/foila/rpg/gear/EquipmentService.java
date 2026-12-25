package dev.foila.rpg.gear;

import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.core.gear.GearData;
import dev.foila.rpg.core.gear.GearSlot;
import dev.foila.rpg.core.gear.GearTemplate;
import dev.foila.rpg.service.ProfileService;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 穿戴中的裝備屬性。
 *
 * <p>只在玩家自己的實體執行緒上讀背包（{@link #check}，由技能服務的每秒工作與換手持物品時呼叫）；
 * 算好的屬性修飾放在快取，屬性重算（可能在任何執行緒）只讀快取。
 * 簽章包含玩家等級：升級後達到需求等級的裝備會自動生效。
 */
public final class EquipmentService {

    private record Cached(String signature, List<StatModifier> modifiers) {
    }

    private final GearSettings settings;
    private final GearItems items;
    private final ProfileService profiles;
    private final Map<UUID, Cached> cache = new ConcurrentHashMap<>();

    public EquipmentService(GearSettings settings, GearItems items, ProfileService profiles) {
        this.settings = settings;
        this.items = items;
        this.profiles = profiles;
    }

    public GearSettings settings() {
        return settings;
    }

    public GearItems items() {
        return items;
    }

    /** 給屬性重算用（任何執行緒）。 */
    public List<StatModifier> modifiers(UUID uuid) {
        Cached c = cache.get(uuid);
        return c == null ? List.of() : c.modifiers();
    }

    /** 技能模式中主手是技能模式物品：改用進入時手上的武器算屬性。 */
    private volatile java.util.function.Function<UUID, java.util.Optional<ItemStack>> mainHandOverride =
            id -> java.util.Optional.empty();

    public void setMainHandOverride(java.util.function.Function<UUID, java.util.Optional<ItemStack>> f) {
        this.mainHandOverride = f == null ? id -> java.util.Optional.empty() : f;
    }

    public void forget(UUID uuid) {
        cache.remove(uuid);
    }

    /** 在玩家的實體執行緒上呼叫：穿戴有變就更新快取並重算屬性。 */
    public void check(Player player) {
        if (!settings.enabled()) {
            return;
        }
        int level = profiles.get(player.getUniqueId()).map(PlayerProfile::level).orElse(1);
        PlayerInventory inv = player.getInventory();
        ItemStack mainHand = mainHandOverride.apply(player.getUniqueId()).orElseGet(inv::getItemInMainHand);
        ItemStack[] worn = {mainHand, inv.getHelmet(), inv.getChestplate(), inv.getLeggings(),
                inv.getBoots(), inv.getItemInOffHand()};
        GearSlot[] slots = {GearSlot.WEAPON, GearSlot.HELMET, GearSlot.CHEST, GearSlot.LEGS, GearSlot.BOOTS,
                GearSlot.OFFHAND};
        StringBuilder sig = new StringBuilder().append(level);
        for (ItemStack it : worn) {
            sig.append('#').append(items.signature(it));
        }
        Cached old = cache.get(player.getUniqueId());
        if (old != null && old.signature().contentEquals(sig)) {
            return;
        }
        List<StatModifier> mods = new ArrayList<>();
        for (int i = 0; i < worn.length; i++) {
            final GearSlot position = slots[i];
            items.read(worn[i]).ifPresent(d -> mods.addAll(active(d, position, level)));
        }
        cache.put(player.getUniqueId(), new Cached(sig.toString(), List.copyOf(mods)));
        if (old != null || !mods.isEmpty()) {
            profiles.refreshStats(player);
        }
    }

    /** 放在正確部位、而且等級足夠時的屬性。 */
    private List<StatModifier> active(GearData d, GearSlot position, int level) {
        GearTemplate t = settings.rules().templates().get(d.template());
        if (t == null || t.slot() != position || level < t.level()) {
            return List.of();
        }
        return d.modifiers(t, settings.rules().bonusPerLevel());
    }
}
