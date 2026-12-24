package dev.foila.rpg.resourcepack;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 材質包推送：讀版本清單（主站失敗改備援）、登入時推送、下載失敗換站重送、拒絕或失敗時依設定處理。
 *
 * <p>Folia 規則：讀清單和寫檔都在非同步執行緒；送材質包、踢人、對玩家發訊息都排到玩家自己的 EntityScheduler。
 * 不使用 BukkitScheduler。
 *
 * <p>每個 build 的材質包 ID 由 SHA1 決定（{@link PackManifest#packId()}），所以遊戲端回報的狀態能分辨是哪一次送出；
 * 推新 build 時會先移除玩家身上的舊 build。
 */
public final class ResourcePackService implements Listener {

    public static final String FILE = "resourcepack.yml";
    private static final String CACHE = "resourcepack-cache.json";

    private final Plugin plugin;
    private final Logger log;
    private final File file;
    private final Path cache;
    private final ManifestFetcher fetcher = new ManifestFetcher();
    private volatile PackSettings settings;
    private final AtomicReference<PackManifest> manifest = new AtomicReference<>();
    private volatile String manifestFrom = "尚未讀取";
    private final Map<UUID, PackPolicy.Attempt> pending = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> sentPack = new ConcurrentHashMap<>();
    private final Map<PackSource.Site, AtomicInteger> loaded = new EnumMap<>(PackSource.Site.class);
    private final Map<PackSource.Site, AtomicInteger> failed = new EnumMap<>(PackSource.Site.class);
    private final AtomicInteger declined = new AtomicInteger();
    private volatile ScheduledTask refreshTask;
    private final ReturnTickets<Location> tickets = new ReturnTickets<>();

    private ResourcePackService(Plugin plugin, Logger log, PackSettings settings) {
        this.plugin = plugin;
        this.log = log;
        this.settings = settings;
        this.file = new File(plugin.getDataFolder(), FILE);
        this.cache = plugin.getDataFolder().toPath().resolve(CACHE);
        for (PackSource.Site s : PackSource.Site.values()) {
            loaded.put(s, new AtomicInteger());
            failed.put(s, new AtomicInteger());
        }
    }

    /**
     * 啟動材質包推送。設定錯誤只記錄、不推送，不會影響插件其他功能。
     *
     * @return 服務；設定讀取失敗時仍回傳（停用狀態），讓 /foilapack reload 修好後可以再啟用
     */
    public static ResourcePackService start(Plugin plugin, Logger log) {
        PackSettings s;
        try {
            s = PackSettings.load(YamlConfiguration.loadConfiguration(new File(plugin.getDataFolder(), FILE)));
        } catch (IllegalArgumentException ex) {
            log.severe("材質包推送停用：" + ex.getMessage());
            s = disabled();
        }
        ResourcePackService svc = new ResourcePackService(plugin, log, s);
        Bukkit.getPluginManager().registerEvents(svc, plugin);
        svc.loadCache();
        svc.applySettings(s, null);
        return svc;
    }

    private static PackSettings disabled() {
        return PackSettings.load(new YamlConfiguration());
    }

    public PackSettings settings() {
        return settings;
    }

    // ---- 設定與清單 ----

    /** 重新讀 resourcepack.yml 與清單。任何執行緒都可以呼叫。 */
    public void reload(CommandSender sender) {
        Bukkit.getAsyncScheduler().runNow(plugin, t -> {
            PackSettings s;
            try {
                s = PackSettings.load(YamlConfiguration.loadConfiguration(file));
            } catch (IllegalArgumentException ex) {
                tell(sender, ex.getMessage(), NamedTextColor.RED);
                return;
            }
            applySettings(s, sender);
        });
    }

    private void applySettings(PackSettings s, CommandSender sender) {
        this.settings = s;
        ScheduledTask old = refreshTask;
        if (old != null) {
            old.cancel();
            refreshTask = null;
        }
        if (!s.enabled()) {
            log.info("材質包推送未啟用（resourcepack.yml 的 enabled: false）");
            if (sender != null) {
                tell(sender, "材質包推送未啟用（enabled: false）", NamedTextColor.YELLOW);
            }
            return;
        }
        if (s.refreshMinutes() > 0) {
            refreshTask = Bukkit.getAsyncScheduler().runAtFixedRate(plugin, t -> refreshManifest(null),
                    s.refreshMinutes(), s.refreshMinutes(), TimeUnit.MINUTES);
        }
        refreshManifest(sender);
    }

    /** 讀清單。讀到新 build 時依設定推給線上玩家；第一次讀到時補送給還沒收到的玩家。 */
    public CompletableFuture<Void> refreshManifest(CommandSender sender) {
        PackSettings s = settings;
        return fetcher.fetch(s).thenAccept(r -> {
            if (r.manifest() == null) {
                String why = String.join("；", r.errors());
                log.warning("材質包清單兩個站都讀不到，沿用" + (manifest.get() == null ? "（沒有任何清單，暫不推送）" : "目前的 build "
                        + manifest.get().build()) + "：" + why);
                if (sender != null) {
                    tell(sender, "清單讀取失敗：" + why, NamedTextColor.RED);
                }
                return;
            }
            if (!r.errors().isEmpty()) {
                log.warning("材質包清單：" + String.join("；", r.errors()) + "，改用" + s.label(r.from()));
            }
            PackManifest before = manifest.getAndSet(r.manifest());
            manifestFrom = s.label(r.from());
            boolean changed = before == null || !before.sha1().equals(r.manifest().sha1());
            if (changed) {
                writeCache(r.manifest());
                log.info("材質包清單：build " + r.manifest().build() + "（" + r.manifest().file() + "），來源 " + manifestFrom);
            }
            if (sender != null) {
                tell(sender, "清單已讀取：build " + r.manifest().build() + "，來源 " + manifestFrom
                        + (changed ? "（新的 build）" : "（沒有變化）"), NamedTextColor.GREEN);
            }
            if (before == null) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (!sentPack.containsKey(p.getUniqueId())) {
                        push(p);
                    }
                }
            } else if (changed && s.autoPushNewBuild()) {
                pushAll();
            }
        });
    }

    private void loadCache() {
        try {
            if (Files.exists(cache)) {
                manifest.set(PackManifest.parse(Files.readString(cache, StandardCharsets.UTF_8)));
                manifestFrom = "本機快取";
            }
        } catch (IOException | IllegalArgumentException ex) {
            log.warning("材質包清單快取讀取失敗（忽略）：" + ex.getMessage());
        }
    }

    private void writeCache(PackManifest m) {
        try {
            Path tmp = cache.resolveSibling(CACHE + ".tmp");
            Files.writeString(tmp, m.toJson(), StandardCharsets.UTF_8);
            Files.move(tmp, cache, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            log.warning("材質包清單快取寫入失敗：" + ex.getMessage());
        }
    }

    /**
     * 切換下載來源並寫回 resourcepack.yml。之後的送出立即用新來源；已載入的玩家不受影響，
     * 要讓線上玩家馬上改用新來源請再 /foilapack push all。
     */
    public void setSource(PackSource source, CommandSender sender) {
        settings = settings.withSource(source);
        Bukkit.getAsyncScheduler().runNow(plugin, t -> {
            try {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
                y.set("source", source.key());
                y.save(file);
                tell(sender, "下載來源改為 " + source.key() + "（" + describe(source) + "），已寫入 " + FILE,
                        NamedTextColor.GREEN);
            } catch (IOException ex) {
                tell(sender, "已切換，但寫入 " + FILE + " 失敗（重啟後會恢復原設定）：" + ex.getMessage(), NamedTextColor.RED);
            }
        });
    }

    public String describe(PackSource source) {
        PackSettings s = settings;
        return String.join(" → ", source.order().stream().map(s::label).toList());
    }

    // ---- 推送 ----

    /** 推給全部線上玩家（任何執行緒）。會先送到安全點（safe-teleport）。 */
    public int pushAll() {
        int n = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            push(p);
            n++;
        }
        return n;
    }

    /** 推給一位線上玩家（任何執行緒）。會先送到安全點（safe-teleport）。 */
    public void push(Player player) {
        player.getScheduler().runDelayed(plugin, t -> send(player, true), null, 1L);
    }

    /** 排到玩家自己的執行緒送出，不傳送（任何執行緒）。玩家自己 /foilapack get 時用。 */
    public void schedule(Player player, long delayTicks) {
        player.getScheduler().runDelayed(plugin, t -> send(player, false), null, Math.max(1L, delayTicks));
    }

    /** 只能在玩家自己的執行緒上呼叫。safety = 送出前先送到安全點。 */
    private void send(Player player, boolean safety) {
        PackSettings s = settings;
        PackManifest m = manifest.get();
        if (!s.enabled() || m == null || !player.isOnline()) {
            return;
        }
        var sites = PackPolicy.sitesFor(s.source(), m);
        if (sites.isEmpty()) {
            log.warning("材質包 build " + m.build() + " 沒有 " + s.source().key() + " 可用的下載網址，未送給 " + player.getName());
            return;
        }
        Location target = safety && s.safety().enabled() && tickets.get(player.getUniqueId()).isEmpty()
                ? safeTarget(player, s.safety()) : null;
        if (target == null) {
            sendNow(player, m, sites);
            return;
        }
        Location origin = player.getLocation();
        UUID worldId = origin.getWorld().getUID();
        player.teleportAsync(target).whenComplete((ok, ex) -> player.getScheduler().run(plugin, t -> {
            if (Boolean.TRUE.equals(ok)) {
                tickets.issue(player.getUniqueId(), origin, worldId);
                player.sendMessage(Component.text("材質包更新中，先帶你到附近的安全區。載入完成後可以在聊天室點按鈕回到原位置。",
                        NamedTextColor.YELLOW));
                player.getScheduler().runDelayed(plugin, t2 -> openReturn(player),
                        null, s.safety().maxLoadSeconds() * 20L);
            } else if (ex != null) {
                log.warning("推材質包前傳送 " + player.getName() + " 到安全點失敗：" + ex.getMessage());
            }
            sendNow(player, m, sites);
        }, null));
    }

    private void sendNow(Player player, PackManifest m, java.util.List<PackSource.Site> sites) {
        UUID id = m.packId();
        UUID old = sentPack.put(player.getUniqueId(), id);
        if (old != null && !old.equals(id)) {
            player.removeResourcePacks(old);
        }
        sendAttempt(player, new PackPolicy.Attempt(id, sites, 0), m);
    }

    // ---- 安全點與返回 ----

    /** 要傳送去的安全點；不需要或不適合傳送時為 null。只能在玩家自己的執行緒上呼叫。 */
    private Location safeTarget(Player player, SafeTeleport st) {
        if (player.isDead() || player.isInsideVehicle() || player.getGameMode() == GameMode.SPECTATOR) {
            return null;
        }
        Location here = player.getLocation();
        World world = here.getWorld();
        Optional<SafeTeleport.Point> point = st.nearest(world.getName(), here.getX(), here.getY(), here.getZ());
        if (point.isPresent()) {
            SafeTeleport.Point p = point.get();
            return st.alreadySafe(p, here.getX(), here.getY(), here.getZ()) ? null
                    : new Location(world, p.x(), p.y(), p.z(), p.yaw(), p.pitch());
        }
        if (st.noPoint() == SafeTeleport.NoPoint.SKIP) {
            return null;
        }
        Location spawn = world.getSpawnLocation();
        SafeTeleport.Point sp = new SafeTeleport.Point(spawn.getX(), spawn.getY(), spawn.getZ(), 0, 0);
        return st.alreadySafe(sp, here.getX(), here.getY(), here.getZ()) ? null : spawn;
    }

    /** 材質包載入結束（或等太久）：開放返回並在聊天室放按鈕。只能在玩家自己的執行緒上呼叫。 */
    private void openReturn(Player player) {
        if (!player.isOnline()) {
            return;
        }
        int secs = settings.safety().returnSeconds();
        if (!tickets.open(player.getUniqueId(), System.currentTimeMillis(), secs * 1000L)) {
            return;
        }
        String within = secs % 60 == 0 ? (secs / 60) + " 分鐘" : secs + " 秒";
        player.sendMessage(Component.text("材質包處理完畢。", NamedTextColor.GREEN)
                .append(Component.text("[點這裡回到剛才的位置]", NamedTextColor.AQUA)
                        .clickEvent(ClickEvent.runCommand("/foilapack back"))
                        .hoverEvent(HoverEvent.showText(Component.text("回到推送材質包前的位置（只能用一次）"))))
                .append(Component.text("（" + within + "內有效，也可以輸入 /foilapack back）", NamedTextColor.GRAY)));
    }

    /** /foilapack back：回到推送前的位置（任何執行緒）。 */
    public void back(Player player) {
        player.getScheduler().run(plugin, t -> {
            UUID id = player.getUniqueId();
            ReturnTickets.Check c = tickets.check(id, player.getWorld().getUID(), System.currentTimeMillis());
            switch (c) {
                case NONE -> tell(player, "沒有可以返回的位置", NamedTextColor.GRAY);
                case LOADING -> tell(player, "材質包還在載入，載入完成後再返回", NamedTextColor.YELLOW);
                case EXPIRED -> tell(player, "返回期限已經過了", NamedTextColor.GRAY);
                case OTHER_WORLD -> tell(player, "你已經換了世界，不能返回原位置", NamedTextColor.GRAY);
                case OK -> {
                    Location origin = tickets.get(id).orElseThrow().origin();
                    Bukkit.getRegionScheduler().execute(plugin, origin, () -> {
                        boolean safe = isSafe(origin);
                        player.getScheduler().run(plugin, t2 -> {
                            if (!safe) {
                                tell(player, "原位置現在不安全（例如半空中或岩漿旁），所以沒有傳送", NamedTextColor.RED);
                                return;
                            }
                            if (tickets.check(id, player.getWorld().getUID(), System.currentTimeMillis())
                                    != ReturnTickets.Check.OK) {
                                return;
                            }
                            tickets.consume(id);
                            player.teleportAsync(origin).thenAccept(ok -> {
                                if (!Boolean.TRUE.equals(ok)) {
                                    tell(player, "傳送失敗，請再試一次", NamedTextColor.RED);
                                    tickets.issue(id, origin, origin.getWorld().getUID());
                                    tickets.open(id, System.currentTimeMillis(), settings.safety().returnSeconds() * 1000L);
                                }
                            });
                        }, null);
                    });
                }
            }
        }, null);
    }

    private static final Set<Material> HAZARDS = Set.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE,
            Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.CACTUS,
            Material.SWEET_BERRY_BUSH, Material.POWDER_SNOW, Material.WITHER_ROSE);

    /** 腳和頭的位置可以站人、腳下是實心方塊、附近沒有岩漿火焰。只能在該位置的區域執行緒上呼叫。 */
    private static boolean isSafe(Location l) {
        Block feet = l.getBlock();
        Block head = feet.getRelative(BlockFace.UP);
        Block below = feet.getRelative(BlockFace.DOWN);
        return feet.isPassable() && head.isPassable() && below.getType().isSolid()
                && !HAZARDS.contains(feet.getType()) && !HAZARDS.contains(head.getType())
                && !HAZARDS.contains(below.getType());
    }

    private void sendAttempt(Player player, PackPolicy.Attempt attempt, PackManifest m) {
        PackSettings s = settings;
        ResourcePackInfo info = ResourcePackInfo.resourcePackInfo(attempt.packId(), URI.create(m.url(attempt.site())),
                m.sha1());
        ResourcePackRequest.Builder req = ResourcePackRequest.resourcePackRequest()
                .packs(info)
                .replace(false)
                .required(s.required());
        if (!s.prompt().isEmpty()) {
            req.prompt(Component.text(s.prompt()));
        }
        pending.put(player.getUniqueId(), attempt);
        try {
            player.sendResourcePacks(req.build());
        } catch (RuntimeException ex) {
            pending.remove(player.getUniqueId());
            log.log(Level.WARNING, "送材質包給 " + player.getName() + " 失敗", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        PackSettings s = settings;
        if (s.enabled() && manifest.get() != null) {
            boolean safety = s.safety().onJoin();
            Player p = event.getPlayer();
            p.getScheduler().runDelayed(plugin, t -> send(p, safety), null, s.joinDelayTicks());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        pending.remove(event.getPlayer().getUniqueId());
        sentPack.remove(event.getPlayer().getUniqueId());
        tickets.clear(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStatus(PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        PackPolicy.Status status = PackPolicy.Status.of(event.getStatus().name()).orElse(null);
        if (status == null) {
            return;
        }
        PackSettings s = settings;
        PackPolicy.Attempt current = pending.get(player.getUniqueId());
        PackPolicy.Action action = PackPolicy.decide(current, event.getID(), status, s.onDecline(), s.onFail());
        switch (action) {
            case PackPolicy.Ignore ignore -> {
            }
            case PackPolicy.Done done -> {
                pending.remove(player.getUniqueId());
                loaded.get(current.site()).incrementAndGet();
                player.getScheduler().run(plugin, t -> openReturn(player), null);
            }
            case PackPolicy.Retry retry -> {
                failed.get(current.site()).incrementAndGet();
                PackManifest m = manifest.get();
                log.info(player.getName() + " 從" + s.label(current.site()) + "下載材質包失敗（" + status
                        + "），改用" + s.label(retry.next().site()));
                if (m == null || !m.packId().equals(retry.next().packId())) {
                    pending.remove(player.getUniqueId());
                    return;
                }
                pending.put(player.getUniqueId(), retry.next());
                player.getScheduler().run(plugin, t -> sendAttempt(player, retry.next(), m), null);
            }
            case PackPolicy.React react -> {
                pending.remove(player.getUniqueId());
                if (react.declined()) {
                    declined.incrementAndGet();
                } else {
                    failed.get(current.site()).incrementAndGet();
                    log.warning(player.getName() + " 的材質包所有站都失敗（最後是" + s.label(current.site()) + "，" + status + "）");
                }
                react(player, react, s);
                if (react.reaction() != PackPolicy.Reaction.KICK) {
                    player.getScheduler().run(plugin, t -> openReturn(player), null);
                }
            }
        }
    }

    private void react(Player player, PackPolicy.React r, PackSettings s) {
        PackSettings.Messages msg = s.messages();
        switch (r.reaction()) {
            case KICK -> player.getScheduler().run(plugin,
                    t -> player.kick(Component.text(r.declined() ? msg.kickDeclined() : msg.kickFailed())), null);
            case WARN -> player.getScheduler().run(plugin,
                    t -> player.sendMessage(Component.text(r.declined() ? msg.warnDeclined() : msg.warnFailed(),
                            NamedTextColor.YELLOW)), null);
            case NONE -> {
            }
        }
    }

    // ---- 狀態 ----

    public void status(CommandSender sender) {
        PackSettings s = settings;
        PackManifest m = manifest.get();
        tell(sender, "材質包推送：" + (s.enabled() ? "啟用" : "停用") + "，來源 " + s.source().key() + "（"
                + describe(s.source()) + "）", NamedTextColor.AQUA);
        tell(sender, m == null ? "清單：沒有" : "清單：build " + m.build() + "，" + m.file() + "，" + m.createdAt()
                + "（從" + manifestFrom + "讀到）", NamedTextColor.GRAY);
        if (m != null) {
            tell(sender, s.label(PackSource.Site.PRIMARY) + "：" + (m.has(PackSource.Site.PRIMARY) ? m.primaryUrl() : "（沒有網址）"),
                    NamedTextColor.GRAY);
            tell(sender, s.label(PackSource.Site.BACKUP) + "：" + (m.has(PackSource.Site.BACKUP) ? m.backupUrl() : "（沒有網址）"),
                    NamedTextColor.GRAY);
        }
        tell(sender, "這次啟動以來：" + s.label(PackSource.Site.PRIMARY) + " 成功 " + loaded.get(PackSource.Site.PRIMARY)
                + "、失敗 " + failed.get(PackSource.Site.PRIMARY) + "；" + s.label(PackSource.Site.BACKUP) + " 成功 "
                + loaded.get(PackSource.Site.BACKUP) + "、失敗 " + failed.get(PackSource.Site.BACKUP) + "；拒絕 " + declined
                + "；下載中 " + pending.size(), NamedTextColor.GRAY);
    }

    public void shutdown() {
        ScheduledTask t = refreshTask;
        if (t != null) {
            t.cancel();
        }
    }

    /** 對指令來源發訊息：玩家排到自己的執行緒，主控台直接送。 */
    void tell(CommandSender sender, String text, NamedTextColor color) {
        if (sender == null) {
            return;
        }
        Consumer<CommandSender> send = cs -> cs.sendMessage(Component.text(text, color));
        if (sender instanceof Player p) {
            p.getScheduler().run(plugin, t -> send.accept(p), null);
        } else {
            send.accept(sender);
        }
    }
}
