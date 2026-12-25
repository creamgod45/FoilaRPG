package dev.foila.rpg.skill.mode;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * 技能模式中死亡時，死亡掉落要和真正的背包一致（純邏輯，不依賴 Bukkit；{@code T} 在伺服器上是 ItemStack）。
 *
 * <p>正常情況下致命那一下的傷害事件裡就已經還原背包（{@link SkillModeListener#onLethalDamage}），原版接著用真正的背包算掉落，
 * 這裡用不到。只有不經過傷害事件的死亡（插件直接把血設成 0）才會在死亡事件裡發現玩家還在技能模式：
 * <ol>
 *   <li>最早（LOWEST）：還原背包；掉落清單拿掉技能模式物品；當時「不保留背包」就把還原的物品加進掉落（伺服器之後會清空背包），
 *       「保留背包」就不加（物品留在背包）。</li>
 *   <li>最後（MONITOR）：其他插件（墓碑、PvP 掉落規則）可能改了「保留背包」。改成不保留：補加進掉落，否則會被清掉；
 *       改成保留：從掉落拿掉，否則背包和掉落各一份（複製）。</li>
 * </ol>
 */
public final class DeathDrops<T> {

    private final List<T> restored;
    private final boolean assumedKeep;

    private DeathDrops(List<T> restored, boolean assumedKeep) {
        this.restored = List.copyOf(restored);
        this.assumedKeep = assumedKeep;
    }

    /** 致命傷害判斷：這一下會把生命（含吸收）打到 0 以下。 */
    public static boolean lethal(double finalDamage, double health, double absorption) {
        return finalDamage > 0 && finalDamage >= health + Math.max(0, absorption);
    }

    /** 死亡事件最早的處理：修正掉落並記下當時的假設。 */
    public static <T> DeathDrops<T> first(List<T> drops, Predicate<T> marker, List<T> restored, boolean keepInventory) {
        drops.removeIf(marker);
        if (!keepInventory) {
            drops.addAll(restored);
        }
        return new DeathDrops<>(restored, keepInventory);
    }

    /** 死亡事件最後的處理：「保留背包」被其他插件改過就補正掉落。 */
    public void last(List<T> drops, Predicate<T> marker, boolean keepInventory) {
        drops.removeIf(marker);
        if (keepInventory == assumedKeep) {
            return;
        }
        if (!keepInventory) {
            drops.addAll(restored);
        } else {
            for (T t : restored) {
                removeSame(drops, t);
            }
        }
    }

    private static <T> void removeSame(List<T> drops, T t) {
        for (int i = 0; i < drops.size(); i++) {
            if (drops.get(i) == t) {
                drops.remove(i);
                return;
            }
        }
    }

    public List<T> restored() {
        return new ArrayList<>(restored);
    }
}
