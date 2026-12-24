package dev.foila.rpg.config.migration;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.List;

/** config.yml v8 → v9：依世界分割背包與提袋（都預設關閉）。 */
public final class ConfigV9WorldInventoriesAndBags extends ConfigMigration {

    @Override
    public int version() {
        return 9;
    }

    @Override
    public String description() {
        return "新增 world-inventories（依世界群組分割背包）與 bags（提袋）區段，都預設關閉";
    }

    @Override
    public void apply(YamlConfiguration cfg, Changes changes) {
        addIfMissing(cfg, "world-inventories.enabled", false,
                List.of("依世界分割背包：同一群組的世界共用一份背包與狀態，不同群組各自一份。",
                        "啟用前先設定好 groups，並執行 /foiladb migrate 升到資料庫 v6。",
                        "不要同時開啟 WorldManager 的 enable-linked-inventory（兩邊會重複處理）。"), changes);
        addIfMissing(cfg, "world-inventories.default-group", "rpg",
                List.of("沒有列在 groups 的世界都屬於這個群組（小寫英數、底線、連字號）"), changes);
        if (!cfg.contains("world-inventories.groups", true)) {
            addIfMissing(cfg, "world-inventories.groups.city", List.of("city"),
                    List.of("群組名稱: [世界名稱, ...]。範例：末日城市世界自成一組，其他世界屬於 default-group"), changes);
        } else {
            changes.kept("world-inventories.groups", "（已有群組設定）");
        }
        addIfMissing(cfg, "world-inventories.include-dimensions", true,
                List.of("沒有列出的 X_nether、X_the_end 跟著 X 的群組"), changes);
        addIfMissing(cfg, "world-inventories.separate",
                List.of("inventory", "ender-chest", "experience", "health", "food", "potion-effects"),
                List.of("每個群組各自一份的項目，沒列的項目所有群組共用：",
                        "inventory（背包、快捷列、盔甲、副手）、ender-chest（終界箱）、experience（經驗）、",
                        "health（血量）、food（飢餓與飽和）、potion-effects（藥水效果）"), changes);
        addIfMissing(cfg, "world-inventories.save-player-file-after-switch", true,
                List.of("切換後立即寫入玩家存檔，再寫資料庫（當機時不會遺失或複製物品，建議保持 true）"), changes);
        addIfMissing(cfg, "world-inventories.safety-check-seconds", 5,
                List.of("每隔幾秒檢查一次線上玩家所在群組，補上漏掉的事件；0 = 關閉"), changes);

        addIfMissing(cfg, "bags.enabled", false,
                List.of("提袋（小背包）：提袋是一個物品，右鍵打開，內容只存在資料庫（不寫在物品上）。",
                        "同一個提袋同時只能一人打開；開著時不能移動提袋，提袋不能放進提袋。",
                        "啟用前先執行 /foiladb migrate 升到資料庫 v6。用 /foilabag give <種類> [玩家] 發提袋。"), changes);
        addIfMissing(cfg, "bags.save-ticks", 20,
                List.of("打開期間，內容變動後多久寫一次玩家存檔與資料庫（tick，20 = 1 秒）；關閉時一定會寫"), changes);
        if (!cfg.contains("bags.types", true)) {
            addIfMissing(cfg, "bags.types.small.name", "小背包",
                    List.of("提袋種類：name 顯示名稱、material 物品材質、rows 容量列數（每列 9 格，1 到 6）、",
                            "groups 可以打開的世界群組（空 = 任何群組）"), changes);
            addIfMissing(cfg, "bags.types.small.material", "LEATHER", List.of(), changes);
            addIfMissing(cfg, "bags.types.small.rows", 2, List.of(), changes);
            addIfMissing(cfg, "bags.types.small.groups", List.of(), List.of(), changes);
            addIfMissing(cfg, "bags.types.large.name", "大背包", List.of(), changes);
            addIfMissing(cfg, "bags.types.large.material", "RABBIT_HIDE", List.of(), changes);
            addIfMissing(cfg, "bags.types.large.rows", 4, List.of(), changes);
            addIfMissing(cfg, "bags.types.large.groups", List.of(), List.of(), changes);
        } else {
            changes.kept("bags.types", "（已有提袋種類設定）");
        }
        addIfMissing(cfg, "bags.deny-materials", List.of(),
                List.of("不能放進提袋的物品材質（例如 SHULKER_BOX）；提袋本身一律不能放進提袋"), changes);
    }
}
