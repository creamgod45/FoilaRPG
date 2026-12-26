package dev.foila.rpg;

import dev.foila.rpg.bag.BagAuditLog;
import dev.foila.rpg.bag.BagCommand;
import dev.foila.rpg.bag.BagConfig;
import dev.foila.rpg.bag.BagItems;
import dev.foila.rpg.bag.BagListener;
import dev.foila.rpg.bag.BagRepository;
import dev.foila.rpg.bag.BagService;
import dev.foila.rpg.bag.BagSettings;
import dev.foila.rpg.boss.BossService;
import dev.foila.rpg.client.GameModeSwitcher;
import dev.foila.rpg.client.GameModeSwitcherSettings;
import dev.foila.rpg.command.FoilaCommand;
import dev.foila.rpg.command.DbCommand;
import dev.foila.rpg.config.migration.ConfigFileMigrator;
import dev.foila.rpg.config.migration.ConfigFileSpec;
import dev.foila.rpg.migration.FileMigrationLog;
import dev.foila.rpg.storage.migration.DbBackupStore;
import dev.foila.rpg.storage.migration.Migration;
import dev.foila.rpg.storage.migration.SchemaMigrator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.command.EcoCommand;
import dev.foila.rpg.command.WorldGroupsCommand;
import dev.foila.rpg.world.WorldGroupsConfig;
import dev.foila.rpg.world.WorldGroupsRef;
import dev.foila.rpg.command.PayCommand;
import dev.foila.rpg.economy.CurrencyDef;
import dev.foila.rpg.economy.EconomyBridge;
import dev.foila.rpg.economy.WorldGroupCurrencyResolver;
import dev.foila.rpg.economy.cmi.CmiSource;
import dev.foila.rpg.economy.EconomyRepository;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.VaultEconomyProvider;
import dev.foila.rpg.inventory.WorldInventoryConfig;
import dev.foila.rpg.inventory.WorldInventoryListener;
import dev.foila.rpg.inventory.WorldInventoryRepository;
import dev.foila.rpg.inventory.WorldInventoryService;
import dev.foila.rpg.inventory.WorldInventorySettings;
import dev.foila.rpg.listener.CombatListener;
import dev.foila.rpg.listener.EliteMobsDamageBridge;
import dev.foila.rpg.listener.MythicMobsDamageBridge;
import dev.foila.rpg.listener.PlayerListener;
import dev.foila.rpg.service.AttributeApplier;
import dev.foila.rpg.service.ProfileService;
import dev.foila.rpg.storage.Database;
import dev.foila.rpg.storage.ProfileRepository;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 荒野冒險核心 RPG 外掛（Folia 26.3）。
 *
 * <p>啟動流程：設定檔版本遷移（config.yml、skills.yml）→ 讀取並驗證設定與技能樹 → 建立資料庫連線池 →
 * 資料庫版本處理 → 啟用服務，或進入維護模式。任何設定錯誤都會停用插件，不會以錯誤數值上線。
 *
 * <h2>資料庫版本處理（database.migration）</h2>
 * <ul>
 *   <li>{@code maintenance: true}：不遷移、不啟用服務，直接進入維護模式（供回退等作業）。</li>
 *   <li>{@code mode: auto}：升級到最新版本（先備份）並驗證結構；任何失敗都停用插件。</li>
 *   <li>{@code mode: manual}（預設）：只做檢查。已是最新版且結構驗證通過才啟用服務；有待執行的步驟、
 *       版本表檢查不通過或結構驗證失敗時進入維護模式，由 /foiladb 處理。</li>
 * </ul>
 * 維護模式下 RPG 與經濟功能（監聽器、/foila、EconomyBridge、Vault 提供者、自動存檔）全部停用，
 * 只有 /foiladb 可用；手動升級到最新版並通過結構驗證後自動啟用服務，不需重啟。
 *
 * <p>紀錄與備份都在插件資料夾內：logs/migration.log、logs/config-migration.log、backups/db/、backups/config/。
 */
public final class FoilaRPG extends JavaPlugin {

    private Database database;
    private ProfileService profiles;
    private BossService boss;
    private Settings settings;
    private EconomyService economy;
    private ScheduledExecutorService economyRetry;
    private RpgClass.Registry classes;
    private SkillTree skills;
    private WorldInventorySettings worldInventorySettings = WorldInventorySettings.DISABLED;
    private WorldGroupsRef worldGroups;
    private dev.foila.rpg.world.WorldModes worldModes;
    private WorldInventoryService worldInventories;
    private BagSettings bagSettings = BagSettings.DISABLED;
    private BagService bags;
    private final AtomicBoolean servicesStarted = new AtomicBoolean();
    private dev.foila.rpg.config.SkillSystemSettings skillSettings = dev.foila.rpg.config.SkillSystemSettings.DEFAULTS;
    private dev.foila.rpg.config.ClassAdvanceSettings classAdvanceSettings = dev.foila.rpg.config.ClassAdvanceSettings.DEFAULTS;
    private dev.foila.rpg.skill.SkillService skillService;
    private dev.foila.rpg.gear.GearSettings gearSettings;
    private dev.foila.rpg.guild.GuildSettings guildSettings;
    private dev.foila.rpg.resourcepack.ResourcePackService resourcePacks;
    private dev.foila.rpg.config.ClassResetSettings classResetSettings = dev.foila.rpg.config.ClassResetSettings.DEFAULTS;
    private dev.foila.rpg.config.SkillModeSettings skillModeSettings = dev.foila.rpg.config.SkillModeSettings.DEFAULTS;
    private dev.foila.rpg.notify.NotifyConfig notifyConfig = new dev.foila.rpg.notify.NotifyConfig(
            java.util.EnumSet.noneOf(dev.foila.rpg.notify.NotifyType.class),
            dev.foila.rpg.notify.NotifyConfig.DEFAULT_MAX_MULTIPLIER);
    private dev.foila.rpg.notify.ProgressNotifier progressNotifier;
    private dev.foila.rpg.notify.NotifyCommands notifyCommands;
    private dev.foila.rpg.xp.XpService xpService;
    private dev.foila.rpg.config.SkillIconSettings skillIcons = dev.foila.rpg.config.SkillIconSettings.DEFAULTS;
    private dev.foila.rpg.skill.mode.SkillModeInventory skillModeInventory;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResourceIfMissing("skills.yml");
        saveResourceIfMissing("equipment.yml");
        saveResourceIfMissing("guild.yml");
        saveResourceIfMissing("skill-icons.yml");
        saveResourceIfMissing(dev.foila.rpg.resourcepack.ResourcePackService.FILE);
        saveResourceIfMissing(dev.foila.rpg.vfx.VfxService.FILE);
        Path data = getDataFolder().toPath();
        Path logs = data.resolve("logs");

