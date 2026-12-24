package dev.foila.rpg.api;

import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Set;

/**
 * 世界模式的共用查詢介面。FoilaRPG 啟用時註冊到 Bukkit 的 ServicesManager：
 *
 * <pre>{@code
 * WorldModeService modes = Bukkit.getServicesManager().load(WorldModeService.class);
 * if (modes != null && modes.isCity(player)) { ... }
 * }</pre>
 *
 * <p>沒有編譯期相依的插件（EliteMobs-Folia、CityGen）以類別名稱 {@code dev.foila.rpg.api.WorldModeService}
 * 從 FoilaRPG 的類別載入器取得這個介面，再用反射呼叫只用 {@code String}／{@code boolean}／{@code Set<String>}
 * 的方法（標了「反射友善」的那些），所以這些方法的名稱與參數要維持穩定。
 *
 * <p>所有方法都可以在任何執行緒呼叫，結果只看世界名稱與設定（重新載入 {@code /foilagroups reload} 後立即更新）。
 * 玩家換到不同模式的世界時，FoilaRPG 在玩家的區域執行緒上觸發 {@link dev.foila.rpg.api.event.WorldModeChangeEvent}。
 */
public interface WorldModeService {

    /** 世界的模式。沒歸類的世界用 world-modes.default（預設 rpg）。 */
    WorldMode modeOf(String worldName);

    default WorldMode modeOf(World world) {
        return modeOf(world == null ? null : world.getName());
    }

    /** 玩家目前所在世界的模式。 */
    default WorldMode modeOf(Player player) {
        return modeOf(player == null ? null : player.getWorld());
    }

    default boolean isRpg(Player player) {
        return modeOf(player) == WorldMode.RPG;
    }

    default boolean isCity(Player player) {
        return modeOf(player) == WorldMode.CITY;
    }

    default boolean isRpg(World world) {
        return modeOf(world) == WorldMode.RPG;
    }

    default boolean isCity(World world) {
        return modeOf(world) == WorldMode.CITY;
    }

    // ---- 反射友善：只用 String、boolean、Set<String> ----

    /** 世界模式的代號：{@code "rpg"} 或 {@code "city"}。（反射友善） */
    default String modeId(String worldName) {
        return modeOf(worldName).id();
    }

    /** 這個世界能不能選職業、轉職，職業的起始與成長屬性是否生效。（反射友善） */
    boolean classesEnabled(String worldName);

    /** 這個世界能不能學、放技能，技能被動加成是否生效（FoilaRPG 與 EliteMobs 的武器技能都看這個）。（反射友善） */
    boolean skillsEnabled(String worldName);

    /** 這個世界生效的基礎屬性鍵（str、vit、agi、dex、int、luk 的子集）。（反射友善） */
    Set<String> activeAttributes(String worldName);

    /** 這個世界某個基礎屬性（str、vit…）是否生效。（反射友善） */
    default boolean attributeActive(String worldName, String attributeKey) {
        return attributeKey != null && activeAttributes(worldName).contains(attributeKey.trim().toLowerCase(java.util.Locale.ROOT));
    }
}
