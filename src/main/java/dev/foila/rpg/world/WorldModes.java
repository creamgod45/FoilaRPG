package dev.foila.rpg.world;

import dev.foila.rpg.api.WorldMode;
import dev.foila.rpg.api.WorldModeService;
import dev.foila.rpg.api.event.WorldModeChangeEvent;
import dev.foila.rpg.core.ModeProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * {@link WorldModeService} 的實作：世界 → 背包群組（world-groups）→ 模式（world-modes）。
 *
 * <p>也追蹤每位線上玩家目前的模式：進服時記下，換世界時比對，模式不同就先呼叫內部的切換處理
 * （重算屬性、離開技能模式、清掉技能增益），再觸發 {@link WorldModeChangeEvent}。
 * 查詢可以在任何執行緒；換世界的處理在玩家自己的區域執行緒上。
 */
public final class WorldModes implements WorldModeService, Listener {

    /** 模式切換時 FoilaRPG 內部要做的事（在玩家的區域執行緒上、觸發事件之前呼叫）。 */
    public interface SwitchHandler {
        void onSwitch(Player player, WorldMode from, WorldMode to);
    }

    private final Plugin plugin;
    private final WorldGroupsRef groups;
    private final Logger log;
    private final AtomicReference<WorldModeRules> rules;
    private final Map<String, WorldMode> cache = new ConcurrentHashMap<>();
    /** 線上玩家目前的世界、模式與進度群組（等級、屬性點等各存一份的單位）。 */
    private final PlayerModeTracker players;
    private volatile SwitchHandler handler = (p, from, to) -> { };
    private volatile ProgressionHandler progressionHandler = (p, from, to) -> { };

    /**
     * 進度群組比對後 FoilaRPG 內部要做的事（換上另一份等級與屬性；在玩家的區域執行緒上、模式切換處理之前呼叫）。
     * 第一次紀錄時 from 是 null。處理端要自己確認生效的那份是不是已經是 to（重複呼叫不能有副作用）。
     */
    public interface ProgressionHandler {
        void onSwitch(Player player, String from, String to);
    }

    public void setProgressionHandler(ProgressionHandler handler) {
        this.progressionHandler = handler == null ? (p, from, to) -> { } : handler;
    }

    /** 世界所屬的進度群組（任何執行緒）。 */
    public String progressionGroupOf(String worldName) {
        return rules.get().progressionOfGroup(groups.get().inventoryGroupOf(worldName));
    }

    /** 線上玩家目前的進度群組；不在追蹤表時看玩家所在世界，再不行就用預設模式的名稱。任何執行緒。 */
    public String progressionGroupOfPlayer(UUID player) {
        java.util.Optional<String> g = players.progression(player);
        if (g.isPresent()) {
            return g.get();
        }
        Player p = Bukkit.getPlayer(player);
        return p == null ? rules.get().defaultMode().id() : progressionGroupOf(p.getWorld().getName());
    }

    public WorldModes(Plugin plugin, WorldGroupsRef groups, WorldModeRules rules, Logger log) {
        this.plugin = plugin;
        this.groups = Objects.requireNonNull(groups);
        this.rules = new AtomicReference<>(Objects.requireNonNull(rules));
        this.log = log;
        this.players = new PlayerModeTracker(this::modeOf, this::progressionGroupOf);
    }

    public void setSwitchHandler(SwitchHandler handler) {
        this.handler = handler == null ? (p, from, to) -> { } : handler;
    }

    public WorldModeRules rules() {
        return rules.get();
    }

    // ---- 查詢 ----

    @Override
    public WorldMode modeOf(String worldName) {
        String w = worldName == null ? "" : worldName.toLowerCase(Locale.ROOT);
        return cache.computeIfAbsent(w, k -> rules.get().modeOfGroup(groups.get().inventoryGroupOf(k)));
    }

    public ModeProfile profile(WorldMode mode) {
        return rules.get().profile(mode);
    }

    public ModeProfile profileOf(String worldName) {
        return profile(modeOf(worldName));
    }

    /** 線上玩家目前的模式規則（給屬性重算用，任何執行緒）。不在追蹤表時看玩家所在世界，再不行就用預設模式。 */
    public ModeProfile profileOf(UUID player) {
        WorldMode m = players.mode(player).orElse(null);
        if (m == null) {
            Player p = Bukkit.getPlayer(player);
            m = p == null ? rules.get().defaultMode() : modeOf(p.getWorld().getName());
        }
        return profile(m);
    }

    /** 線上玩家目前的模式（追蹤表）。 */
    public WorldMode modeOfPlayer(UUID player) {
        return players.mode(player).orElseGet(() -> rules.get().defaultMode());
    }

    @Override
    public boolean classesEnabled(String worldName) {
        return profileOf(worldName).classes();
    }