        try {
            new ConfigFileMigrator(data, new FileMigrationLog(logs.resolve("config-migration.log"), getLogger()))
                    .migrateAll(ConfigFileSpec.all(), "自動（啟動）");
            reloadConfig();

            settings = Settings.load(getConfig(), System.getenv());
            Set<String> currencyIds = settings.economy().currencies().stream().map(CurrencyDef::id)
                    .collect(Collectors.toSet());
            worldGroups = WorldGroupsRef.of(WorldGroupsConfig.load(getConfig(), currencyIds));
            worldInventorySettings = WorldInventoryConfig.load(getConfig(), worldGroups);
            WorldGroupsCommand groupsCmd = new WorldGroupsCommand(this, worldGroups, currencyIds, getLogger());
            getCommand("foilagroups").setExecutor(groupsCmd);
            getCommand("foilagroups").setTabCompleter(groupsCmd);
            getServer().getPluginManager().registerEvents(groupsCmd, this);
            // 世界模式（RPG 世界／末日城市）：跟著背包群組走；不依賴資料庫，啟用時就註冊給其他插件查詢
            worldModes = new dev.foila.rpg.world.WorldModes(this, worldGroups,
                    dev.foila.rpg.world.WorldModeConfig.load(getConfig(), worldGroups.get().inventoryGroups()), getLogger());
            groupsCmd.setWorldModes(worldModes);
            getServer().getPluginManager().registerEvents(worldModes, this);
            getServer().getPluginManager().registerEvents(
                    new dev.foila.rpg.world.MenuKeyListener(this, worldModes, getLogger()), this);
            getServer().getServicesManager().register(dev.foila.rpg.api.WorldModeService.class, worldModes, this,
                    ServicePriority.Normal);
            for (Player online : Bukkit.getOnlinePlayers()) {
                worldModes.track(online);
            }
            // Folia 的跨世界傳送、死亡重生不一定觸發換世界事件：每隔幾秒用玩家實際所在的世界補比對
            worldModes.startResync(dev.foila.rpg.world.WorldModes.RESYNC_SECONDS);
            groupsCmd.logLoadedWorlds();
            logWorldModes();
            bagSettings = BagConfig.load(getConfig(), BagConfig::isRealItem);
            GameModeSwitcherSettings switcherSettings = GameModeSwitcherSettings.load(getConfig());
            classes = new RpgClass.Registry(settings.classes());
            Set<String> classIds = classes.all().stream().map(RpgClass::id).collect(Collectors.toSet());
            java.util.Map<String, String> parents = new java.util.HashMap<>();
            classes.all().stream().filter(RpgClass::advanced).forEach(c -> parents.put(c.id(), c.parentClass()));
            skills = Settings.loadSkills(
                    YamlConfiguration.loadConfiguration(new File(getDataFolder(), "skills.yml")), classIds, parents);
            List<String> skillProblems = new ArrayList<>(dev.foila.rpg.skill.SkillExecutor.validate(skills));
            skillSettings = dev.foila.rpg.config.SkillSystemSettings.load(getConfig(), currencyIds, skillProblems);
            classAdvanceSettings = dev.foila.rpg.config.ClassAdvanceSettings.load(getConfig(), currencyIds, classIds,
                    m -> org.bukkit.Material.matchMaterial(m) != null, skillProblems);
            gearSettings = dev.foila.rpg.gear.GearSettings.load(
                    YamlConfiguration.loadConfiguration(new File(getDataFolder(), "equipment.yml")), currencyIds,
                    m -> org.bukkit.Material.matchMaterial(m) != null, skillProblems);
            guildSettings = dev.foila.rpg.guild.GuildSettings.load(
                    YamlConfiguration.loadConfiguration(new File(getDataFolder(), "guild.yml")), currencyIds, skillProblems);
            classResetSettings = dev.foila.rpg.config.ClassResetSettings.load(getConfig(), currencyIds, skillProblems);
            skillModeSettings = dev.foila.rpg.config.SkillModeSettings.load(getConfig(), skillProblems);
            notifyConfig = dev.foila.rpg.notify.NotifyConfig.load(getConfig(), skillProblems);
            List<String> iconWarnings = new ArrayList<>();
            skillIcons = dev.foila.rpg.config.SkillIconSettings.load(
                    YamlConfiguration.loadConfiguration(new File(getDataFolder(), "skill-icons.yml")),
                    skills.all().stream().map(SkillTree.Skill::id).collect(Collectors.toSet()),
                    m -> { org.bukkit.Material mat = org.bukkit.Material.matchMaterial(m); return mat != null && mat.isItem(); },
                    skillProblems, iconWarnings);
            if (!iconWarnings.isEmpty()) {
                getLogger().warning("skill-icons.yml：" + iconWarnings.size() + " 個提醒，例如：" + iconWarnings.get(0));
            }
            if (!skillProblems.isEmpty()) {
                throw new IllegalArgumentException(String.join("；", skillProblems));
            }

            // F3+F4 切換器權限不碰資料庫，維護模式下也照常運作（管理員處理問題時用得到）
            GameModeSwitcher.start(this, switcherSettings, getLogger());
            // 材質包推送也不碰資料庫；設定錯誤只停用推送，不影響其他功能
            startResourcePacks();

            database = new Database(settings.db());
            SchemaMigrator migrator = database.migrator();
            migrator.setLog(new FileMigrationLog(logs.resolve("migration.log"), getLogger()));
            migrator.setBackupStore(new DbBackupStore(data.resolve("backups").resolve("db")));

            DbCommand dbCmd = new DbCommand(database, getLogger(), servicesStarted::get, this::requestStartServices);
            getCommand("foiladb").setExecutor(dbCmd);
            getCommand("foiladb").setTabCompleter(dbCmd);
            getCommand("foila").setExecutor((sender, cmd, label, args) -> {
                sender.sendMessage(Component.text("FoilaRPG 維護模式中（資料庫需要遷移或正在維護），請聯絡管理員。",
                        NamedTextColor.RED));
                return true;
            });
            getCommand("foilabag").setExecutor((sender, cmd, label, args) -> {
                sender.sendMessage(Component.text("提袋功能未啟用，或 FoilaRPG 在維護模式中。", NamedTextColor.RED));
                return true;
            });
            for (String name : List.of("foilagear", "foilaguild")) {
                getCommand(name).setExecutor((sender, cmd, label, args) -> {
                    sender.sendMessage(Component.text("FoilaRPG 維護模式中，請稍後再試。", NamedTextColor.RED));
                    return true;
                });
            }
            for (String name : List.of("foilapay", "foilamoney")) {
                getCommand(name).setExecutor((sender, cmd, label, args) -> {
                    sender.sendMessage(Component.text("經濟功能在維護中，請稍後再試。", NamedTextColor.RED));
                    return true;
                });
            }
            EcoCommand ecoCmd = new EcoCommand(database, () -> economy, settings.economy(),
                    new CmiSource(settings.economy().cmiImport(), getServer().getWorldContainer().toPath().toAbsolutePath(),
                            System.getenv()),
                    data.resolve("backups").resolve("economy"), getLogger());
            getCommand("foilaeco").setExecutor(ecoCmd);
            getCommand("foilaeco").setTabCompleter(ecoCmd);
            getServer().getPluginManager().registerEvents(ecoCmd, this);

            Settings.MigrationSettings mig = settings.migration();
            if (mig.maintenance()) {
                enterMaintenance(List.of("config.yml 的 database.migration.maintenance 為 true"));
                return;
            }
            if (mig.mode() == Settings.MigrationMode.AUTO) {
                database.open();
                startServices();
                return;
            }
            SchemaMigrator.StartupCheck check = database.run(conn -> migrator.startupCheck(conn, "手動模式（啟動檢查）"))
                    .get(30, TimeUnit.SECONDS);
            if (check.ready()) {
                startServices();
                return;
            }
            List<String> reasons = new ArrayList<>();
            SchemaMigrator.Status s = check.status();
            s.problems().forEach(p -> reasons.add("版本表檢查不通過：" + p));
            if (s.problems().isEmpty() && !s.pending().isEmpty()) {
                reasons.add("資料庫 v" + s.current() + "，有 " + s.pending().size() + " 個待執行的步驟："
                        + String.join("、", s.pending().stream().map(Migration::toString).toList()));
            }
            if (check.verifyProblems() != null) {
                check.verifyProblems().forEach(p -> reasons.add("結構驗證失敗：" + p));
            }
            enterMaintenance(reasons);
        } catch (Exception ex) {
            Throwable cause = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
            getLogger().severe("FoilaRPG 啟動失敗，插件已停用：" + cause.getMessage());
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    /** 技能特效（vfx.yml）。讀取失敗只停用特效，技能照常運作。 */
    private void startVfx(dev.foila.rpg.skill.SkillExecutor executor) {
        try {
            dev.foila.rpg.vfx.VfxService vfx = new dev.foila.rpg.vfx.VfxService(this, getLogger());
            vfx.reload();
            executor.setVfx(vfx);
            dev.foila.rpg.vfx.VfxCommand vfxCmd = new dev.foila.rpg.vfx.VfxCommand(vfx,
                    id -> profiles.skills().find(id),
                    () -> profiles.skills().all().stream().filter(s -> s.active() != null)
                            .map(dev.foila.rpg.core.SkillTree.Skill::id).sorted().toList());
            getCommand("foilavfx").setExecutor(vfxCmd);
            getCommand("foilavfx").setTabCompleter(vfxCmd);
            getServer().getPluginManager().registerEvents(vfxCmd, this);
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.getScheduler().run(this, t -> vfx.onJoin(p), null);
            }
        } catch (RuntimeException ex) {
            getLogger().log(java.util.logging.Level.SEVERE, "技能特效啟動失敗（技能照常運作，只是沒有特效）", ex);
        }
    }

