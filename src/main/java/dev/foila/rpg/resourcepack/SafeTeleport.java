package dev.foila.rpg.resourcepack;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 線上推送材質包前，先把玩家送到同一個世界最近的安全點（resourcepack.yml 的 {@code safe-teleport}）。
 * 慢的電腦載入材質包可能卡很久，這段時間玩家沒辦法反應。載入結束後玩家可以在聊天室點一下返回原位置。
 *
 * @param enabled        是否啟用
 * @param onJoin         登入時的推送也要先送去安全點（預設不要：登入點通常就是安全的地方）
 * @param returnSeconds  載入結束後，返回原位置的期限（秒）
 * @param maxLoadSeconds 一直沒收到載入結果時，最多等幾秒就開放返回
 * @param skipRadius     已經在安全點這個距離內就不傳送
 * @param noPoint        世界沒有設定安全點時：spawn（用世界重生點）或 skip（不傳送）
 * @param points         每個世界的安全點
 */
public record SafeTeleport(boolean enabled, boolean onJoin, int returnSeconds, int maxLoadSeconds, double skipRadius,
                           NoPoint noPoint, Map<String, List<Point>> points) {

    /** 世界沒有安全點時的做法。 */
    public enum NoPoint { SPAWN, SKIP }

    /** 一個安全點。 */
    public record Point(double x, double y, double z, float yaw, float pitch) {
        double distanceSquared(double px, double py, double pz) {
            double dx = x - px, dy = y - py, dz = z - pz;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    public static final SafeTeleport DISABLED = new SafeTeleport(false, false, 300, 600, 24, NoPoint.SPAWN, Map.of());

    public SafeTeleport {
        Map<String, List<Point>> copy = new HashMap<>();
        points.forEach((w, list) -> copy.put(w, List.copyOf(list)));
        points = Map.copyOf(copy);
    }

    /** 這個世界設定的安全點中，離玩家最近的一個。 */
    public Optional<Point> nearest(String world, double x, double y, double z) {
        Point best = null;
        double bestD = Double.MAX_VALUE;
        for (Point p : points.getOrDefault(world, List.of())) {
            double d = p.distanceSquared(x, y, z);
            if (d < bestD) {
                bestD = d;
                best = p;
            }
        }
        return Optional.ofNullable(best);
    }

    /** 和安全點的距離在 skip-radius 內（已經在安全區）。 */
    public boolean alreadySafe(Point p, double x, double y, double z) {
        return p.distanceSquared(x, y, z) <= skipRadius * skipRadius;
    }

    /** 讀 {@code safe-teleport} 區段；錯誤加進 problems。區段不存在時用預設（開啟、沒有安全點時用世界重生點）。 */
    static SafeTeleport load(ConfigurationSection root, List<String> problems) {
        ConfigurationSection c = root.getConfigurationSection("safe-teleport");
        if (c == null) {
            return new SafeTeleport(true, false, 300, 600, 24, NoPoint.SPAWN, Map.of());
        }
        int ret = c.getInt("return-seconds", 300);
        if (ret < 10 || ret > 3600) {
            problems.add("safe-teleport.return-seconds 必須在 10 到 3600 之間：" + ret);
        }
        int maxLoad = c.getInt("max-load-seconds", 600);
        if (maxLoad < 30 || maxLoad > 3600) {
            problems.add("safe-teleport.max-load-seconds 必須在 30 到 3600 之間：" + maxLoad);
        }
        double radius = c.getDouble("skip-radius", 24);
        if (radius < 0 || radius > 1000) {
            problems.add("safe-teleport.skip-radius 必須在 0 到 1000 之間：" + radius);
        }
        String np = c.getString("no-point", "spawn").trim().toLowerCase(Locale.ROOT);
        NoPoint noPoint = switch (np) {
            case "spawn" -> NoPoint.SPAWN;
            case "skip" -> NoPoint.SKIP;
            default -> {
                problems.add("safe-teleport.no-point 只能是 spawn 或 skip：" + np);
                yield NoPoint.SPAWN;
            }
        };
        Map<String, List<Point>> points = new HashMap<>();
        ConfigurationSection ps = c.getConfigurationSection("points");
        if (ps != null) {
            for (String world : ps.getKeys(false)) {
                List<Point> list = new ArrayList<>();
                for (String raw : ps.getStringList(world)) {
                    parsePoint(raw).ifPresentOrElse(list::add, () -> problems.add(
                            "safe-teleport.points." + world + " 格式要像 \"100, 64, -20\" 或 \"100, 64, -20, 90, 0\"（x, y, z[, 朝向, 仰角]）：" + raw));
                }
                points.put(world, list);
            }
        }
        return new SafeTeleport(c.getBoolean("enabled", true), c.getBoolean("on-join", false), ret, maxLoad, radius,
                noPoint, points);
    }

    static Optional<Point> parsePoint(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String[] parts = raw.split(",");
        if (parts.length != 3 && parts.length != 5) {
            return Optional.empty();
        }
        try {
            double[] v = new double[5];
            for (int i = 0; i < parts.length; i++) {
                v[i] = Double.parseDouble(parts[i].trim());
                if (!Double.isFinite(v[i])) {
                    return Optional.empty();
                }
            }
            if (v[1] < -2048 || v[1] > 2048) {
                return Optional.empty();
            }
            return Optional.of(new Point(v[0], v[1], v[2], (float) v[3], (float) v[4]));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }
}