    @Override
    public boolean skillsEnabled(String worldName) {
        return profileOf(worldName).skills();
    }

    @Override
    public Set<String> activeAttributes(String worldName) {
        return profileOf(worldName).attributes().stream().map(PrimaryAttribute::key)
                .collect(Collectors.toUnmodifiableSet());
    }

    // ---- 重新載入 ----

    /** 換上新的模式規則（/foilagroups reload）；世界分組也可能變了，所以清快取並重新檢查每位線上玩家。 */
    public void reload(WorldModeRules next) {
        rules.set(Objects.requireNonNull(next));
        worldGroupsChanged();
    }

    /** 世界分組換了：模式快取作廢，線上玩家在自己的執行緒上重新比對。 */
    public void worldGroupsChanged() {
        cache.clear();
        resyncAll();
    }

    // ---- 玩家 ----

    /**
     * 每隔幾秒用每位線上玩家實際所在的世界再比對一次（在玩家自己的執行緒上）。
     * Folia 的跨世界傳送與死亡重生不一定觸發 PlayerChangedWorldEvent，沒有這個的話紀錄可能停在舊世界：
     * 在城市開屬性選單卻看到 RPG 世界的屬性與點數、殺怪經驗記到 RPG 那份。
     */
    public void startResync(long seconds) {
        if (seconds <= 0) {
            return;
        }
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> resyncAll(), seconds * 20L, seconds * 20L);
    }

    private void resyncAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.getScheduler().run(plugin, t -> sync(p), null);
        }
    }

    /**
     * 用玩家實際所在的世界比對紀錄，不同就立刻切換（模式、進度群組）。要在玩家自己的區域執行緒上呼叫，
     * 例如指令、選單點擊、玩家事件。開屬性、職業選單與狀態指令前都會先呼叫。
     */
    public void sync(Player p) {
        if (!p.isOnline()) {
            return;
        }
        apply(p, players.observe(p.getUniqueId(), p.getWorld().getName()));
    }

    /** 記下已在線玩家的模式（插件啟用、重新載入時）。 */
    public void track(Player p) {
        players.observe(p.getUniqueId(), p.getWorld().getName());
    }

    /** 最早記下進服玩家的模式，之後的讀檔與屬性重算都用得到。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        players.observe(p.getUniqueId(), p.getWorld().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        players.forget(event.getPlayer().getUniqueId());
    }

    /**
     * 換世界（傳送、傳送門、死亡重生到別的世界）。用 LOWEST，讓其他插件的監聽器看到的已經是新模式的屬性。
     * Folia 有時在玩家放進新世界之前就觸發，所以幾 tick 後再比對一次。
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        sync(event.getPlayer());
        later(event.getPlayer());
    }

    /** 死亡重生：Folia 重生到別的世界時不一定觸發 PlayerChangedWorldEvent。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPostRespawn(com.destroystokyo.paper.event.player.PlayerPostRespawnEvent event) {
        sync(event.getPlayer());
        later(event.getPlayer());
    }

    /** 跨世界的插件傳送（CityGen、/back、/tpa）：傳送完成後再比對。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        if (event.getTo() == null || event.getTo().getWorld() == null
                || event.getTo().getWorld().equals(event.getFrom().getWorld())) {
            return;
        }
        later(event.getPlayer());
    }

    private void later(Player p) {
        p.getScheduler().runDelayed(plugin, t -> sync(p), null, RECHECK_TICKS);
    }

    private void apply(Player p, PlayerModeTracker.Change c) {
        // 先記下新模式，再換進度群組：換上的那份等級與屬性用新模式的規則重算。
        // 進度群組每次都交給處理端確認（它比對玩家生效的那份，一樣就不動），紀錄跟資料不同步時也能補回來。
        try {
            progressionHandler.onSwitch(p, c.progBefore(), c.progNow());
        } catch (RuntimeException ex) {
            log.warning("切換進度群組失敗（" + p.getName() + "，" + c.progBefore() + " → " + c.progNow() + "）：" + ex);
        }
        if (!c.modeChanged()) {
            return;
        }
        try {
            handler.onSwitch(p, c.modeBefore(), c.modeNow());
        } catch (RuntimeException ex) {
            log.warning("切換世界模式失敗（" + p.getName() + "，" + c.modeBefore().id() + " → " + c.modeNow().id() + "）：" + ex);
        }
        Bukkit.getPluginManager().callEvent(new WorldModeChangeEvent(p, c.modeBefore(), c.modeNow(),
                c.fromWorld() == null ? "" : c.fromWorld(), c.toWorld()));
    }

    /** 換世界事件、重生、傳送之後幾 tick 再比對一次。 */
    private static final long RECHECK_TICKS = 5L;

    /** 每隔幾秒用每位線上玩家實際所在的世界補比對一次（沒變就什麼都不做）。 */
    public static final long RESYNC_SECONDS = 5L;
}
