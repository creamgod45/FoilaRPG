package dev.foila.rpg.config.migration;

import java.util.ArrayList;
import java.util.List;

/**
 * 一個受版本管理的設定檔。
 *
 * @param fileName       檔名（插件資料夾內）
 * @param versionKey     版本號鍵名
 * @param missingVersion 檔案沒有版本號時視為哪一版
 * @param steps          版本步驟，必須從 missingVersion + 1 起連續遞增
 */
public record ConfigFileSpec(String fileName, String versionKey, int missingVersion, List<ConfigMigration> steps) {

    public ConfigFileSpec {
        steps = List.copyOf(steps);
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            int expected = missingVersion + 1 + i;
            if (steps.get(i).version() != expected) {
                problems.add(steps.get(i).name() + " 的版本是 " + steps.get(i).version() + "，應為 " + expected);
            }
        }
        if (steps.isEmpty()) {
            problems.add("沒有任何步驟");
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(fileName + " 的設定檔遷移定義無效：" + String.join("；", problems));
        }
    }

    public int latest() {
        return steps.get(steps.size() - 1).version();
    }

    /** config.yml：最新版本 = {@code Settings.CONFIG_VERSION}。沒有 config-version 的舊檔視為 v1。 */
    public static final ConfigFileSpec CONFIG = new ConfigFileSpec("config.yml", "config-version", 1, List.of(
            new ConfigV2Baseline(),
            new ConfigV3DatabasePool(),
            new ConfigV4Economy(),
            new ConfigV5DatabaseMigration(),
            new ConfigV6CombatAndDbTimeout(),
            new ConfigV7EliteMobsBridge(),
            new ConfigV8MythicMobsBridge(),
            new ConfigV9WorldInventoriesAndBags(),
            new ConfigV10ClientGameModeSwitcher(),
            new ConfigV11SplitCurrencies(),
            new ConfigV12WorldGroups(),
            new ConfigV13ClassesAndSkillSystem(),
            new ConfigV14WorldModes(),
            new ConfigV15ProgressionAndAdvance(),
            new ConfigV16CityHealthAndKillXp(),
            new ConfigV17CityMobDamage(),
            new ConfigV18IgnoreGameModes(),
            new ConfigV19ClassResetAndSkillMode(),
            new ConfigV20NotificationsAndXpBoost()));

    /** skills.yml：沒有版本號的檔案視為 v0。 */
    public static final ConfigFileSpec SKILLS = new ConfigFileSpec("skills.yml", "config-version", 0, List.of(
            new SkillsV1Baseline(),
            new SkillsV2BranchesAndActives(),
            new SkillsV3Tags()));

    public static List<ConfigFileSpec> all() {
        return List.of(CONFIG, SKILLS);
    }
}
