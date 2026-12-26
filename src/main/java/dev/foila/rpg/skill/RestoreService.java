package dev.foila.rpg.skill;

import dev.foila.rpg.core.ManaRegen;
import dev.foila.rpg.notify.Notifier;
import dev.foila.rpg.notify.NotifyType;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 補魔力、補血的共用機制（/foilamana、/foilahp）：給道具、zMenu、MythicMobs 等插件用指令觸發。
 *
 * <ul>
 *   <li>立刻回滿（full）、立刻回一些（add，點數或上限的百分比）。</li>
 *   <li>隨時間回復（regen）：在幾秒內一共回多少，依曲線分配，每隔 interval 回一次。</li>
 * </ul>
 * 疊加規則：同一個效果名稱（id，預設 default）重新觸發時，取消舊的、從頭開始（像藥水重新喝一瓶）；
 * 不同名稱同時進行、各回各的。每位玩家每種資源最多 {@link #MAX_EFFECTS} 個同時進行。不會超過上限。
 * 玩家死亡、下線、換世界、或這個資源在目前的地方不能用時（{@link Meter} 給 empty）效果結束。
 * 所有方法都在玩家自己的區域執行緒上呼叫。
 */
public final class RestoreService implements Listener {

    public static final int MAX_EFFECTS = 8;

    /** 一種資源的讀寫（法力池、生命值）。 */
    public interface Meter {
        double current();

        double max();

        /** 增加（不超過上限）。 */
        void gain(double amount);
    }

    /** 數量：固定點數或上限的百分比。 */
    public record Amount(double value, boolean percent) {
        public double of(double max) {
            return percent ? max * value / 100.0 : value;
        }

        @Override
        public String toString() {
            return percent ? fmt(value) + "%" : fmt(value);
        }

        /** 「30」或「50%」。 */
        public static Optional<Amount> parse(String raw) {
            try {
                boolean pct = raw.endsWith("%");
                double v = Double.parseDouble(pct ? raw.substring(0, raw.length() - 1) : raw);
                if (!(v > 0) || Double.isInfinite(v) || (pct && v > 1000) || (!pct && v > 1_000_000)) {
                    return Optional.empty();
                }
                return Optional.of(new Amount(v, pct));
            } catch (NumberFormatException ex) {
                return Optional.empty();
            }
        }
    }

    /** 結果（回給下指令的人）。 */
    public record Result(boolean ok, String message) {
    }

    private record Effect(ManaRegen regen, ScheduledTask task) {
    }

    private final Plugin plugin;
    private final String name;
    private final Function<Player, Optional<Meter>> meters;
    private final String unavailable;
    private final Map<UUID, Map<String, Effect>> effects = new ConcurrentHashMap<>();
    private volatile Notifier notifier;

    /**
     * @param name        資源名稱（「魔力」「生命」）
     * @param meters      玩家目前能不能補、補哪裡
     * @param unavailable 不能補時的說明（接在玩家名稱後面）
     */
    public RestoreService(Plugin plugin, String name, Function<Player, Optional<Meter>> meters, String unavailable) {
        this.plugin = plugin;
        this.name = name;
        this.meters = meters;
        this.unavailable = unavailable;
    }

    public void setNotifier(Notifier notifier) {
        this.notifier = notifier;
    }

    public String name() {
        return name;
    }

    private void bar(Player p, String text) {
        Notifier n = notifier;
        Component c = Component.text(text, NamedTextColor.AQUA);
        if (n == null) {
            p.sendActionBar(c);
        } else {
            n.actionBar(p, NotifyType.RESTORE, c);
        }
    }

    private Result unavailable(Player p) {
        return new Result(false, p.getName() + unavailable);
    }

    public Result full(Player p) {
        Optional<Meter> m = meters.apply(p);
        if (m.isEmpty()) {
            return unavailable(p);
        }
        double before = m.get().current();
        m.get().gain(m.get().max());
        bar(p, name + "回滿");
        return new Result(true, p.getName() + " " + name + "回滿（+" + fmt(m.get().current() - before) + "）");
    }

    public Result add(Player p, Amount amount) {
        Optional<Meter> m = meters.apply(p);
        if (m.isEmpty()) {
            return unavailable(p);
        }
        double before = m.get().current();
        m.get().gain(amount.of(m.get().max()));
        double got = m.get().current() - before;
        bar(p, name + " +" + fmt(got));
        return new Result(true, p.getName() + " " + name + " +" + fmt(got));
    }

    /** 開始隨時間回復。{@code intervalTicks} 是兩次回復之間的 tick 數（1 tick = 0.05 秒）。 */
    public Result regen(Player p, String id, Amount amount, double seconds, ManaRegen.Curve curve, int intervalTicks) {
        Optional<Meter> m = meters.apply(p);
        if (m.isEmpty()) {
            return unavailable(p);
        }
        Map<String, Effect> mine = effects.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>());
        Effect old = mine.remove(id);
        if (old != null) {
            old.task().cancel();
        }
        if (mine.size() >= MAX_EFFECTS) {
            return new Result(false, p.getName() + " 同時進行的" + name + "回復已經有 " + MAX_EFFECTS + " 個");
        }
        double total = amount.of(m.get().max());
        if (!(total > 0)) {
            return new Result(false, p.getName() + " 的" + name + "上限是 0，沒有可以回的");
        }
        ManaRegen regen = new ManaRegen(total, seconds, curve);
        long start = System.nanoTime();
        UUID uuid = p.getUniqueId();
        ScheduledTask[] holder = new ScheduledTask[1];
        int every = Math.max(1, intervalTicks);
        ScheduledTask task = p.getScheduler().runAtFixedRate(plugin, t -> {
            double elapsed = (System.nanoTime() - start) / 1e9;
            Optional<Meter> now = meters.apply(p);
            if (now.isEmpty()) {
                finish(uuid, id, t);
                return;
            }
            now.get().gain(regen.step(elapsed));
            if (regen.done(elapsed)) {
                finish(uuid, id, t);
            }
        }, () -> finish(uuid, id, holder[0]), every, every);
        if (task == null) {
            return new Result(false, p.getName() + " 已經離線");
        }
        holder[0] = task;
        mine.put(id, new Effect(regen, task));
        bar(p, name + "回復中（" + fmt(seconds) + " 秒）");
        return new Result(true, p.getName() + " 開始回復" + name + " " + fmt(total) + " 點／" + fmt(seconds) + " 秒（"
                + curve.id() + "，每 " + fmt(every / 20.0) + " 秒，效果 " + id + (old != null ? "，取代舊的" : "") + "）");
    }

    private void finish(UUID uuid, String id, ScheduledTask t) {
        if (t != null) {
            t.cancel();
        }
        Map<String, Effect> mine = effects.get(uuid);
        if (mine != null) {
            Effect e = mine.get(id);
            if (e != null && (t == null || e.task() == t)) {
                mine.remove(id);
            }
            if (mine.isEmpty()) {
                effects.remove(uuid, mine);
            }
        }
    }

    /** 停止效果；id 為 null 時全部停止。回傳停了幾個。 */
    public int stop(Player p, String id) {
        Map<String, Effect> mine = effects.get(p.getUniqueId());
        if (mine == null) {
            return 0;
        }
        int n = 0;
        for (Map.Entry<String, Effect> e : Map.copyOf(mine).entrySet()) {
            if (id == null || e.getKey().equals(id)) {
                e.getValue().task().cancel();
                mine.remove(e.getKey());
                n++;
            }
        }
        if (mine.isEmpty()) {
            effects.remove(p.getUniqueId(), mine);
        }
        return n;
    }

    public String info(Player p) {
        StringBuilder sb = new StringBuilder(p.getName()).append("：");
        sb.append(meters.apply(p).map(x -> name + " " + fmt(x.current()) + "/" + fmt(x.max())).orElse(unavailable.trim()));
        Map<String, Effect> mine = effects.get(p.getUniqueId());
        if (mine != null && !mine.isEmpty()) {
            sb.append("；回復中：");
            mine.forEach((k, v) -> sb.append(k).append(' ').append(fmt(v.regen().given())).append('/')
                    .append(fmt(v.regen().total())).append("（").append(v.regen().curve().id()).append("）　"));
        }
        return sb.toString().trim();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        stop(event.getPlayer(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        stop(event.getPlayer(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent event) {
        stop(event.getPlayer(), null);
    }

    static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.1f", v);
    }
}
