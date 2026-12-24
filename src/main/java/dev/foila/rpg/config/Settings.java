package dev.foila.rpg.config;

import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.Formulas;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatModifier;
import dev.foila.rpg.economy.CurrencyDef;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.cmi.CmiImportSettings;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.ServicePriority;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 設定讀取與驗證。所有錯誤一次列出後拋出 IllegalArgumentException，
 * 由 onEnable 記錄並停用插件，避免以錯誤設定上線。
 */
public record Settings(
        DbSettings db,
        int levelCap,
        long xpBaseStep,
        long xpPerLevelStep,
        int skillPointsPerLevel,
        long defaultMobXp,
        Map<String, Long> mobXp,
        int autosaveSeconds,
        List<RpgClass> classes,
        Formulas formulas,
        BossSettings boss,
        EconomySettings economy,
        MigrationSettings migration,
        EliteMobsSettings elitemobs,
        MythicMobsSettings mythicmobs
) {

    /** 沒有 EliteMobs 設定的舊呼叫端與測試使用預設值。 */
    public Settings(DbSettings db, int levelCap, long xpBaseStep, long xpPerLevelStep, int skillPointsPerLevel,
                    long defaultMobXp, Map<String, Long> mobXp, int autosaveSeconds, List<RpgClass> classes,
                    Formulas formulas, BossSettings boss, EconomySettings economy, MigrationSettings migration) {
        this(db, levelCap, xpBaseStep, xpPerLevelStep, skillPointsPerLevel, defaultMobXp, mobXp, autosaveSeconds,
                classes, formulas, boss, economy, migration, EliteMobsSettings.DEFAULTS, MythicMobsSettings.DEFAULTS);
    }

    /**
     * MythicMobs 傷害整合設定：MythicMobs 算好基礎傷害（怪物攻擊力、技能），核心做最後結算。
     *
     * @param enabled                  有安裝 MythicMobs 時是否由核心做最後結算
     * @param damageToMobMultiplier    玩家打 MythicMobs 怪的最終倍率
     * @param damageToPlayerMultiplier MythicMobs 怪打玩家的最終倍率
     */
    public record MythicMobsSettings(boolean enabled, double damageToMobMultiplier, double damageToPlayerMultiplier) {
        public static final MythicMobsSettings DEFAULTS = new MythicMobsSettings(true, 1.0, 1.0);
    }

    /** 精英怪打玩家時，基礎傷害取自哪裡。 */
    public enum EliteDamageBase {
        /** 怪物原版攻擊力（方案 C 預設，怪物等級不影響傷害）。 */
        VANILLA,
        /** EliteMobs 自己算出的傷害（含等級差）。 */
        ELITEMOBS
    }

    /**
     * EliteMobs 傷害整合設定（方案 C：數值歸核心）。
     *
     * @param enabled                  有安裝 EliteMobs 時是否由核心結算玩家與精英怪之間的傷害
     * @param eliteToPlayerBase        精英怪打玩家的基礎傷害來源
     * @param damageToEliteMultiplier  玩家打精英怪的最終倍率
     * @param damageToPlayerMultiplier 精英怪打玩家的最終倍率
     * @param blockingReduction        舉盾時精英怪近戰傷害的減免比例
     */
    public record EliteMobsSettings(boolean enabled, EliteDamageBase eliteToPlayerBase,
                                    double damageToEliteMultiplier, double damageToPlayerMultiplier,
                                    double blockingReduction) {
        public static final EliteMobsSettings DEFAULTS =
                new EliteMobsSettings(true, EliteDamageBase.VANILLA, 1.0, 1.0, 0.8);
    }

    /** 資料庫結構遷移模式。 */
    public enum MigrationMode {
        /** 啟動時不自動遷移，由 /foiladb 指令手動執行（預設）。 */
        MANUAL,
        /** 啟動時自動升級到最新版本。 */
        AUTO
    }

    /**
     * 資料庫遷移設定。
     *
     * @param mode        遷移模式
     * @param maintenance 啟動時一律進入維護模式（不自動遷移、不啟用 RPG 與經濟功能）
     */
    public record MigrationSettings(MigrationMode mode, boolean maintenance) {
    }

    /**
     * 資料庫連線設定。密碼可留空，改由環境變數 FOILA_DB_PASSWORD 提供。
     * 連線池（HikariCP）與工作執行緒數量也在這裡。
     */
    public record DbSettings(
            String url,
            String username,
            String password,
            int maxPoolSize,
            int minIdle,
            long connectionTimeoutMs,
            long idleTimeoutMs,
            long maxLifetimeMs,
            int workerThreads,
            long statementTimeoutMs
    ) {
        /** 預設的單一 SQL 逾時（config.yml 的 database.pool.statement-timeout-ms）。 */
        public static final long DEFAULT_STATEMENT_TIMEOUT_MS = 10_000;

        /** 沒有指定 SQL 逾時的舊呼叫端與測試使用預設值。 */
        public DbSettings(String url, String username, String password, int maxPoolSize, int minIdle,
                          long connectionTimeoutMs, long idleTimeoutMs, long maxLifetimeMs, int workerThreads) {
            this(url, username, password, maxPoolSize, minIdle, connectionTimeoutMs, idleTimeoutMs, maxLifetimeMs,
                    workerThreads, DEFAULT_STATEMENT_TIMEOUT_MS);
        }
    }

    /** Boss 設定。 */
    public record BossSettings(
            boolean enabled,
            String name,
            String entityType,
            double maxHealth,
            double attackDamage,
            double enrageThreshold,
            double enrageDamageMultiplier,
            long rewardXp,
            String world,
            double x,
            double y,
            double z
    ) {
    }

    /**
     * 經濟設定。金額在設定檔以貨幣單位書寫，載入後換算為分。
     *
     * @param currencies      所有貨幣（設定檔順序）；代號與世界群組相同
     * @param defaultCurrency 世界群組沒有同名貨幣時使用的貨幣
     * @param registerVault   是否向 Vault 註冊
     * @param vaultPriority   Vault 提供者優先級
     * @param payMinCents     /foilapay 的最低金額（分）
     * @param cmiImport       一次性 CMI 餘額匯入的設定
     */
    public record EconomySettings(
            List<CurrencyDef> currencies,
            String defaultCurrency,
            boolean registerVault,
            ServicePriority vaultPriority,
            long payMinCents,
            CmiImportSettings cmiImport
    ) {
        public EconomySettings {
            currencies = List.copyOf(currencies);
        }

        public CurrencyDef defaultCurrencyDef() {
            return currencies.stream().filter(c -> c.id().equals(defaultCurrency)).findFirst().orElseThrow();
        }

        /** 預設貨幣的單數名稱。 */
        public String currencySingular() {
            return defaultCurrencyDef().singular();
        }

        /** 預設貨幣的複數名稱。 */
        public String currencyPlural() {
            return defaultCurrencyDef().plural();
        }

        /** 預設貨幣的初始餘額（分）。 */
        public long startingBalanceCents() {
            return defaultCurrencyDef().startingBalanceCents();
        }
    }

    /** config.yml 目前的版本；遷移步驟在 {@code config.migration.ConfigFileSpec#CONFIG}。 */
    public static final int CONFIG_VERSION = dev.foila.rpg.config.migration.ConfigFileSpec.CONFIG.latest();

    public static Settings load(FileConfiguration cfg, Map<String, String> env) {
        List<String> problems = new ArrayList<>();

        String url = cfg.getString("database.url", "");
        String user = cfg.getString("database.username", "");
        String pw = cfg.getString("database.password", "");
        if (pw == null || pw.isBlank()) {
            pw = env.getOrDefault("FOILA_DB_PASSWORD", "");
        }
        if (url == null || !url.startsWith("jdbc:postgresql:")) {
            problems.add("database.url 必須是 jdbc:postgresql:// 開頭");
        }
        if (user == null || user.isBlank()) {
            problems.add("database.username 不可為空");
        }
        if (pw == null || pw.isBlank()) {
            problems.add("資料庫密碼未設定（database.password 或環境變數 FOILA_DB_PASSWORD）");
        }

        int maxPool = cfg.getInt("database.pool.maximum-pool-size", 8);
        int minIdle = cfg.getInt("database.pool.minimum-idle", 2);
        long connTimeout = cfg.getLong("database.pool.connection-timeout-ms", 5000);
        long idleTimeout = cfg.getLong("database.pool.idle-timeout-ms", 600000);
        long maxLifetime = cfg.getLong("database.pool.max-lifetime-ms", 1800000);
        int workers = cfg.getInt("database.pool.worker-threads", 4);
        long statementTimeout = cfg.getLong("database.pool.statement-timeout-ms",
                DbSettings.DEFAULT_STATEMENT_TIMEOUT_MS);
        if (maxPool < 1 || maxPool > 100) {
            problems.add("database.pool.maximum-pool-size 必須介於 1 與 100 之間");
        }
        if (minIdle < 0 || minIdle > maxPool) {
            problems.add("database.pool.minimum-idle 必須介於 0 與 maximum-pool-size 之間");
        }
        if (connTimeout < 250) {
            problems.add("database.pool.connection-timeout-ms 不可小於 250");
        }
        if (idleTimeout < 10000 || maxLifetime < 30000 || (idleTimeout > maxLifetime && maxLifetime > 0)) {
            problems.add("database.pool 的 idle-timeout-ms 不可小於 10000，max-lifetime-ms 不可小於 30000，且 idle 不可大於 lifetime");
        }
        if (workers < 1 || workers > 32) {
            problems.add("database.pool.worker-threads 必須介於 1 與 32 之間");
        }
        if (statementTimeout != 0 && (statementTimeout < 1000 || statementTimeout > 600_000)) {
            problems.add("database.pool.statement-timeout-ms 必須是 0（不限制）或介於 1000 與 600000 之間");
        }

        int levelCap = cfg.getInt("progression.level-cap", 60);
        long base = cfg.getLong("progression.xp-base-step", 50);
        long perLevel = cfg.getLong("progression.xp-per-level-step", 12);
        int skillPointsPerLevel = cfg.getInt("progression.skill-points-per-level", 1);
        if (levelCap < 1) {
            problems.add("progression.level-cap 必須 >= 1");
        }
        if (base < 1 || perLevel < 0) {
            problems.add("progression.xp-base-step 必須 >= 1，xp-per-level-step 必須 >= 0");
        }
        if (skillPointsPerLevel < 0) {
            problems.add("progression.skill-points-per-level 不可為負數");
        }

        long defaultMobXp = cfg.getLong("progression.mob-xp.default", 4);
        Map<String, Long> mobXp = new HashMap<>();
        ConfigurationSection mobs = cfg.getConfigurationSection("progression.mob-xp");
        if (mobs != null) {
            for (String key : mobs.getKeys(false)) {
                if (!"default".equalsIgnoreCase(key)) {
                    mobXp.put(key.toUpperCase(Locale.ROOT), mobs.getLong(key));
                }
            }
        }

        int autosave = cfg.getInt("autosave-seconds", 300);
        if (autosave < 10) {
            problems.add("autosave-seconds 不可小於 10");
        }

        Formulas formulas = loadFormulas(cfg, problems);
        List<RpgClass> classes = loadClasses(cfg, levelCap, problems);
        BossSettings boss = loadBoss(cfg, problems);
        EconomySettings economy = loadEconomy(cfg, problems);

        String modeRaw = cfg.getString("database.migration.mode", "manual");
        MigrationMode mode = null;
        try {
            mode = MigrationMode.valueOf(String.valueOf(modeRaw).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            problems.add("database.migration.mode 必須是 manual 或 auto");
        }
        boolean maintenance = cfg.getBoolean("database.migration.maintenance", false);
        EliteMobsSettings elitemobs = loadEliteMobs(cfg, problems);
        MythicMobsSettings mythicmobs = loadMythicMobs(cfg, problems);

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        return new Settings(
                new DbSettings(url, user, pw, maxPool, minIdle, connTimeout, idleTimeout, maxLifetime, workers,
                        statementTimeout),
                levelCap, base, perLevel, skillPointsPerLevel,
                defaultMobXp, Map.copyOf(mobXp), autosave,
                List.copyOf(classes), formulas, boss, economy, new MigrationSettings(mode, maintenance),
                elitemobs, mythicmobs);
    }

    private static MythicMobsSettings loadMythicMobs(FileConfiguration cfg, List<String> problems) {
        MythicMobsSettings d = MythicMobsSettings.DEFAULTS;
        ConfigurationSection m = cfg.getConfigurationSection("mythicmobs");
        if (m == null) {
            return d;
        }
        boolean enabled = m.getBoolean("enabled", d.enabled());
        double toMob = m.getDouble("damage-to-mob-multiplier", d.damageToMobMultiplier());
        double toPlayer = m.getDouble("damage-to-player-multiplier", d.damageToPlayerMultiplier());
        if (!(toMob >= 0) || !(toPlayer >= 0) || !Double.isFinite(toMob) || !Double.isFinite(toPlayer)) {
            problems.add("mythicmobs.damage-to-mob-multiplier 與 damage-to-player-multiplier 必須是 0 以上的數字");
        }
        return new MythicMobsSettings(enabled, toMob, toPlayer);
    }

    private static EliteMobsSettings loadEliteMobs(FileConfiguration cfg, List<String> problems) {
        EliteMobsSettings d = EliteMobsSettings.DEFAULTS;
        ConfigurationSection e = cfg.getConfigurationSection("elitemobs");
        if (e == null) {
            return d;
        }
        boolean enabled = e.getBoolean("enabled", d.enabled());
        EliteDamageBase base = d.eliteToPlayerBase();
        String rawBase = e.getString("elite-to-player-base", "vanilla");
        try {
            base = EliteDamageBase.valueOf(String.valueOf(rawBase).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            problems.add("elitemobs.elite-to-player-base 必須是 vanilla 或 elitemobs");
        }
        double toElite = e.getDouble("damage-to-elite-multiplier", d.damageToEliteMultiplier());
        double toPlayer = e.getDouble("damage-to-player-multiplier", d.damageToPlayerMultiplier());
        double blocking = e.getDouble("blocking-reduction", d.blockingReduction());
        if (!(toElite >= 0) || !(toPlayer >= 0) || !Double.isFinite(toElite) || !Double.isFinite(toPlayer)) {
            problems.add("elitemobs.damage-to-elite-multiplier 與 damage-to-player-multiplier 必須是 0 以上的數字");
        }
        if (!(blocking >= 0 && blocking <= 1)) {
            problems.add("elitemobs.blocking-reduction 必須介於 0 與 1 之間");
        }
        return new EliteMobsSettings(enabled, base, toElite, toPlayer, blocking);
    }

    private static EconomySettings loadEconomy(FileConfiguration cfg, List<String> problems) {
        ConfigurationSection e = cfg.getConfigurationSection("economy");
        if (e == null) {
            problems.add("缺少 economy 區段");
            return null;
        }
        List<CurrencyDef> currencies = new ArrayList<>();
        ConfigurationSection cs = e.getConfigurationSection("currencies");
        if (cs == null) {
            // 分貨幣前（config v9 以前）的寫法：只有一種貨幣，代號 rpg
            CurrencyDef legacy = currency(CurrencyDef.LEGACY, e.getString("currency-singular", "金幣"),
                    e.getString("currency-plural", "金幣"), e.getDouble("starting-balance", 0), "economy", problems);
            if (legacy != null) {
                currencies.add(legacy);
            }
        } else {
            for (String id : cs.getKeys(false)) {
                ConfigurationSection c = cs.getConfigurationSection(id);
                String path = "economy.currencies." + id;
                if (c == null) {
                    problems.add(path + " 必須是區段（singular、plural、starting-balance）");
                    continue;
                }
                if (!CurrencyDef.ID.matcher(id).matches()) {
                    problems.add(path + "：貨幣代號只能用小寫英數、底線、連字號（1 到 32 字），且要與世界群組名稱相同");
                    continue;
                }
                CurrencyDef def = currency(id, c.getString("singular"), c.getString("plural", c.getString("singular")),
                        c.getDouble("starting-balance", 0), path, problems);
                if (def != null) {
                    currencies.add(def);
                }
            }
            if (currencies.isEmpty() && problems.stream().noneMatch(p -> p.startsWith("economy.currencies"))) {
                problems.add("economy.currencies 至少要有一種貨幣");
            }
        }
        // 預設貨幣 = world-groups.default-wallet（config v12 起）；舊設定用 economy.default-currency
        boolean modern = cfg.isConfigurationSection("world-groups");
        String defaultPath = modern ? "world-groups.default-wallet" : "economy.default-currency";
        String defaultCurrency = String.valueOf(cfg.getString(defaultPath, CurrencyDef.LEGACY)).trim();
        if (!currencies.isEmpty() && currencies.stream().noneMatch(c -> c.id().equals(defaultCurrency))) {
            problems.add(defaultPath + " 的 " + defaultCurrency + " 不在 economy.currencies 裡");
        }

        ServicePriority priority = ServicePriority.Highest;
        String raw = e.getString("vault-priority", "HIGHEST");
        Optional<ServicePriority> parsed = Optional.empty();
        for (ServicePriority p : ServicePriority.values()) {
            if (p.name().equalsIgnoreCase(raw == null ? "" : raw.trim())) {
                parsed = Optional.of(p);
            }
        }
        if (parsed.isPresent()) {
            priority = parsed.get();
        } else {
            problems.add("economy.vault-priority 必須是 LOWEST、LOW、NORMAL、HIGH 或 HIGHEST");
        }

        long payMin = 1;
        double payMinRaw = e.getDouble("pay.min-amount", 0.01);
        try {
            payMin = Money.fromDecimal(payMinRaw);
            if (payMin < 1) {
                problems.add("economy.pay.min-amount 至少 0.01");
            }
        } catch (IllegalArgumentException ex) {
            problems.add("economy.pay.min-amount 無效：" + ex.getMessage());
        }

        CmiImportSettings cmi = CmiImportSettings.load(e.getConfigurationSection("cmi-import"), problems);
        if (cmi != null && !currencies.isEmpty() && currencies.stream().noneMatch(c -> c.id().equals(cmi.targetCurrency()))) {
            problems.add("economy.cmi-import.target-currency 的 " + cmi.targetCurrency() + " 不在 economy.currencies 裡");
        }
        if (currencies.isEmpty()) {
            return null;
        }
        return new EconomySettings(currencies, defaultCurrency, e.getBoolean("register-vault", true), priority,
                payMin, cmi);
    }

    private static CurrencyDef currency(String id, String singular, String plural, double start, String path,
                                        List<String> problems) {
        boolean ok = true;
        if (singular == null || singular.isBlank() || plural == null || plural.isBlank()) {
            problems.add(path + " 的貨幣名稱（singular、plural）不可為空");
            ok = false;
        }
        long startCents = 0;
        if (start < 0) {
            problems.add(path + ".starting-balance 不可為負數");
            ok = false;
        } else {
            try {
                startCents = Money.fromDecimal(start);
            } catch (IllegalArgumentException ex) {
                problems.add(path + ".starting-balance 無效：" + ex.getMessage());
                ok = false;
            }
        }
        return ok ? new CurrencyDef(id, singular.trim(), plural.trim(), startCents) : null;
    }

    /** 讀取 attributes 區段：每個衍生數值的 base、coef（基礎屬性係數）、min、max，以及戰鬥常數。 */
    static Formulas loadFormulas(FileConfiguration cfg, List<String> problems) {
        int pointsPerLevel = cfg.getInt("attributes.points-per-level", 3);
        if (pointsPerLevel < 0) {
            problems.add("attributes.points-per-level 不可為負數");
        }
        Map<DerivedStat, Formulas.Derived> derived = new EnumMap<>(DerivedStat.class);
        ConfigurationSection d = cfg.getConfigurationSection("attributes.derived");
        if (d == null) {
            problems.add("缺少 attributes.derived 區段");
        } else {
            for (String key : d.getKeys(false)) {
                Optional<DerivedStat> stat = DerivedStat.find(key);
                if (stat.isEmpty()) {
                    problems.add("attributes.derived 中未知的衍生數值：" + key);
                    continue;
                }
                ConfigurationSection s = d.getConfigurationSection(key);
                if (s == null) {
                    problems.add("衍生數值 " + key + " 設定不是區段");
                    continue;
                }
                Map<PrimaryAttribute, Double> coef = new EnumMap<>(PrimaryAttribute.class);
                ConfigurationSection c = s.getConfigurationSection("coef");
                if (c != null) {
                    for (String k : c.getKeys(false)) {
                        PrimaryAttribute attr = PrimaryAttribute.find(k).orElse(null);
                        if (attr == null) {
                            problems.add("衍生數值 " + key + " 的係數含未知基礎屬性：" + k);
                        } else {
                            coef.put(attr, c.getDouble(k));
                        }
                    }
                }
                try {
                    derived.put(stat.get(), new Formulas.Derived(stat.get(),
                            s.getDouble("base", 0.0), coef,
                            s.getDouble("min", -Double.MAX_VALUE), s.getDouble("max", Double.MAX_VALUE)));
                } catch (IllegalArgumentException ex) {
                    problems.add(ex.getMessage());
                }
            }
        }

        ConfigurationSection cb = cfg.getConfigurationSection("combat");
        Formulas.CombatRules rules = null;
        if (cb == null) {
            problems.add("缺少 combat 區段");
        } else {
            try {
                rules = new Formulas.CombatRules(
                        cb.getDouble("min-hit-chance", 0.05),
                        cb.getDouble("max-hit-chance", 0.95),
                        cb.getDouble("mob-accuracy", 40),
                        cb.getDouble("mob-evasion", 0),
                        cb.getDouble("mob-crit-rate", 0.05),
                        cb.getDouble("mob-crit-damage", 1.5),
                        cb.getDouble("aggro-per-damage", 1.0),
                        cb.getDouble("max-evade-chance", Formulas.CombatRules.DEFAULT_MAX_EVADE_CHANCE));
            } catch (IllegalArgumentException ex) {
                problems.add(ex.getMessage());
            }
        }

        if (rules == null || d == null) {
            return null;
        }
        try {
            return new Formulas(derived, pointsPerLevel, rules);
        } catch (IllegalArgumentException ex) {
            problems.add(ex.getMessage());
            return null;
        }
    }

    private static List<RpgClass> loadClasses(FileConfiguration cfg, int levelCap, List<String> problems) {
        List<RpgClass> out = new ArrayList<>();
        ConfigurationSection root = cfg.getConfigurationSection("classes");
        if (root == null) {
            problems.add("缺少 classes 區段");
            return out;
        }
        // 進階職業沒寫 base、growth、resource 時沿用來源職業，所以先讀完所有區段再建立
        Map<String, ConfigurationSection> sections = new java.util.LinkedHashMap<>();
        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) {
                problems.add("職業 " + id + " 設定不是區段");
                continue;
            }
            sections.put(id, s);
        }
        for (Map.Entry<String, ConfigurationSection> e : sections.entrySet()) {
            String id = e.getKey();
            ConfigurationSection s = e.getValue();
            try {
                String parent = s.getString("parent");
                parent = parent == null || parent.isBlank() ? null : parent;
                ConfigurationSection inherit = parent == null ? null : sections.get(parent);
                ConfigurationSection baseSec = s.getConfigurationSection("base") != null || inherit == null
                        ? s.getConfigurationSection("base") : inherit.getConfigurationSection("base");
                ConfigurationSection growthSec = s.getConfigurationSection("growth") != null || inherit == null
                        ? s.getConfigurationSection("growth") : inherit.getConfigurationSection("growth");
                String resRaw = s.getString("resource", inherit == null ? "rage" : inherit.getString("resource", "rage"));
                dev.foila.rpg.core.ResourceKind res = dev.foila.rpg.core.ResourceKind.find(resRaw).orElse(null);
                if (res == null) {
                    problems.add("職業 " + id + " 的 resource 必須是 rage、energy 或 mana");
                    res = dev.foila.rpg.core.ResourceKind.RAGE;
                }
                out.add(new RpgClass(
                        id,
                        s.getString("name", id),
                        s.getString("description", ""),
                        s.getBoolean("default", false),
                        parent,
                        Math.min(s.getInt("max-level", levelCap), levelCap),
                        attributeMap(baseSec, id + ".base", problems),
                        attributeMap(growthSec, id + ".growth", problems),
                        res,
                        parent == null ? 1 : s.getInt("advance-level", 30)));
            } catch (IllegalArgumentException ex) {
                problems.add(ex.getMessage());
            }
        }
        return out;
    }

    private static Map<PrimaryAttribute, Double> attributeMap(ConfigurationSection s, String where, List<String> problems) {
        Map<PrimaryAttribute, Double> map = new EnumMap<>(PrimaryAttribute.class);
        if (s == null) {
            return map;
        }
        for (String k : s.getKeys(false)) {
            PrimaryAttribute attr = PrimaryAttribute.find(k).orElse(null);
            if (attr == null) {
                problems.add(where + " 含未知基礎屬性：" + k);
            } else {
                map.put(attr, s.getDouble(k));
            }
        }
        return map;
    }

    private static BossSettings loadBoss(FileConfiguration cfg, List<String> problems) {
        ConfigurationSection b = cfg.getConfigurationSection("boss");
        if (b == null) {
            problems.add("缺少 boss 區段");
            return null;
        }
        double threshold = b.getDouble("enrage-threshold", 0.3);
        if (threshold <= 0 || threshold >= 1) {
            problems.add("boss.enrage-threshold 必須介於 0 與 1 之間");
        }
        double maxHealth = b.getDouble("max-health", 400);
        if (maxHealth <= 0) {
            problems.add("boss.max-health 必須 > 0");
        }
        ConfigurationSection sp = b.getConfigurationSection("spawn");
        return new BossSettings(
                b.getBoolean("enabled", true),
                b.getString("name", "Boss"),
                b.getString("entity", "RAVAGER").toUpperCase(Locale.ROOT),
                maxHealth,
                b.getDouble("attack-damage", 12),
                threshold,
                b.getDouble("enrage-damage-multiplier", 1.5),
                b.getLong("reward-xp", 500),
                sp == null ? "world" : sp.getString("world", "world"),
                sp == null ? 0 : sp.getDouble("x", 0),
                sp == null ? 70 : sp.getDouble("y", 70),
                sp == null ? 0 : sp.getDouble("z", 0));
    }

    /** 從 skills.yml 讀取技能樹，並以職業 id 集合驗證（沒有進階職業的舊呼叫端）。 */
    public static SkillTree loadSkills(FileConfiguration skillsCfg, Set<String> classIds) {
        return loadSkills(skillsCfg, classIds, Map.of());
    }

    /**
     * 從 skills.yml 讀取技能樹。
     *
     * @param parents 職業 → 來源職業（進階職業的技能前置可以是來源職業的技能）
     */
    public static SkillTree loadSkills(FileConfiguration skillsCfg, Set<String> classIds, Map<String, String> parents) {
        List<SkillTree.Skill> skills = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        ConfigurationSection root = skillsCfg.getConfigurationSection("skills");
        if (root == null) {
            throw new IllegalArgumentException("skills.yml 缺少 skills 區段");
        }
        Map<Integer, Integer> tierPoints = new java.util.TreeMap<>();
        ConfigurationSection tp = skillsCfg.getConfigurationSection("tier-points");
        if (tp == null) {
            tierPoints.putAll(SkillTree.DEFAULT_TIER_POINTS);
        } else {
            for (String k : tp.getKeys(false)) {
                try {
                    int tier = Integer.parseInt(k.trim());
                    int pts = tp.getInt(k);
                    if (tier < 1 || pts < 0) {
                        throw new NumberFormatException();
                    }
                    tierPoints.put(tier, pts);
                } catch (NumberFormatException ex) {
                    problems.add("tier-points 的 " + k + " 必須是「層級（1 起）: 點數（0 以上）」");
                }
            }
        }
        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) {
                problems.add("技能 " + id + " 設定不是區段");
                continue;
            }
            List<StatModifier> mods = new ArrayList<>();
            for (Map<?, ?> raw : s.getMapList("modifiers")) {
                try {
                    String stat = String.valueOf(raw.get("stat"));
                    String op = String.valueOf(raw.get("op"));
                    double amount = Double.parseDouble(String.valueOf(raw.get("amount")));
                    mods.add(new StatModifier(stat, StatModifier.Operation.parse(op), amount));
                } catch (RuntimeException ex) {
                    problems.add("技能 " + id + " 的屬性修飾錯誤：" + ex.getMessage());
                }
            }
            try {
                SkillTree.Type type = SkillTree.Type.parse(s.getString("type"));
                dev.foila.rpg.core.ActiveSkill active = null;
                if (type.castable()) {
                    List<dev.foila.rpg.core.SkillEffect> effects = dev.foila.rpg.core.SkillEffects.parseList(
                            s.getList("effects"), "技能 " + id, problems, false);
                    if (effects.isEmpty()) {
                        problems.add("技能 " + id + " 是主動技能，但沒有可用的 effects");
                        continue;
                    }
                    active = new dev.foila.rpg.core.ActiveSkill(s.getDouble("resource-cost", 0),
                            s.getDouble("cooldown", 0), effects, new java.util.HashSet<>(s.getStringList("tags")));
                }
                skills.add(new SkillTree.Skill(
                        id,
                        s.getString("class", ""),
                        s.getString("name", id),
                        s.getInt("cost", 1),
                        s.getStringList("requires"),
                        mods,
                        s.getString("branch", "core"),
                        s.getInt("tier", 1),
                        type,
                        s.getInt("level", 1),
                        active,
                        s.getString("description", "")));
            } catch (IllegalArgumentException ex) {
                problems.add(ex.getMessage());
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", problems));
        }
        try {
            int maxUlt = skillsCfg.getInt("max-ultimates", Integer.MAX_VALUE);
            return new SkillTree(skills, classIds, parents, tierPoints, maxUlt);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(ex.getMessage(), ex);
        }
    }
}
