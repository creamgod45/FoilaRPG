package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml v19 → v20：通知的全服開關、經驗加成上限。
 * <ul>
 *   <li>{@code notifications}：每種通知 true/false（升級、點數、職業、獲得經驗、經驗加成、補魔力與補血、管理員調整）。</li>
 *   <li>{@code xp-boost.max-multiplier: 5.0}：所有經驗加成加總後的倍率上限。</li>
 * </ul>
 * 已有的鍵不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV20NotificationsAndXpBoost extends ConfigMigration {

    @Override
    public int version() {
        return 20;
    }

    @Override
    public String description() {
        return "通知的全服開關（notifications）、經驗加成上限（xp-boost）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        if (cfg.contains("notifications", true)) {
            changes.kept("notifications", "（已存在）");
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : List.of("level-up", "points", "class", "xp-gain", "xp-boost", "restore", "admin")) {
                m.put(k, true);
            }
            cfg.createSection("notifications", m);
            cfg.setComments("notifications", List.of(
                    "通知（v20 新增）：false = 全服關閉這種通知。管理員也可以用 /foilaadmin notify 改（會蓋過這裡）。",
                    "玩家可以用 /foila notify 或角色選單的「通知設定」自己關閉。",
                    "level-up 升級、points 拿到點數、class 選職業與轉職、xp-gain 獲得經驗（動作列）、",
                    "xp-boost 經驗加成開始與結束、restore 補魔力與補血（動作列）、admin 管理員調整了你的資料。"));
            changes.added("notifications", m);
        }
        String key = "xp-boost.max-multiplier";
        if (cfg.contains(key, true)) {
            changes.kept(key, cfg.get(key));
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("max-multiplier", 5.0);
            if (cfg.isConfigurationSection("xp-boost")) {
                cfg.set(key, 5.0);
            } else {
                cfg.createSection("xp-boost", m);
            }
            cfg.setComments("xp-boost", List.of(
                    "職業經驗加成（v20 新增，/foilaxp boost）：同一個名稱重新給會取代，不同名稱相加",
                    "（x1.5 和 x2 = x2.5），永久和限時一樣相加；max-multiplier 是加總後的上限。"));
            changes.added(key, 5.0);
        }
    }
}
