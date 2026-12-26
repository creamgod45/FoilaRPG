package dev.foila.rpg.xp;

import dev.foila.rpg.notify.ProgressNotifier;
import dev.foila.rpg.service.ProfileService;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;

/**
 * 經驗加成：把 {@link XpBoosts} 接到 {@link ProfileService#grantXp}，每 5 秒清掉過期的加成並通知玩家。
 */
public final class XpService {

    private final Plugin plugin;
    private final XpBoosts boosts;
    private final DoubleSupplier cap;
    private volatile ProgressNotifier notices;
    private ScheduledTask purge;

    public XpService(Plugin plugin, XpBoosts boosts, DoubleSupplier cap) {
        this.plugin = plugin;
        this.boosts = boosts;
        this.cap = cap;
    }

    public XpBoosts boosts() {
        return boosts;
    }

    public double cap() {
        return Math.max(1.0, cap.getAsDouble());
    }

    public void setNotices(ProgressNotifier notices) {
        this.notices = notices;
    }

    public double multiplier(UUID uuid, String group) {
        return boosts.multiplier(uuid, group, System.currentTimeMillis(), cap());
    }

    /** 接上 ProfileService 並開始定時清過期加成。 */
    public void start(ProfileService profiles) {
        profiles.setXpMultiplier(this::multiplier);
        purge = Bukkit.getAsyncScheduler().runAtFixedRate(plugin, t -> purgeNow(), 5, 5, TimeUnit.SECONDS);
    }

    public void stop() {
        if (purge != null) {
            purge.cancel();
        }
    }

    private void purgeNow() {
        for (XpBoosts.Expired e : boosts.purgeExpired(System.currentTimeMillis())) {
            Player p = Bukkit.getPlayer(e.player());
            ProgressNotifier n = notices;
            if (p != null && n != null) {
                n.boost(p, "經驗加成「" + e.boost().id() + "」（x" + fmt(e.boost().multiplier()) + "）結束了");
            }
        }
    }

    static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d)
                : String.format(java.util.Locale.ROOT, "%.2f", d).replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
