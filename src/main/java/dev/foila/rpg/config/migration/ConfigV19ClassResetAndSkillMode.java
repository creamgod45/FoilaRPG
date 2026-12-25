package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * config.yml v18 → v19：玩家重設職業、技能模式的背包限制。
 * <ul>
 *   <li>{@code class-reset}：/foila class reset 的費用、冷卻、是否退回屬性點、確認時間。</li>
 *   <li>{@code skill-system.mode.allowed-commands: []}：技能模式中仍可用的指令（/foila skillmode 一律可用）。</li>
 * </ul>
 * 已有的鍵不動。新增的內容寫死在這裡（已發布後不可修改）。
 */
public final class ConfigV19ClassResetAndSkillMode extends ConfigMigration {

    @Override
    public int version() {
        return 19;
    }

    @Override
    public String description() {
        return "玩家重設職業（class-reset）、技能模式中可用的指令（skill-system.mode）";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        if (cfg.contains("class-reset", true)) {
            changes.kept("class-reset", "（已存在）");
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("enabled", true);
            m.put("cost", 0);
            m.put("currency", "rpg");
            m.put("cooldown-hours", 24);
            m.put("refund-attributes", true);
            m.put("confirm-seconds", 30);
            cfg.createSection("class-reset", m);
            cfg.setComments("class-reset", List.of(
                    "玩家重設職業（/foila class reset，v19 新增）：等級與經驗保留，職業清空可以重選，",
                    "已學技能忘掉並退回技能點、技能列清空；refund-attributes: true 時已分配的屬性點也退回。",
                    "cost 從 currency 的錢包扣（0 = 免費），cooldown-hours 是兩次重設之間至少隔幾小時（0 = 不限制），",
                    "confirm-seconds 是輸入 confirm 的期限。只在職業生效的世界（RPG）能用。管理員用 /foilaadmin，不受這些限制。"));
            changes.added("class-reset", m);
        }
        if (!cfg.isConfigurationSection("skill-system")) {
            changes.kept("skill-system.mode", "（沒有 skill-system 區段，略過）");
            return;
        }
        String key = "skill-system.mode.allowed-commands";
        if (cfg.contains(key, true)) {
            changes.kept(key, cfg.get(key));
            return;
        }
        cfg.set(key, List.of());
        cfg.setComments("skill-system.mode", List.of(
                "技能模式（v19 改版）：進入時背包先存檔再清空，快捷欄 1～8 是技能、第 9 格是技能模式物品；",
                "模式中不能撿東西、丟東西、交易、開任何介面或選單、使用指令。盔甲與副手照常穿著。",
                "allowed-commands：模式中仍可用的指令（不含斜線，例如 [msg, r]）。/foila skillmode 一律可用。"));
        changes.added(key, List.of());
    }
}
