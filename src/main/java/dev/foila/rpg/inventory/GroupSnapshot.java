package dev.foila.rpg.inventory;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 某個群組的一份玩家狀態。只有 {@link #aspects()} 列出的項目有值，其他欄位是 null。
 * 物品以 Paper 的 {@code ItemStack#serializeAsBytes()} 位元組保存（含資料版本，日後升級 Minecraft 會自動轉換），
 * 空格是長度 0 的陣列。
 *
 * @param group      群組
 * @param revision   版本（越大越新；資料庫只接受比現有新的版本）
 * @param aspects    這份快照包含的項目
 * @param inventory  PlayerInventory 的全部格子（41 格：36 背包、4 盔甲、1 副手）
 * @param enderChest 終界箱 27 格
 * @param experience 經驗
 * @param health     血量
 * @param food       飢餓
 * @param effects    藥水效果
 */
public record GroupSnapshot(
        String group,
        long revision,
        Set<InventoryAspect> aspects,
        List<byte[]> inventory,
        List<byte[]> enderChest,
        Experience experience,
        Double health,
        Food food,
        List<Effect> effects
) {

    public GroupSnapshot {
        Objects.requireNonNull(group, "group");
        aspects = aspects.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(aspects));
        inventory = inventory == null ? null : List.copyOf(inventory);
        enderChest = enderChest == null ? null : List.copyOf(enderChest);
        effects = effects == null ? null : List.copyOf(effects);
    }

    public boolean has(InventoryAspect aspect) {
        return aspects.contains(aspect);
    }

    public record Experience(int level, float progress, int total) {
    }

    public record Food(int level, float saturation, float exhaustion) {
    }

    /** 藥水效果；type 是命名空間鍵（例如 minecraft:speed），duration -1 = 無限。 */
    public record Effect(String type, int duration, int amplifier, boolean ambient, boolean particles, boolean icon) {
    }

    /** 內容比較（byte[] 依內容比對），測試用。 */
    public boolean sameContent(GroupSnapshot o) {
        return o != null && group.equals(o.group) && revision == o.revision && aspects.equals(o.aspects)
                && sameItems(inventory, o.inventory) && sameItems(enderChest, o.enderChest)
                && Objects.equals(experience, o.experience) && Objects.equals(health, o.health)
                && Objects.equals(food, o.food) && Objects.equals(effects, o.effects);
    }

    private static boolean sameItems(List<byte[]> a, List<byte[]> b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!Arrays.equals(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }
}
