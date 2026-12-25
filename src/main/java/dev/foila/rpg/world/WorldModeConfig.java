package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;
import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.ModeProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 讀取並驗證 config.yml 的 {@code world-modes}。沒有這個區段時用 {@link WorldModeRules#DEFAULTS}
 * （rpg 群組 = RPG 世界、city 群組 = 末日城市）。錯誤一次列出後拋出 IllegalArgumentException。
 *
 * <pre>
 * world-modes:
 *   default: rpg
 *   groups:
 *     rpg: rpg
 *     city: city
 *   modes:
 *     city:
 *       classes: false
 *       skills: false
 *       attributes: [str, vit, agi]
 *       zero-derived: [mp, matk, cooldown_reduction]
 *   progression:          # 可省略：沒列的背包群組用它的模式名稱
 *     rpg: [rpg]
 *     city: [city]
 * </pre>
 */
public final class WorldModeConfig {

    private WorldModeConfig() {
    }

    /**
     * @param inventoryGroups 已設定的背包群組（沒寫 groups 時用來推測模式）；null = 用內建預設
     */
    public static WorldModeRules load(ConfigurationSection root, Set<String> inventoryGroups) {
        List<String> problems = new ArrayList<>();
        WorldModeRules r = load(root, inventoryGroups, problems);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return r;
    }

    public static WorldModeRules load(ConfigurationSection root, Set<String> inventoryGroups, List<String> problems) {
        ConfigurationSection c = root.getConfigurationSection("world-modes");
        if (c == null) {
            if (inventoryGroups == null) {
                return WorldModeRules.DEFAULTS;
            }
            Map<String, WorldMode> guessed = new LinkedHashMap<>();
            for (String g : inventoryGroups) {
                guessed.put(g, guess(g));
            }
            return new WorldModeRules(WorldMode.RPG, guessed, Map.of(), MenuKey.DEFAULTS);
        }
        WorldMode def = mode(c.getString("default", "rpg"), "world-modes.default", problems).orElse(WorldMode.RPG);
        Map<String, WorldMode> groups = new LinkedHashMap<>();
        ConfigurationSection gs = c.getConfigurationSection("groups");
        if (gs != null) {
            for (String g : gs.getKeys(false)) {
                // 背包群組不存在只是用不到，不算錯（刪掉群組時不會因此啟動失敗）
                mode(gs.getString(g), "world-modes.groups." + g, problems).ifPresent(m -> groups.put(g, m));
            }
        } else if (inventoryGroups != null) {
            for (String g : inventoryGroups) {
                groups.put(g, guess(g));
            }
        } else {
            groups.putAll(WorldModeRules.DEFAULTS.groupModes());
        }
        Map<WorldMode, ModeProfile> profiles = new EnumMap<>(WorldMode.class);
        Map<WorldMode, KillXpTable> killXp = new EnumMap<>(WorldMode.class);
        ConfigurationSection ms = c.getConfigurationSection("modes");
        if (ms != null) {
            for (String key : ms.getKeys(false)) {
                Optional<WorldMode> m = mode(key, "world-modes.modes 的模式", problems);
                ConfigurationSection s = ms.getConfigurationSection(key);
                if (m.isEmpty() || s == null) {
                    continue;
                }
                profiles.put(m.get(), profile(s, "world-modes.modes." + key,
                        WorldModeRules.DEFAULTS.profile(m.get()), problems));
                ConfigurationSection xs = s.getConfigurationSection("kill-xp");
                if (xs != null) {
                    killXp.put(m.get(), killXp(xs, "world-modes.modes." + key + ".kill-xp", problems));
                }
            }
        }
        return new WorldModeRules(def, groups, profiles, menuKey(c.getConfigurationSection("menu-key"), problems),
                progression(c.getConfigurationSection("progression"), problems), killXp);
    }

    /** world-modes.modes.&lt;模式&gt;.kill-xp（見 {@link KillXpTable}）。 */
    static KillXpTable killXp(ConfigurationSection s, String path, List<String> problems) {
        long def = nonNegative(s, "default", 0, path, problems);
        Map<String, Long> types = longs(s.getConfigurationSection("types"), path + ".types", true, problems);
        Map<String, Long> citygen = longs(s.getConfigurationSection("citygen"), path + ".citygen", false, problems);
        for (String k : citygen.keySet()) {
            if (!k.equals(KillXpTable.HOSTILE_PATROL) && !k.equals(KillXpTable.HOSTILE_SURVIVOR)) {
                problems.add(path + ".citygen 只認得 " + KillXpTable.HOSTILE_PATROL + "、" + KillXpTable.HOSTILE_SURVIVOR + "：" + k);
            }
        }
        ConfigurationSection mm = s.getConfigurationSection("mythicmobs");
        long mythicDefault = mm == null ? def : nonNegative(mm, "default", def, path + ".mythicmobs", problems);
        Map<String, Long> mythicNames = mm == null ? Map.of()
                : longs(mm.getConfigurationSection("names"), path + ".mythicmobs.names", false, problems);
        ConfigurationSection em = s.getConfigurationSection("elitemobs");
        double perLevel = em == null ? 0 : em.getDouble("per-level", 0);
        if (!(perLevel >= 0)) {
            problems.add(path + ".elitemobs.per-level 不可為負數");
            perLevel = 0;
        }
        long eliteMin = em == null ? def : nonNegative(em, "min", def, path + ".elitemobs", problems);
        return new KillXpTable(def, types, citygen, mythicDefault, mythicNames, perLevel, eliteMin);
    }

    private static long nonNegative(ConfigurationSection s, String key, long d, String path, List<String> problems) {
        if (!s.contains(key)) {
            return d;
        }
        long v = s.getLong(key, -1);
        if (!(s.isInt(key) || s.isLong(key)) || v < 0) {
            problems.add(path + "." + key + " 必須是 0 以上的整數");
            return d;
        }
        return v;
    }

    private static Map<String, Long> longs(ConfigurationSection s, String path, boolean upper, List<String> problems) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (s == null) {
            return out;
        }
        for (String k : s.getKeys(false)) {
            long v = nonNegative(s, k, -1, path, problems);
            if (v >= 0) {
                out.put(upper ? k.toUpperCase(java.util.Locale.ROOT) : k, v);
            }
        }
        return out;
    }

    /**
     * world-modes.progression：進度群組 → [背包群組, ...]。等級、經驗、屬性點、職業、技能在每個進度群組各存一份。
     * 沒列的背包群組用它的模式名稱（rpg 或 city）當進度群組。
     */
    static Map<String, String> progression(ConfigurationSection s, List<String> problems) {
        Map<String, String> out = new LinkedHashMap<>();
        if (s == null) {
            return out;
        }
        for (String prog : s.getKeys(false)) {
            if (!dev.foila.rpg.world.WorldGroups.GROUP_ID.matcher(prog).matches()) {
                problems.add("world-modes.progression 的進度群組名稱只能用小寫英數、底線、連字號（1 到 32 字）：" + prog);
                continue;
            }
            for (String inv : s.getStringList(prog)) {
                String g = inv.trim();
                if (g.isEmpty()) {
                    continue;
                }
                String before = out.putIfAbsent(g, prog);
                if (before != null && !before.equals(prog)) {
                    problems.add("world-modes.progression：背包群組 " + g + " 同時列在 " + before + " 與 " + prog);
                }
            }
        }
        return out;
    }

    /** world-modes.menu-key；沒有這個區段時用預設（開啟，城市 /cm，RPG 世界 player_main）。 */
    private static MenuKey menuKey(ConfigurationSection s, List<String> problems) {
        if (s == null) {
            return MenuKey.DEFAULTS;
        }
        Map<WorldMode, MenuKey.Command> cmds = new EnumMap<>(WorldMode.class);
        cmds.putAll(MenuKey.DEFAULTS.commands());
        ConfigurationSection cs = s.getConfigurationSection("commands");
        if (cs != null) {
            for (WorldMode m : WorldMode.values()) {
                if (cs.contains(m.id())) {
                    cmds.put(m, MenuKey.Command.parse(cs.getString(m.id(), "")));
                }
            }
        }
        return new MenuKey(s.getBoolean("enabled", true), cmds,
                dev.foila.rpg.config.IgnoredGameModes.read(s, "world-modes.menu-key", problems));
    }

    private static ModeProfile profile(ConfigurationSection s, String path, ModeProfile d, List<String> problems) {
        Set<PrimaryAttribute> attrs = EnumSet.noneOf(PrimaryAttribute.class);
        if (s.isList("attributes")) {
            for (String raw : s.getStringList("attributes")) {
                PrimaryAttribute.find(raw).ifPresentOrElse(attrs::add,
                        () -> problems.add(path + ".attributes：未知的基礎屬性 " + raw + "（str vit agi dex int luk）"));
            }
        } else {
            attrs.addAll(d.attributes());
        }
        Set<DerivedStat> zero = EnumSet.noneOf(DerivedStat.class);
        if (s.isList("zero-derived")) {
            for (String raw : s.getStringList("zero-derived")) {
                DerivedStat.find(raw).ifPresentOrElse(zero::add,
                        () -> problems.add(path + ".zero-derived：未知的衍生數值 " + raw));
            }
        } else {
            zero.addAll(d.zeroDerived());
        }
        if (zero.contains(DerivedStat.HP)) {
            problems.add(path + ".zero-derived 不能包含 hp（最大生命不能是 0）");
            zero.remove(DerivedStat.HP);
        }
        Double baseHealth = d.baseHealth();
        if (s.contains("base-health")) {
            double v = s.getDouble("base-health", Double.NaN);
            if (!(v >= 1 && v <= 5000)) {
                problems.add(path + ".base-health 必須介於 1 與 5000（起始最大生命）");
            } else {
                baseHealth = v;
            }
        }
        double mobDamage = d.mobDamage();
        if (s.contains("mob-damage-multiplier")) {
            double v = s.getDouble("mob-damage-multiplier", Double.NaN);
            if (!(v > 0 && v <= 100)) {
                problems.add(path + ".mob-damage-multiplier 必須大於 0、最多 100（怪物打玩家的傷害倍率）");
            } else {
                mobDamage = v;
            }
        }
        return new ModeProfile(s.getBoolean("classes", d.classes()), s.getBoolean("skills", d.skills()), attrs, zero,
                baseHealth, mobDamage);
    }

    /** 沒寫 groups 時的推測：名稱是 city 或 city 開頭（city-pvp）的背包群組是城市，其餘是 RPG 世界。 */
    static WorldMode guess(String group) {
        return group != null && group.startsWith("city") ? WorldMode.CITY : WorldMode.RPG;
    }

    private static Optional<WorldMode> mode(String raw, String path, List<String> problems) {
        Optional<WorldMode> m = WorldMode.find(raw);
        if (m.isEmpty()) {
            problems.add(path + " 只能是 rpg 或 city：" + raw);
        }
        return m;
    }
}
