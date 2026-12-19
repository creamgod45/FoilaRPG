package dev.foila.rpg;

import dev.foila.rpg.boss.BossService;
import dev.foila.rpg.command.FoilaCommand;
import dev.foila.rpg.config.Settings;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.economy.EconomyBridge;
import dev.foila.rpg.economy.EconomyRepository;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.VaultEconomyProvider;
import dev.foila.rpg.listener.CombatListener;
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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 荒野冒險核心 RPG 外掛（Folia 26.3）。
 *
 * <p>啟動流程：設定版本遷移 → 讀取並驗證設定與技能樹 → 開啟資料庫 → 建立服務與監聽器。
 * 任何設定錯誤都會停用插件，不會以錯誤數值上線。
 */
public final class FoilaRPG extends JavaPlugin {

    private Database database;
    private ProfileService profiles;
    private BossService boss;
    private Settings settings;
    private EconomyService economy;
    private ScheduledExecutorService economyRetry;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResourceIfMissing("skills.yml");
        migrateConfigIfNeeded();

        try {
            settings = Settings.load(getConfig(), System.getenv());
            RpgClass.Registry classes = new RpgClass.Registry(settings.classes());
            Set<String> classIds = classes.all().stream().map(RpgClass::id).collect(Collectors.toSet());
            SkillTree skills = Settings.loadSkills(
                    YamlConfiguration.loadConfiguration(new File(getDataFolder(), "skills.yml")), classIds);

            database = new Database(settings.db());
            database.open();

            economyRetry = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "FoilaRPG-Economy-Retry");
                t.setDaemon(true);
                return t;
            });
            economy = new EconomyService(new EconomyRepository(database), economyRetry,
                    EconomyService.DEFAULT_RETRY_MS, settings.economy().startingBalanceCents(), getLogger());
            getServer().getServicesManager().register(EconomyBridge.class, economy, this, ServicePriority.Normal);
            registerVaultEconomy();

            AttributeApplier applier = new AttributeApplier(this);
            profiles = new ProfileService(this, getLogger(), new ProfileRepository(database), settings, classes, skills, applier);
            boss = new BossService(this, settings.boss(), profiles, applier);

            getServer().getPluginManager().registerEvents(new PlayerListener(profiles, economy, getLogger()), this);
            getServer().getPluginManager().registerEvents(new CombatListener(boss, profiles, settings), this);

            FoilaCommand cmd = new FoilaCommand(profiles, boss, settings.levelCap());
            getCommand("foila").setExecutor(cmd);
            getCommand("foila").setTabCompleter(cmd);

            long period = settings.autosaveSeconds() * 20L;
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, t -> profiles.saveAll(), period, period);

            // 重新載入（/reload）時，線上玩家需要立即載入資料
            for (Player p : Bukkit.getOnlinePlayers()) {
                profiles.load(p.getUniqueId(), p.getName())
                        .thenAccept(loaded -> loaded.ifPresent(profile -> profiles.applyAttributes(p)))
                        .exceptionally(ex -> {
                            getLogger().log(java.util.logging.Level.SEVERE, "載入玩家 " + p.getName() + " 的資料失敗", ex);
                            return null;
                        });
                economy.load(p.getUniqueId());
            }
            getLogger().info("FoilaRPG 已啟用：" + classes.all().size() + " 個職業，" + skills.all().size() + " 個技能");
        } catch (Exception ex) {
            getLogger().severe("FoilaRPG 啟動失敗，插件已停用：" + ex.getMessage());
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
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
        VaultEconomyProvider provider = new VaultEconomyProvider(economy, e.currencySingular(), e.currencyPlural());
        getServer().getServicesManager().register(Economy.class, provider, this, e.vaultPriority());
        getLogger().info("已向 Vault 註冊經濟提供者，優先級 " + e.vaultPriority());
    }

    private void saveResourceIfMissing(String name) {
        if (!new File(getDataFolder(), name).exists()) {
            saveResource(name, false);
        }
    }

    /**
     * 設定檔版本遷移：版本低於目前版本時，先把舊檔備份為 config.yml.bak-版本-時間，
     * 再補上新版本新增的預設鍵（既有數值保留）。
     */
    private void migrateConfigIfNeeded() {
        int current = getConfig().getInt("config-version", 1);
        if (current >= Settings.CONFIG_VERSION) {
            return;
        }
        File cfgFile = new File(getDataFolder(), "config.yml");
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        File backup = new File(getDataFolder(), "config.yml.bak-v" + current + "-" + stamp);
        try {
            Files.copy(cfgFile.toPath(), backup.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException ex) {
            getLogger().warning("無法備份舊設定檔：" + ex.getMessage());
        }
        try (var in = getResource("config.yml")) {
            if (in != null) {
                getConfig().setDefaults(YamlConfiguration.loadConfiguration(
                        new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)));
            }
        } catch (IOException ex) {
            getLogger().warning("無法讀取內建預設設定：" + ex.getMessage());
        }
        getConfig().options().copyDefaults(true);
        getConfig().set("config-version", Settings.CONFIG_VERSION);
        saveConfig();
        getLogger().info("設定檔已從 v" + current + " 遷移到 v" + Settings.CONFIG_VERSION + "，舊檔備份於 " + backup.getName());
    }
}