    /** 材質包推送（resourcepack.yml，預設關閉）。見 {@link dev.foila.rpg.resourcepack.ResourcePackService}。 */
    private void startResourcePacks() {
        try {
            resourcePacks = dev.foila.rpg.resourcepack.ResourcePackService.start(this, getLogger());
            dev.foila.rpg.resourcepack.PackCommand packCmd = new dev.foila.rpg.resourcepack.PackCommand(resourcePacks);
            getCommand("foilapack").setExecutor(packCmd);
            getCommand("foilapack").setTabCompleter(packCmd);
        } catch (RuntimeException ex) {
            getLogger().log(java.util.logging.Level.SEVERE, "材質包推送啟動失敗（其他功能不受影響）", ex);
        }
    }

    private void enterMaintenance(List<String> reasons) {
        getLogger().severe("FoilaRPG 進入維護模式：RPG 與經濟功能停用，只有 /foiladb 可用。原因：");
        reasons.forEach(r -> getLogger().severe("  - " + r));
        getLogger().severe("請用 /foiladb status 查看、/foiladb migrate --dry-run 預覽、/foiladb migrate 執行；"
                + "紀錄見 " + getDataFolder().toPath().resolve("logs").resolve("migration.log"));
    }

    /** 由 /foiladb 在升到最新版並通過結構驗證後呼叫（任何執行緒）。maintenance 設定為 true 時不啟用。 */
    private void requestStartServices() {
        if (settings.migration().maintenance()) {
            getLogger().info("資料庫已是最新版本，但 database.migration.maintenance 為 true，維持維護模式（改回 false 後重啟）");
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            try {
                startServices();
            } catch (RuntimeException ex) {
                getLogger().log(java.util.logging.Level.SEVERE, "啟用 RPG 與經濟服務失敗", ex);
            }
        });
    }

    /** 建立服務與監聽器。只會執行一次；在啟動時或全域區域執行緒上呼叫。 */
    private void startServices() {
        if (!servicesStarted.compareAndSet(false, true)) {
            return;
        }
        economyRetry = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "FoilaRPG-Economy-Retry");
            t.setDaemon(true);
            return t;
        });
        Settings.EconomySettings ecoSettings = settings.economy();
        WorldGroupCurrencyResolver currencyResolver = new WorldGroupCurrencyResolver(w -> worldGroups.get().walletOf(w),
                ecoSettings.currencies().stream().map(CurrencyDef::id).collect(Collectors.toSet()),
                ecoSettings.defaultCurrency(),
                id -> java.util.Optional.ofNullable(Bukkit.getPlayer(id)).map(p -> p.getWorld().getName()),
                id -> {
                    // 離線玩家：存檔裡的最後位置（Paper API；世界已卸載時當作沒有）
                    org.bukkit.Location loc = Bukkit.getOfflinePlayer(id).getLocation();
                    return loc == null || !loc.isWorldLoaded() ? java.util.Optional.empty()
                            : java.util.Optional.of(loc.getWorld().getName());
                });
        economy = new EconomyService(new EconomyRepository(database), economyRetry,
                EconomyService.DEFAULT_RETRY_MS, ecoSettings.currencies(), currencyResolver, getLogger());
        logCurrencies(ecoSettings);
        getServer().getServicesManager().register(EconomyBridge.class, economy, this, ServicePriority.Normal);
        registerVaultEconomy();

        AttributeApplier applier = new AttributeApplier(this);
        profiles = new ProfileService(this, getLogger(), new ProfileRepository(database), settings, classes, skills, applier);
        startNotifyAndXp();
        profiles.setModeProfile(worldModes::profileOf);
        // 等級、經驗、屬性點、職業、技能依進度群組各存一份（RPG 世界與末日城市分開）；換世界時換上那一份
        profiles.setProgressionGroup(worldModes::progressionGroupOfPlayer);
        getServer().getServicesManager().register(dev.foila.rpg.api.ProgressionService.class,
                new dev.foila.rpg.service.ProgressionApi(profiles, getLogger()), this, ServicePriority.Normal);
        worldModes.setProgressionHandler(this::onProgressionSwitch);
        boss = new BossService(this, settings.boss(), profiles, applier);

        getServer().getPluginManager().registerEvents(
                new PlayerListener(profiles, economy, getLogger(), currencyResolver::remember), this);
        PayCommand pay = new PayCommand(this, economy, ecoSettings.payMinCents());
        for (String name : List.of("foilapay", "foilamoney")) {
            getCommand(name).setExecutor(pay);
            getCommand(name).setTabCompleter(pay);
        }
        // EliteMobs 傷害整合（方案 C）：有安裝 EliteMobs 時，玩家與精英怪之間的傷害改由橋接結算
        java.util.Optional<EliteMobsDamageBridge> eliteBridge =
                EliteMobsDamageBridge.register(this, profiles, settings.elitemobs(), getLogger());
        // MythicMobs 傷害整合：MythicMobs 算好基礎傷害，核心做最後結算
        java.util.Optional<MythicMobsDamageBridge> mythicBridge =
                MythicMobsDamageBridge.register(this, profiles, settings.mythicmobs(), getLogger());
        java.util.function.Predicate<org.bukkit.event.entity.EntityDamageByEntityEvent> handledElsewhere = e -> false;
        if (eliteBridge.isPresent()) {
            handledElsewhere = handledElsewhere.or(eliteBridge.get()::involvesElite);
        }
        if (mythicBridge.isPresent()) {
            handledElsewhere = handledElsewhere.or(mythicBridge.get()::involvesMythicMob);
        }
        CombatListener combat = new CombatListener(boss, profiles, settings, handledElsewhere);
        // 殺怪經驗：世界模式有自己的 kill-xp（城市）就用它，記到玩家目前所在世界的進度群組
        dev.foila.rpg.listener.KillXpResolver killXpResolver = new dev.foila.rpg.listener.KillXpResolver(this, getLogger());
        combat.setKillXp((killer, dead) -> worldModes.rules().killXp(worldModes.modeOfPlayer(killer.getUniqueId()))
                .map(t -> java.util.OptionalLong.of(killXpResolver.xp(t, dead))).orElse(java.util.OptionalLong.empty()));
        getServer().getPluginManager().registerEvents(combat, this);
        // 怪物打玩家的傷害倍率（城市預設 ×5）：在核心與 MythicMobs 結算之後套用，EliteMobs 精英怪不放大
        java.util.function.Predicate<org.bukkit.event.entity.EntityDamageByEntityEvent> eliteDamage =
                eliteBridge.<java.util.function.Predicate<org.bukkit.event.entity.EntityDamageByEntityEvent>>map(
                        b -> b::involvesElite).orElse(e -> false);
        getServer().getPluginManager().registerEvents(
                new dev.foila.rpg.listener.ModeMobDamageListener(worldModes::profileOf, eliteDamage), this);

        startWorldInventories();
        startBags();

        skillService = new dev.foila.rpg.skill.SkillService(this, profiles, skillSettings,
                w -> worldGroups.get().inventoryGroupOf(w), getLogger());
        dev.foila.rpg.skill.SkillExecutor skillExecutor =
                new dev.foila.rpg.skill.SkillExecutor(this, profiles, skillService, getLogger());
        skillService.setExecutor(skillExecutor);
        skillService.setSkillsEnabledInWorld(worldModes::skillsEnabled);
        worldModes.setSwitchHandler(this::onWorldModeSwitch);
        startVfx(skillExecutor);
        dev.foila.rpg.gear.EquipmentService equipment = new dev.foila.rpg.gear.EquipmentService(gearSettings,
                new dev.foila.rpg.gear.GearItems(this), profiles);
        profiles.setExtraModifiers(id -> {
            List<dev.foila.rpg.core.StatModifier> buffs = skillService.buffModifiers(id);
            List<dev.foila.rpg.core.StatModifier> gear = equipment.modifiers(id);
            dev.foila.rpg.accessory.AccessoryService acc = accessoryService;
            List<dev.foila.rpg.core.StatModifier> worn = acc == null ? List.of() : acc.modifiers(id);
            if (buffs.isEmpty() && worn.isEmpty()) {
                return gear;
            }
            List<dev.foila.rpg.core.StatModifier> all = new ArrayList<>(gear);
            all.addAll(buffs);
            all.addAll(worn);
            return all;
        });
        skillService.addTickHook(equipment::check);
        // 技能模式改版：背包存檔後清空、快捷欄 1～8 技能圖示、第 9 格固定；模式中照算進入時手上武器的屬性
        dev.foila.rpg.skill.mode.SkillModeItems modeItems = new dev.foila.rpg.skill.mode.SkillModeItems(this, skillIcons);
        skillModeInventory = new dev.foila.rpg.skill.mode.SkillModeInventory(
                new dev.foila.rpg.skill.mode.StashFiles(getDataFolder().toPath().resolve("skillmode")), modeItems,
                profiles, getLogger());
        skillModeInventory.setCooldownSource(skillService::cooldownLeft);
        skillService.setModeInventory(skillModeInventory);
        equipment.setMainHandOverride(skillModeInventory::weaponOf);
        getServer().getPluginManager().registerEvents(
                new dev.foila.rpg.skill.mode.SkillModeListener(this, skillService, skillModeInventory, skillModeSettings), this);
        for (Player p : Bukkit.getOnlinePlayers()) {
            final dev.foila.rpg.skill.mode.SkillModeInventory inv = skillModeInventory;
            p.getScheduler().run(this, t -> inv.recover(p, "插件啟用"), null);
        }
        getServer().getPluginManager().registerEvents(new dev.foila.rpg.gear.GearListener(this, equipment), this);
        dev.foila.rpg.gear.GearCommand gearCmd = new dev.foila.rpg.gear.GearCommand(this, equipment, economy, getLogger());
        getCommand("foilagear").setExecutor(gearCmd);
        getCommand("foilagear").setTabCompleter(gearCmd);
        startGuilds();
        profiles.setOnRecompute(skillService::onStatsChanged);
        // 補魔力、補血（給道具、zMenu、MythicMobs 用指令觸發）
        startRestore();
        getServer().getPluginManager().registerEvents(new dev.foila.rpg.skill.SkillListener(skillService), this);
        for (Player p : Bukkit.getOnlinePlayers()) {
            skillService.onJoin(p);
        }

        FoilaCommand cmd = new FoilaCommand(profiles, boss, settings.levelCap(), skillService, economy);
        dev.foila.editor.Editors editors = dev.foila.editor.Editors.install(this);
        dev.foila.rpg.skill.SkillTreeMenu skillMenu = new dev.foila.rpg.skill.SkillTreeMenu(editors, profiles);
        cmd.setMenu(skillMenu);
        dev.foila.rpg.menu.ClassAdvanceService advanceService =
                new dev.foila.rpg.menu.ClassAdvanceService(profiles, economy, classAdvanceSettings);
        dev.foila.rpg.menu.CharacterMenu characterMenu = new dev.foila.rpg.menu.CharacterMenu(editors, profiles,
                advanceService, p -> worldModes.modeOfPlayer(p.getUniqueId()).displayName());
        characterMenu.setSkillTree(skillMenu::open);
        characterMenu.setNotify(notifyCommands);
        cmd.setNotify(notifyCommands);
        skillMenu.setParent(characterMenu::hub);
        // 角色主選單左下角「返回主選單」＝玩家所在模式的 Shift+F 選單（world-modes.menu-key）
        characterMenu.setMainMenu(
                p -> mainMenuCommand(p).isPresent(),
                p -> mainMenuCommand(p).ifPresent(c -> dev.foila.rpg.world.MenuKeyListener.dispatch(this, getLogger(), p, c)));
        characterMenu.setSync(worldModes::sync);
        startAccessoriesAndMaterials(editors, characterMenu, equipment);
        cmd.setCharacterMenu(characterMenu, advanceService);
        startPlayerAdmin(cmd, characterMenu);
        cmd.setWorldModes(worldModes);
        getCommand("foila").setExecutor(cmd);
        getCommand("foila").setTabCompleter(cmd);

        long period = settings.autosaveSeconds() * 20L;
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, t -> profiles.saveAll(), period, period);

        // 重新載入（/reload）或維護模式結束時，線上玩家需要立即載入資料
        for (Player p : Bukkit.getOnlinePlayers()) {
            profiles.load(p.getUniqueId(), p.getName())
                    .thenAccept(loaded -> loaded.ifPresent(profile -> profiles.applyAttributes(p)))
                    .exceptionally(ex -> {
                        getLogger().log(java.util.logging.Level.SEVERE, "載入玩家 " + p.getName() + " 的資料失敗", ex);
                        return null;
                    });
            economy.load(p.getUniqueId());
        }
        getLogger().info("FoilaRPG 已啟用：" + classes.all().size() + " 個職業，" + skills.all().size() + " 個技能"
                + "（主動技能 " + (skillSettings.enabled() ? "開啟，可用群組 " + skillSettings.allowedGroups() : "關閉") + "）");
    }

    /** 通知開關（系統、個人）、升級與點數通知、職業經驗加成。 */
    private void startNotifyAndXp() {
        Path data = getDataFolder().toPath().resolve("data");
        dev.foila.rpg.notify.NotifyPrefs prefs = new dev.foila.rpg.notify.NotifyPrefs(
                data.resolve("notify-system.properties"), data.resolve("notify-players.properties"),
                notifyConfig.off(), getLogger());
        dev.foila.rpg.notify.Notifier notifier = new dev.foila.rpg.notify.Notifier(this, prefs);
        progressNotifier = new dev.foila.rpg.notify.ProgressNotifier(notifier);
        notifyCommands = new dev.foila.rpg.notify.NotifyCommands(prefs);
        profiles.setNotices(progressNotifier);
        xpService = new dev.foila.rpg.xp.XpService(this,
                new dev.foila.rpg.xp.XpBoosts(data.resolve("xp-boosts.properties"), getLogger()),
                () -> notifyConfig.maxXpMultiplier());
        xpService.setNotices(progressNotifier);
        xpService.start(profiles);
    }

    /** /foilamana（RPG 世界、職業資源是法力時）與 /foilahp（所有世界）。 */
    private void startRestore() {
        dev.foila.rpg.skill.SkillService ss = skillService;
        dev.foila.rpg.skill.RestoreService mana = new dev.foila.rpg.skill.RestoreService(this, "魔力",
                p -> ss.manaPool(p).<dev.foila.rpg.skill.RestoreService.Meter>map(pool -> new dev.foila.rpg.skill.RestoreService.Meter() {
                    @Override
                    public double current() {
                        return pool.current();
                    }

                    @Override
                    public double max() {
                        return pool.max();
                    }

                    @Override
                    public void gain(double amount) {
                        pool.gain(amount);
                    }
                }),
                " 現在不能補魔力（要在 RPG 世界、已選職業、職業資源是法力）");
        mana.setNotifier(progressNotifier == null ? null : progressNotifier.notifier());
        getServer().getPluginManager().registerEvents(mana, this);
        dev.foila.rpg.skill.RestoreCommand manaCmd = new dev.foila.rpg.skill.RestoreCommand(this, mana, "foilamana");
        getCommand("foilamana").setExecutor(manaCmd);
        getCommand("foilamana").setTabCompleter(manaCmd);

        dev.foila.rpg.skill.RestoreService hp = new dev.foila.rpg.skill.RestoreService(this, "生命",
                p -> {
                    if (p.isDead() || p.getHealth() <= 0 || p.getGameMode() == org.bukkit.GameMode.CREATIVE
                            || p.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
                        return java.util.Optional.empty();
                    }
                    org.bukkit.attribute.AttributeInstance attr = p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
                    if (attr == null) {
                        return java.util.Optional.empty();
                    }
                    return java.util.Optional.<dev.foila.rpg.skill.RestoreService.Meter>of(new dev.foila.rpg.skill.RestoreService.Meter() {
                        @Override
                        public double current() {
                            return p.getHealth();
                        }

                        @Override
                        public double max() {
                            return attr.getValue();
                        }

                        @Override
                        public void gain(double amount) {
                            if (amount > 0 && !p.isDead() && p.getHealth() > 0) {
                                p.setHealth(Math.min(attr.getValue(), p.getHealth() + amount));
                            }
                        }
                    });
                },
                " 現在不能補血（已死亡、創造或旁觀模式）");
        hp.setNotifier(progressNotifier == null ? null : progressNotifier.notifier());
        getServer().getPluginManager().registerEvents(hp, this);
        dev.foila.rpg.skill.RestoreCommand hpCmd = new dev.foila.rpg.skill.RestoreCommand(this, hp, "foilahp");
        getCommand("foilahp").setExecutor(hpCmd);
        getCommand("foilahp").setTabCompleter(hpCmd);
    }

    /** 玩家重設職業（/foila class reset）與管理員調整玩家資料（/foilaadmin）。 */
    /** 飾品欄與素材倉庫（accessories.yml、materials.yml、exchange.yml；資料表 v10）。設定有錯只記警告、略過那一項。 */
    private volatile dev.foila.rpg.accessory.AccessoryService accessoryService;

    private void startAccessoriesAndMaterials(dev.foila.editor.Editors editors,
                                              dev.foila.rpg.menu.CharacterMenu characterMenu,
                                              dev.foila.rpg.gear.EquipmentService equipment) {
        for (String f : List.of("accessories.yml", "materials.yml", "exchange.yml")) {
            replaceOutdatedDefault(f);
            saveResourceIfMissing(f);
        }
        java.util.function.Predicate<String> validItem = m -> {
            org.bukkit.Material mat = org.bukkit.Material.matchMaterial(m);
            return mat != null && mat.isItem() && !mat.isAir();
        };
        List<String> problems = new ArrayList<>();
        dev.foila.rpg.accessory.AccessorySettings accSettings = dev.foila.rpg.accessory.AccessorySettings.load(
                YamlConfiguration.loadConfiguration(new File(getDataFolder(), "accessories.yml")), validItem,
                e -> dev.foila.rpg.accessory.AccessoryService.potionType(e) != null, problems);
        dev.foila.rpg.material.MaterialSettings matSettings = dev.foila.rpg.material.MaterialSettings.load(
                YamlConfiguration.loadConfiguration(new File(getDataFolder(), "materials.yml")), validItem, problems);
        dev.foila.rpg.material.ExchangeSettings exSettings = dev.foila.rpg.material.ExchangeSettings.load(
                YamlConfiguration.loadConfiguration(new File(getDataFolder(), "exchange.yml")), validItem, problems);
        for (String pr : problems) {
            getLogger().warning("飾品／素材倉庫設定：" + pr);
        }
        java.util.function.Function<java.util.UUID, String> group = worldModes::progressionGroupOfPlayer;
        java.util.function.Function<java.util.UUID, Integer> level = id -> profiles.get(id).map(dev.foila.rpg.core.PlayerProfile::level).orElse(0);
        dev.foila.rpg.mythic.MythicItems mythic = new dev.foila.rpg.mythic.MythicItems(getLogger());

        // 飾品欄
        dev.foila.rpg.accessory.AccessoryItems accItems = new dev.foila.rpg.accessory.AccessoryItems(this, accSettings, mythic);
        dev.foila.rpg.accessory.AccessoryService acc = new dev.foila.rpg.accessory.AccessoryService(this, getLogger(),
                accItems, new dev.foila.rpg.accessory.AccessoryRepository(database), group, level);
        acc.setRefreshStats(profiles::refreshStats);
        accessoryService = acc;
        skillService.addTickHook(p -> {
            try {
                acc.tick(p);
            } catch (RuntimeException ex) {
                getLogger().warning("飾品每秒檢查失敗（" + p.getName() + "）：" + ex);
            }
        });
        dev.foila.rpg.accessory.AccessoryMenu accMenu = new dev.foila.rpg.accessory.AccessoryMenu(editors, acc);
        accMenu.setParent(characterMenu::hub);
        dev.foila.rpg.accessory.AccessoryCommand accCmd = new dev.foila.rpg.accessory.AccessoryCommand(this, acc, accMenu);
        getCommand("foilaacc").setExecutor(accCmd);
        getCommand("foilaacc").setTabCompleter(accCmd);

        // 素材倉庫與兌換
        dev.foila.rpg.material.MaterialRegistry registry = new dev.foila.rpg.material.MaterialRegistry(matSettings, mythic);
        dev.foila.rpg.material.MaterialService mats = new dev.foila.rpg.material.MaterialService(this, getLogger(),
                registry, new dev.foila.rpg.material.MaterialRepository(database), exSettings, group, level);
        mats.setResults((ref, amount) -> exchangeResult(ref, amount, registry, accItems, equipment));
        dev.foila.rpg.material.MaterialMenu matMenu = new dev.foila.rpg.material.MaterialMenu(editors, mats);
        matMenu.setParent(characterMenu::hub);
        dev.foila.rpg.material.MaterialCommand matCmd = new dev.foila.rpg.material.MaterialCommand(mats, matMenu);
        getCommand("foilamat").setExecutor(matCmd);
        getCommand("foilamat").setTabCompleter(matCmd);

        getServer().getPluginManager().registerEvents(
                new dev.foila.rpg.material.ForgetOnQuit(List.of(acc::forget, mats::forget)), this);

        // 角色主選單：飾品（2）、素材倉庫（6）、兌換（24）；開著時點背包的素材就收進倉庫
        characterMenu.setInventoryClick(matMenu::inventoryClick);
        characterMenu.addHubButton(new dev.foila.rpg.menu.CharacterMenu.HubButton(2, p -> acc.usable(p)
                ? dev.foila.editor.Icons.of(org.bukkit.Material.AMETHYST_SHARD, "飾品欄", dev.foila.editor.Theme.NAME,
                List.of("項鍊、耳環、戒指、手環、腰帶、護符", "屬性加成與藥水效果"))
                : dev.foila.editor.Icons.of(org.bukkit.Material.GRAY_DYE, "飾品欄", dev.foila.editor.Theme.TEXT,
                List.of(accSettings.enabled() ? "只在 RPG 世界能用" : "沒有啟用")), accMenu::open));
        characterMenu.addHubButton(new dev.foila.rpg.menu.CharacterMenu.HubButton(6, p -> mats.usable(p)
                ? dev.foila.editor.Icons.of(org.bukkit.Material.CHEST, "素材倉庫", dev.foila.editor.Theme.NAME,
                List.of("免費存放所有素材，只記數量", "這個選單開著時點背包裡的素材就收進去"))
                : dev.foila.editor.Icons.of(org.bukkit.Material.GRAY_DYE, "素材倉庫", dev.foila.editor.Theme.TEXT,
                List.of(matSettings.enabled() ? "只在 RPG 世界能用" : "沒有啟用")), matMenu::openStorage));
        if (exSettings.enabled()) {
            characterMenu.addHubButton(new dev.foila.rpg.menu.CharacterMenu.HubButton(24, p -> mats.usable(p)
                    ? dev.foila.editor.Icons.of(org.bukkit.Material.ANVIL, "素材兌換", dev.foila.editor.Theme.NAME,
                    List.of("用倉庫的素材換武器與道具"))
                    : dev.foila.editor.Icons.of(org.bukkit.Material.GRAY_DYE, "素材兌換", dev.foila.editor.Theme.TEXT,
                    List.of("只在 RPG 世界能用")), matMenu::openExchange));
        }
        getLogger().info("飾品欄：" + (accSettings.enabled() ? accSettings.slots().size() + " 格、"
                + accSettings.defs().size() + " 種飾品，群組 " + accSettings.groups() : "停用")
                + "；素材倉庫：" + (matSettings.enabled() ? matSettings.items().size() + " 種素材＋MythicMobs 自動，群組 "
                + matSettings.groups() : "停用") + "；兌換：" + exSettings.recipes().size() + " 項");
    }

    /** 兌換結果：MythicMobs、原版、FoilaRPG 裝備（稀有度沒寫就隨機）、飾品。在玩家的執行緒上呼叫。 */
    private java.util.Optional<List<org.bukkit.inventory.ItemStack>> exchangeResult(
            dev.foila.rpg.material.ItemRef ref, int amount, dev.foila.rpg.material.MaterialRegistry registry,
            dev.foila.rpg.accessory.AccessoryItems accItems, dev.foila.rpg.gear.EquipmentService equipment) {
        List<org.bukkit.inventory.ItemStack> out = new ArrayList<>();
        int n = Math.max(1, amount);
        switch (ref.kind()) {
            case MYTHIC, VANILLA -> {
                java.util.Optional<org.bukkit.inventory.ItemStack> sample = registry.create(ref.key(), 1);
                if (sample.isEmpty()) {
                    return java.util.Optional.empty();
                }
                int max = Math.max(1, sample.get().getMaxStackSize());
                for (int left = n; left > 0; left -= max) {
                    org.bukkit.inventory.ItemStack s = sample.get().clone();
                    s.setAmount(Math.min(max, left));
                    out.add(s);
                }
            }
            case GEAR -> {
                dev.foila.rpg.gear.GearSettings gs = gearSettings;
                if (gs == null || !gs.enabled()) {
                    return java.util.Optional.empty();
                }
                dev.foila.rpg.core.gear.GearRules rules = gs.rules();
                dev.foila.rpg.core.gear.GearTemplate t = rules.templates().get(ref.id());
                if (t == null) {
                    return java.util.Optional.empty();
                }
                java.util.concurrent.ThreadLocalRandom rnd = java.util.concurrent.ThreadLocalRandom.current();
                for (int i = 0; i < n; i++) {
                    dev.foila.rpg.core.gear.GearRarity r = ref.extra().isEmpty() ? rules.rollRarity(rnd)
                            : rules.rarity(ref.extra()).orElse(null);
                    if (r == null) {
                        return java.util.Optional.empty();
                    }
                    out.add(equipment.items().create(t, rules.generate(t, r, rnd), rules));
                }
            }
            case ACCESSORY -> {
                dev.foila.rpg.accessory.AccessorySettings.Def d = accItems.settings().defs().get(ref.id());
                if (d == null) {
                    return java.util.Optional.empty();
                }
                for (int i = 0; i < n; i++) {
                    java.util.Optional<org.bukkit.inventory.ItemStack> it = accItems.create(d);
                    if (it.isEmpty()) {
                        return java.util.Optional.empty();
                    }
                    out.add(it.get());
                }
            }
        }
        return out.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(out);
    }

    private void startPlayerAdmin(FoilaCommand cmd, dev.foila.rpg.menu.CharacterMenu characterMenu) {
        dev.foila.rpg.admin.ProfileAdmin admin = new dev.foila.rpg.admin.ProfileAdmin(
                new dev.foila.rpg.admin.ProfileAdmin.Context(skills, classes, profiles.curve(),
                        profiles.skillPointsPerLevel(), profiles.formulas().attributePointsPerLevel(), settings.levelCap()));
        Path data = getDataFolder().toPath();
        dev.foila.rpg.admin.PlayerAuditLog audit = new dev.foila.rpg.admin.PlayerAuditLog(
                data.resolve("logs").resolve("player-admin.log"), getLogger());
        dev.foila.rpg.admin.ClassResetCooldowns cooldowns = new dev.foila.rpg.admin.ClassResetCooldowns(
                data.resolve("data").resolve("class-reset.properties"), getLogger());
        dev.foila.rpg.admin.ClassResetService reset = new dev.foila.rpg.admin.ClassResetService(classResetSettings,
                profiles, economy, skillService, admin, cooldowns, audit,
                id -> profiles.activeGroup(id).orElse(dev.foila.rpg.storage.ProfileStore.DEFAULT_GROUP));
        cmd.setClassReset(reset);
        characterMenu.setClassReset(new dev.foila.rpg.menu.CharacterMenu.ClassReset() {
            @Override
            public java.util.Optional<String> blocker(Player p) {
                return reset.blocker(p);
            }

            @Override
            public String describe(Player p) {
                return reset.describe(p);
            }

            @Override
            public boolean resetNow(Player p) {
                return reset.resetNow(p);
            }
        });
        dev.foila.rpg.admin.AdminPlayerService service = new dev.foila.rpg.admin.AdminPlayerService(this, profiles,
                skillService, admin, audit, getLogger(), this::progressionGroups, this::classesInProgressionGroup);
        dev.foila.rpg.admin.AdminCommand adminCmd = new dev.foila.rpg.admin.AdminCommand(service, cooldowns,
                classResetSettings.refundAttributes());
        getCommand("foilaadmin").setExecutor(adminCmd);
        getCommand("foilaadmin").setTabCompleter(adminCmd);
        if (progressNotifier != null) {
            dev.foila.rpg.notify.ProgressNotifier pn = progressNotifier;
            service.setDefaultNotice((p, g, msg, before, after) -> pn.changed(p, g, before, after, msg));
        }
        adminCmd.setNotify(notifyCommands);
        if (xpService != null) {
            dev.foila.rpg.xp.XpCommand xpCmd = new dev.foila.rpg.xp.XpCommand(xpService, service, profiles);
            xpCmd.setNotices(progressNotifier);
            getCommand("foilaxp").setExecutor(xpCmd);
            getCommand("foilaxp").setTabCompleter(xpCmd);
        }
    }

    /** 玩家所在模式的選單指令（Shift+F 也是開這個）；關閉或沒設定時 empty。 */
    private java.util.Optional<dev.foila.rpg.world.MenuKey.Command> mainMenuCommand(Player p) {
        dev.foila.rpg.world.MenuKey key = worldModes.rules().menuKey();
        if (!key.enabled()) {
            return java.util.Optional.empty();
        }
        return key.commandFor(worldModes.modeOf(p.getWorld().getName()));
    }

    /** 所有進度群組（每個背包群組對應的進度群組，加上預設的 rpg）。 */
    private Set<String> progressionGroups() {
        Set<String> out = new java.util.TreeSet<>();
        out.add(dev.foila.rpg.storage.ProfileStore.DEFAULT_GROUP);
        dev.foila.rpg.world.WorldModeRules r = worldModes.rules();
        for (String g : worldGroups.get().inventoryGroups()) {
            out.add(r.progressionOfGroup(g));
        }
        return out;
    }

    /** 這個進度群組有沒有職業生效的世界（城市沒有：不能改職業與技能）。 */
    private boolean classesInProgressionGroup(String group) {
        dev.foila.rpg.world.WorldModeRules r = worldModes.rules();
        boolean any = false;
        for (String g : worldGroups.get().inventoryGroups()) {
            if (r.progressionOfGroup(g).equals(group)) {
                any = true;
                if (r.profile(r.modeOfGroup(g)).classes()) {
                    return true;
                }
            }
        }
        // 沒有任何背包群組對到這個進度群組（例如只有舊資料的 rpg）：當作 RPG 世界
        return !any && group.equals(dev.foila.rpg.storage.ProfileStore.DEFAULT_GROUP);
    }

    /** 把每種模式的規則與各背包群組的模式寫進 log。 */
    private void logWorldModes() {
        dev.foila.rpg.world.WorldModeRules r = worldModes.rules();
        for (dev.foila.rpg.api.WorldMode m : dev.foila.rpg.api.WorldMode.values()) {
            dev.foila.rpg.core.ModeProfile p = r.profile(m);
            getLogger().info("世界模式 " + m.id() + "（" + m.displayName() + "）：職業" + (p.classes() ? "開" : "關")
                    + "、技能" + (p.skills() ? "開" : "關") + "、生效屬性 " + p.attributes()
                    + (p.zeroDerived().isEmpty() ? "" : "、固定為 0：" + p.zeroDerived()));
        }
        for (String g : worldGroups.get().inventoryGroups()) {
            getLogger().info("背包群組 " + g + " → 模式 " + r.modeOfGroup(g).id() + "，等級與屬性的進度群組 "
                    + r.progressionOfGroup(g));
        }
        dev.foila.rpg.world.MenuKey key = r.menuKey();
        getLogger().info("Shift+F 玩家選單：" + (key.enabled() ? "開啟 " + key.commands() : "關閉"));
    }

    /**
     * 玩家換到另一個進度群組的世界（在玩家的執行緒上，模式切換處理之前）：換上那邊的等級、經驗、屬性點、職業與技能，
     * 離開技能模式（技能列可能不同），重算屬性並提示。
     */
    private void onProgressionSwitch(Player p, String recorded, String to) {
        if (profiles == null) {
            return;
        }
        // 以玩家生效的那份為準（紀錄可能落後）；已經是 to 就不動
        String from = profiles.activeGroup(p.getUniqueId()).orElse(recorded);
        if (!profiles.activate(p.getUniqueId(), to)) {
            return;
        }
        if (skillService != null) {
            skillService.leaveSkillWorld(p);
        }
        profiles.refreshStats(p);
        profiles.get(p.getUniqueId()).ifPresent(pp -> {
            dev.foila.rpg.core.PlayerProfile.Snapshot s = pp.snapshot();
            p.sendMessage(Component.text("換成這裡的等級與屬性：等級 " + s.level() + "，屬性點 " + s.attributePoints()
                    + "（" + from + " 的進度保留，回去時換回來）", NamedTextColor.GOLD));
        });
    }

    /** 玩家換到另一種模式的世界（在玩家的執行緒上）：不能用技能的模式先清掉技能狀態，再重算屬性並提示。 */
    private void onWorldModeSwitch(Player p, dev.foila.rpg.api.WorldMode from, dev.foila.rpg.api.WorldMode to) {
        dev.foila.rpg.core.ModeProfile profile = worldModes.profile(to);
        if (skillService != null && !profile.skills()) {
            skillService.leaveSkillWorld(p);
        }
        if (profiles != null) {
            profiles.refreshStats(p);
        }
        StringBuilder sb = new StringBuilder("進入" + to.displayName() + "：");
        if (!profile.classes() || !profile.skills()) {
            sb.append("職業與技能在這裡不生效，");
        } else {
            sb.append("職業與技能生效，");
        }
        sb.append("生效屬性 ");
        java.util.StringJoiner j = new java.util.StringJoiner("、");
        for (dev.foila.rpg.core.PrimaryAttribute a : profile.attributes()) {
            j.add(a.displayName());
        }
        sb.append(j);
        p.sendMessage(Component.text(sb.toString(), NamedTextColor.GOLD));
    }

    /** 公會基礎（guild.yml）。啟動時把全部公會載入記憶體；之後的變更走 GuildService 的單一寫入路徑。 */
    private void startGuilds() {
        if (!guildSettings.enabled()) {
            getCommand("foilaguild").setExecutor((sender, cmd, label, args) -> {
                sender.sendMessage(Component.text("公會功能未啟用（guild.yml 的 enabled）", NamedTextColor.RED));
                return true;
            });
            return;
        }
        dev.foila.rpg.guild.GuildService guilds = new dev.foila.rpg.guild.GuildService(
                new dev.foila.rpg.guild.GuildRepository(database), guildSettings, economy, getLogger(),
                (uuid, text) -> {
                    Player p = Bukkit.getPlayer(uuid);
                    if (p != null) {
                        p.getScheduler().run(this, t -> p.sendMessage(Component.text(text, NamedTextColor.AQUA)), null);
                    }
                });
        try {
            guilds.loadAll();
        } catch (Exception ex) {
            getLogger().log(java.util.logging.Level.SEVERE, "載入公會失敗，公會指令停用", ex);
            return;
        }
        dev.foila.rpg.guild.GuildCommand cmd = new dev.foila.rpg.guild.GuildCommand(this, guilds);
        getCommand("foilaguild").setExecutor(cmd);
        getCommand("foilaguild").setTabCompleter(cmd);
    }

    /** 依世界分割背包（world-inventories.enabled）。玩家存檔與資料庫的一致性見 {@link WorldInventoryService}。 */
    private void startWorldInventories() {
        if (!worldInventorySettings.enabled()) {
            getLogger().info("依世界分割背包未啟用（world-inventories.enabled: false）");
            return;
        }
        worldInventories = new WorldInventoryService(worldInventorySettings, new WorldInventoryRepository(database),
                getLogger(), System::currentTimeMillis);
        WorldInventoryListener listener = new WorldInventoryListener(this, worldInventories, getLogger());
        getServer().getPluginManager().registerEvents(listener, this);
        int every = worldInventorySettings.safetyCheckSeconds();
        if (every > 0) {
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, t -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    worldInventories.check(listener.wrap(p));
                }
            }, every * 20L, every * 20L);
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            worldInventories.onJoin(listener.wrap(p));
        }
        org.bukkit.plugin.Plugin wm = getServer().getPluginManager().getPlugin("WorldManager");
        if (wm != null && wm.getConfig().getBoolean("enable-linked-inventory", false)) {
            getLogger().severe("WorldManager 的 enable-linked-inventory 也是開啟的：兩邊會重複切換背包，"
                    + "請關閉其中一個（建議關閉 WorldManager 的）");
        }
        getLogger().info("依世界分割背包已啟用：預設群組 " + worldInventorySettings.defaultGroup()
                + "，分開項目 " + worldInventorySettings.separate());
    }

    /** 提袋（bags.enabled）。防複製與當機一致性見 {@link BagService}。 */
    private void startBags() {
        if (!bagSettings.enabled()) {
            getLogger().info("提袋未啟用（bags.enabled: false）");
            return;
        }
        BagRepository repo = new BagRepository(database);
        BagItems items = new BagItems(this);
        BagAuditLog audit = new BagAuditLog(getDataFolder().toPath().resolve("logs").resolve("bag-admin.log"),
                getLogger());
        bags = new BagService(bagSettings, worldInventorySettings, repo, getLogger(), System::currentTimeMillis, audit);
        BagListener listener = new BagListener(this, bags, items);
        getServer().getPluginManager().registerEvents(listener, this);
        BagCommand cmd = new BagCommand(this, bags, repo, items, getLogger(), audit, listener::wrap);
        getCommand("foilabag").setExecutor(cmd);
        getCommand("foilabag").setTabCompleter(cmd);
        for (Player p : Bukkit.getOnlinePlayers()) {
            bags.onJoin(listener.wrap(p));
        }
        getLogger().info("提袋已啟用：" + bagSettings.types().size() + " 種");
    }

    @Override
    public void onDisable() {
        if (xpService != null) {
            xpService.stop();
        }
        if (skillModeInventory != null) {
            // 在自己執行緒上的玩家先還原背包；其他人的背包檔留著，下次登入還原
            skillModeInventory.shutdown();
        }
        if (resourcePacks != null) {
            resourcePacks.shutdown();
        }
        if (bags != null) {
            // 開著的提袋：最新內容已記在玩家存檔（PDC），關服時原版會寫入；下次登入補寫資料庫並解鎖
            try {
                bags.drain().get(10, TimeUnit.SECONDS);
            } catch (Exception ex) {
                getLogger().warning("關閉時提袋仍有寫入未完成，內容在玩家存檔中，下次登入補寫：" + ex.getMessage());
            }
        }
        if (worldInventories != null) {
            try {
                // 待寫入副本都在玩家存檔裡；這裡只是盡量把排隊中的資料庫寫入做完
                worldInventories.drain().get(10, TimeUnit.SECONDS);
            } catch (Exception ex) {
                getLogger().warning("關閉時背包快照仍有寫入未完成，玩家下次登入時會補寫：" + ex.getMessage());
            }
        }
        if (profiles != null) {
            Bukkit.getGlobalRegionScheduler().cancelTasks(this);
            try {
                // 先為線上玩家排入存檔，再等待所有排隊中的讀寫（含已離線玩家尚未寫完的存檔）
                profiles.saveAll();
                profiles.flush().get(20, TimeUnit.SECONDS);
            } catch (Exception ex) {
                getLogger().log(java.util.logging.Level.SEVERE, "關閉時存檔失敗（仍在排隊的玩家數：" + profiles.pendingIo() + "）", ex);
            }
        }
        if (boss != null) {
            boss.shutdown();
        }
        if (skillService != null) {
            skillService.shutdown();
        }
        if (economy != null) {
            try {
                economy.flushAll().get(20, TimeUnit.SECONDS);
            } catch (Exception ex) {
                getLogger().severe("關閉時經濟交易未能全部寫入，請檢查資料庫：" + ex.getMessage());
            }
        }
        if (economyRetry != null) {
            economyRetry.shutdownNow();
        }
        if (database != null) {
            database.close();
        }
    }

    private void logCurrencies(Settings.EconomySettings e) {
        StringBuilder sb = new StringBuilder("經濟貨幣（依世界群組分開、不能互換）：");
        for (CurrencyDef c : e.currencies()) {
            sb.append(c.id()).append("=").append(c.singular()).append(c.id().equals(e.defaultCurrency()) ? "（預設）" : "").append("，");
        }
        getLogger().info(sb.substring(0, sb.length() - 1));
    }

    /**
     * 向 Vault 註冊經濟提供者。沒有安裝 Vault 或設定關閉時略過，
     * 不影響 {@link EconomyBridge} 的服務註冊。
     */
    private void registerVaultEconomy() {
        Settings.EconomySettings e = settings.economy();
        if (!e.registerVault()) {
            getLogger().info("已關閉 Vault 經濟註冊（economy.register-vault: false）");
            return;
        }
        if (getServer().getPluginManager().getPlugin("Vault") == null) {
            getLogger().info("未偵測到 Vault，不註冊 Vault 經濟提供者");
            return;
        }
        VaultEconomyProvider provider = new VaultEconomyProvider(economy, e.defaultCurrencyDef());
        getServer().getServicesManager().register(Economy.class, provider, this, e.vaultPriority());
        getLogger().info("已向 Vault 註冊經濟提供者，優先級 " + e.vaultPriority());
    }

    /**
     * 檔案的 config-version 比插件內建的舊（例如 build 79 放出的 materials.yml v1）：整份改名備份成
     * {@code <檔名>.v<舊版>-<時間>.bak}，再放出新的預設檔。用在內容整份由插件產生、還沒有逐版遷移的設定檔。
     */
    private void replaceOutdatedDefault(String name) {
        File f = new File(getDataFolder(), name);
        if (!f.exists()) {
            return;
        }
        try (java.io.InputStream in = getResource(name)) {
            if (in == null) {
                return;
            }
            int bundled = YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getInt("config-version", 1);
            int current = YamlConfiguration.loadConfiguration(f).getInt("config-version", 1);
            if (current >= bundled) {
                return;
            }
            String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            File bak = new File(getDataFolder(), name + ".v" + current + "-" + stamp + ".bak");
            java.nio.file.Files.move(f.toPath(), bak.toPath());
            saveResource(name, false);
            getLogger().warning(name + " v" + current + " 換成新的預設 v" + bundled + "，舊檔備份為 " + bak.getName()
                    + "（有自己改過的地方請從備份搬回來）");
        } catch (java.io.IOException | RuntimeException ex) {
            getLogger().warning(name + " 更新預設檔失敗，沿用舊檔：" + ex);
        }
    }

    private void saveResourceIfMissing(String name) {
        if (!new File(getDataFolder(), name).exists()) {
            saveResource(name, false);
        }
    }
}
