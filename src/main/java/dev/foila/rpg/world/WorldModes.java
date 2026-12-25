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
    private final Map<UUID, WorldMode> players = new ConcurrentHashMap<>();
    private volatile SwitchHandler handler = (p, from, to) -> { };
    /** 線上玩家目前的進度群組（等級、屬性點等各存一份的單位）。 */
    private final Map<UUID, String> progression = new ConcurrentHashMap<>();
    private volatile ProgressionHandler progressionHandler = (p, from, to) -> { };

    /** 進度群組切換時 FoilaRPG 內部要做的事（換上另一份等級與屬性；在玩家的區域執行緒上、模式切換處理之前呼叫）。 */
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
        String g = progression.get(player);
        if (g != null) {
            return g;
        }
        Player p = Bukkit.getPlayer(player);
        return p == null ? rules.get().defaultMode().id() : progressionGroupOf(p.getWorld().getName());
    }

    public WorldModes(Plugin plugin, WorldGroupsRef groups, WorldModeRules rules, Logger log) {
        this.plugin = plugin;
        this.groups = Objects.requireNonNull(groups);
        this.rules = new AtomicReference<>(Objects.requireNonNull(rules));
        this.log = log;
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
        WorldMode m = players.get(player);
        if (m == null) {
            Player p = Bukkit.getPlayer(player);
            m = p == null ? rules.get().defaultMode() : modeOf(p.getWorld().getName());
        }
        return profile(m);
    }

    /** 線上玩家目前的模式（追蹤表）。 */
    public WorldMode modeOfPlayer(UUID player) {
        WorldMode m = players.get(player);
        return m == null ? rules.get().defaultMode() : m;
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
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.getScheduler().run(plugin, t -> check(p, p.getWorld().getName()), null);
        }
    }

    // ---- 玩家 ----

    /** 記下已在線玩家的模式（插件啟用、重新載入時）。 */
    public void track(Player p) {
        players.put(p.getUniqueId(), modeOf(p.getWorld().getName()));
        progression.put(p.getUniqueId(), progressionGroupOf(p.getWorld().getName()));
    }

    /** 最早記下進服玩家的模式，之後的讀檔與屬性重算都用得到。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        players.put(p.getUniqueId(), modeOf(p.getWorld().getName()));
        progression.put(p.getUniqueId(), progressionGroupOf(p.getWorld().getName()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        players.remove(event.getPlayer().getUniqueId());
        progression.remove(event.getPlayer().getUniqueId());
    }

    /** 換世界（傳送、傳送門、死亡重生到別的世界都會觸發）。用 LOWEST，讓其他插件的監聽器看到的已經是新模式的屬性。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        check(event.getPlayer(), event.getFrom().getName());
    }

    private void check(Player p, String fromWorld) {
        if (!p.isOnline()) {
            return;
        }
        // 先記下新模式，再換進度群組：換上的那份等級與屬性用新模式的規則重算
        WorldMode now = modeOf(p.getWorld().getName());
        WorldMode before = players.put(p.getUniqueId(), now);
        String progNow = progressionGroupOf(p.getWorld().getName());
        String progBefore = progression.put(p.getUniqueId(), progNow);
        if (progBefore != null && !progBefore.equals(progNow)) {
            try {
                progressionHandler.onSwitch(p, progBefore, progNow);
            } catch (RuntimeException ex) {
                log.warning("切換進度群組失敗（" + p.getName() + "，" + progBefore + " → " + progNow + "）：" + ex);
            }
        }
        if (before == null || before == now) {
            return;
        }
        try {
            handler.onSwitch(p, before, now);
        } catch (RuntimeException ex) {
            log.warning("切換世界模式失敗（" + p.getName() + "，" + before.id() + " → " + now.id() + "）：" + ex);
        }
        Bukkit.getPluginManager().callEvent(new WorldModeChangeEvent(p, before, now, fromWorld, p.getWorld().getName()));
    }
}
