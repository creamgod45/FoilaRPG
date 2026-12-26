package dev.foila.rpg.material;

import dev.foila.rpg.mythic.MythicItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 認素材、產生素材物品、畫選單圖示。
 * <ul>
 *   <li>原版素材：物品跟同材質的全新物品一模一樣（{@code isSimilar}）才算，改過名稱、有說明或標籤的不收。</li>
 *   <li>MythicMobs 素材：materials.yml 的 items 有列，或物品的 Group／內部名稱符合 mythic-auto。</li>
 * </ul>
 * 素材在倉庫裡只記數量；取出時重新產生物品（MythicMobs 物品由 MythicMobs 產生）。
 */
public final class MaterialRegistry {

    private volatile MaterialSettings settings;
    private final MythicItems mythic;
    /** MythicMobs 內部名稱 → 自動認得時的分類（空字串＝不是素材）。 */
    private final Map<String, String> autoCache = new ConcurrentHashMap<>();
    /** MythicMobs 物品的樣本（畫圖示用）。 */
    private final Map<String, ItemStack> mythicSamples = new ConcurrentHashMap<>();

    public MaterialRegistry(MaterialSettings settings, MythicItems mythic) {
        this.settings = settings;
        this.mythic = mythic;
    }

    public MaterialSettings settings() {
        return settings;
    }

    public void reload(MaterialSettings next) {
        this.settings = next;
        autoCache.clear();
        mythicSamples.clear();
    }

    public MythicItems mythic() {
        return mythic;
    }

    /** 物品是哪一種素材（素材代號）；不是素材時 empty。在持有物品的執行緒上呼叫。 */
    public Optional<String> match(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return Optional.empty();
        }
        MaterialSettings s = settings;
        if (!item.hasItemMeta() || item.isSimilar(new ItemStack(item.getType()))) {
            String key = "vanilla:" + item.getType().name();
            return s.items().containsKey(key) ? Optional.of(key) : Optional.empty();
        }
        Optional<String> type = mythic.typeOf(item);
        if (type.isEmpty()) {
            return Optional.empty();
        }
        String key = "mythic:" + type.get();
        if (s.items().containsKey(key) || !autoCategory(type.get()).isEmpty()) {
            return Optional.of(key);
        }
        return Optional.empty();
    }

    /** MythicMobs 物品是否被 mythic-auto 認成素材；是的話回傳分類，不是回傳空字串。 */
    private String autoCategory(String type) {
        return autoCache.computeIfAbsent(type, t -> {
            MaterialSettings s = settings;
            for (Glob g : s.autoPatterns()) {
                if (g.matches(t)) {
                    return s.autoCategory();
                }
            }
            if (!s.autoGroups().isEmpty()) {
                Optional<String> grp = mythic.groupOf(t);
                if (grp.isPresent() && s.autoGroups().contains(grp.get().toLowerCase(Locale.ROOT))) {
                    return s.autoCategory();
                }
            }
            return "";
        });
    }

    /** 素材代號是否是認得的素材（倉庫裡已有的舊素材即使設定拿掉了也照樣能取出，所以這裡只看格式）。 */
    public static boolean validKey(String key) {
        return ItemRef.tryParse(key).map(ItemRef::storable).orElse(false);
    }

    /** 素材的分類代號。 */
    public String categoryOf(String key) {
        MaterialSettings s = settings;
        MaterialSettings.Entry e = s.items().get(key);
        if (e != null) {
            return e.category();
        }
        if (key.startsWith("mythic:")) {
            String c = autoCategory(key.substring("mythic:".length()));
            if (!c.isEmpty()) {
                return c;
            }
        }
        return s.defaultCategory();
    }

    /** 產生素材物品（取出用）；amount 會夾在 1 到最大堆疊數之間。產生不了時 empty。 */
    public Optional<ItemStack> create(String key, int amount) {
        ItemRef ref = ItemRef.tryParse(key).orElse(null);
        if (ref == null) {
            return Optional.empty();
        }
        return switch (ref.kind()) {
            case VANILLA -> {
                Material m = Material.matchMaterial(ref.id());
                if (m == null || !m.isItem() || m.isAir()) {
                    yield Optional.empty();
                }
                ItemStack it = new ItemStack(m);
                it.setAmount(Math.max(1, Math.min(amount, it.getMaxStackSize())));
                yield Optional.of(it);
            }
            case MYTHIC -> mythic.create(ref.id(), amount);
            default -> Optional.empty();
        };
    }

    /** 一個物品的最大堆疊數（產生不了時 64）。 */
    public int maxStack(String key) {
        return sample(key).map(ItemStack::getMaxStackSize).orElse(64);
    }

    private Optional<ItemStack> sample(String key) {
        if (key.startsWith("mythic:")) {
            ItemStack cached = mythicSamples.get(key);
            if (cached != null) {
                return Optional.of(cached.clone());
            }
            Optional<ItemStack> made = create(key, 1);
            made.ifPresent(it -> mythicSamples.put(key, it.clone()));
            return made;
        }
        return create(key, 1);
    }

    /** 素材的顯示名稱（設定的名稱 → 物品的自訂名稱 → 原版翻譯名稱 → 代號）。 */
    public Component displayName(String key) {
        MaterialSettings.Entry e = settings.items().get(key);
        if (e != null && !e.name().isBlank()) {
            return Component.text(e.name());
        }
        Optional<ItemStack> it = sample(key);
        if (it.isPresent()) {
            ItemMeta meta = it.get().getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                return meta.displayName();
            }
            return Component.translatable(it.get().getType().translationKey());
        }
        return Component.text(key);
    }

    /**
     * 選單圖示：素材本身的樣子加上說明。產生不了（例如 MythicMobs 拿掉了這個物品）時用屏障方塊。
     */
    public ItemStack icon(String key, List<Component> extraLore) {
        ItemStack it = sample(key).orElse(null);
        if (it == null) {
            it = new ItemStack(Material.BARRIER);
            ItemMeta m = it.getItemMeta();
            m.displayName(Component.text(key, NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
            it.setItemMeta(m);
            List<Component> l = new ArrayList<>(extraLore);
            l.add(0, plain("這種物品現在產生不了（MythicMobs 沒有這個物品？）", NamedTextColor.RED));
            extraLore = l;
        }
        it.setAmount(1);
        ItemMeta meta = it.getItemMeta();
        List<Component> lore = new ArrayList<>();
        if (meta.hasLore() && meta.lore() != null) {
            lore.addAll(meta.lore());
            lore.add(Component.empty());
        }
        lore.addAll(extraLore);
        meta.lore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        it.setItemMeta(meta);
        return it;
    }

    /** 選單說明用的一行字（不斜體）。 */
    public static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
