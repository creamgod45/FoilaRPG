package dev.foila.rpg.xp;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 職業經驗加成（純邏輯＋存檔，不依賴 Bukkit）。
 *
 * <p>規則：
 * <ul>
 *   <li>每個加成是「多幾成」（例如 ×1.5 = +50%），可以是永久或到某個時間為止（真實時間，離線也照算）。</li>
 *   <li>同一個名稱（id）再給一次 = 取代舊的（倍率、時間都換成新的）；不同名稱的加成相加：
 *       ×1.5（+50%）和 ×2（+100%）同時有效 = ×2.5。永久和限時一樣相加。</li>
 *   <li>總倍率最多 {@code cap}（config.yml 的 xp-boost.max-multiplier，預設 ×5）。</li>
 *   <li>每個加成可以只對某個進度群組（rpg、city）有效，或全部（*）。</li>
 * </ul>
 * 存在 {@code data/xp-boosts.properties}，重開伺服器照樣有效。任何執行緒都可呼叫。
 */
public final class XpBoosts {

    public static final String ALL_GROUPS = "*";

    /** 一個加成。{@code expiresAt} 0 = 永久。 */
    public record Boost(String id, double bonus, long expiresAt, String group) {
        public Boost {
            if (!(bonus > 0) || Double.isInfinite(bonus)) {
                throw new IllegalArgumentException("加成要大於 0");
            }
            group = group == null || group.isBlank() ? ALL_GROUPS : group;
        }

        public boolean permanent() {
            return expiresAt <= 0;
        }

        public boolean active(long now) {
            return permanent() || expiresAt > now;
        }

        public boolean appliesTo(String g) {
            return group.equals(ALL_GROUPS) || group.equals(g);
        }

        /** 顯示用倍率，例如 1.5。 */
        public double multiplier() {
            return 1 + bonus;
        }
    }

    /** 過期的加成（通知用）。 */
    public record Expired(UUID player, Boost boost) {
    }

    private final Path file;
    private final Logger log;
    private final Map<UUID, Map<String, Boost>> boosts = new ConcurrentHashMap<>();

    public XpBoosts(Path file, Logger log) {
        this.file = file;
        this.log = log;
        load();
    }

    /** 加上或取代；回傳被取代的舊加成。 */
    public Optional<Boost> put(UUID player, Boost boost) {
        Boost old = boosts.computeIfAbsent(player, k -> new ConcurrentHashMap<>()).put(boost.id(), boost);
        save();
        return Optional.ofNullable(old);
    }

    public Optional<Boost> remove(UUID player, String id) {
        Map<String, Boost> m = boosts.get(player);
        Boost old = m == null ? null : m.remove(id);
        if (old != null) {
            if (m.isEmpty()) {
                boosts.remove(player, m);
            }
            save();
        }
        return Optional.ofNullable(old);
    }

    /** 這位玩家目前有效的加成（依名稱排序）。 */
    public List<Boost> active(UUID player, long now) {
        Map<String, Boost> m = boosts.get(player);
        if (m == null) {
            return List.of();
        }
        List<Boost> out = new ArrayList<>();
        for (Boost b : m.values()) {
            if (b.active(now)) {
                out.add(b);
            }
        }
        out.sort(Comparator.comparing(Boost::id));
        return out;
    }

    /** 在這個進度群組拿經驗的總倍率（1 = 沒有加成），最多 cap。 */
    public double multiplier(UUID player, String group, long now, double cap) {
        double bonus = 0;
        for (Boost b : active(player, now)) {
            if (b.appliesTo(group)) {
                bonus += b.bonus();
            }
        }
        return Math.min(Math.max(1.0, cap), 1 + bonus);
    }

    /** 移除過期的加成並回傳（給通知用）。 */
    public List<Expired> purgeExpired(long now) {
        List<Expired> out = new ArrayList<>();
        for (Map.Entry<UUID, Map<String, Boost>> e : boosts.entrySet()) {
            for (Boost b : List.copyOf(e.getValue().values())) {
                if (!b.active(now) && e.getValue().remove(b.id(), b)) {
                    out.add(new Expired(e.getKey(), b));
                }
            }
            if (e.getValue().isEmpty()) {
                boosts.remove(e.getKey(), e.getValue());
            }
        }
        if (!out.isEmpty()) {
            save();
        }
        return out;
    }

    // ---- 解析 ----

    /** 倍率「1.5」「x1.5」「×1.5」或加成「+50%」「50%」→ 多幾成（0.5）。只接受大於 ×1、最多 ×100。 */
    public static Optional<Double> parseBonus(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        try {
            double bonus;
            if (s.endsWith("%")) {
                bonus = Double.parseDouble(s.substring(0, s.length() - 1).replace("+", "")) / 100.0;
            } else {
                if (s.startsWith("x") || s.startsWith("×")) {
                    s = s.substring(1);
                }
                bonus = Double.parseDouble(s) - 1;
            }
            return bonus > 0 && bonus <= 99 ? Optional.of(bonus) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    /**
     * 時間「permanent」「perm」「永久」→ 0；「90」「90s」「30m」「2h」「7d」或組合「1h30m」→ 秒數。最多 3650 天。
     */
    public static Optional<Long> parseSeconds(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.equals("permanent") || s.equals("perm") || s.equals("永久") || s.equals("forever")) {
            return Optional.of(0L);
        }
        if (s.matches("\\d+")) {
            long v = Long.parseLong(s);
            return v > 0 && v <= 3650L * 86400 ? Optional.of(v) : Optional.empty();
        }
        if (!s.matches("(\\d+[dhms])+")) {
            return Optional.empty();
        }
        long total = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)([dhms])").matcher(s);
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            total += switch (m.group(2)) {
                case "d" -> n * 86400;
                case "h" -> n * 3600;
                case "m" -> n * 60;
                default -> n;
            };
        }
        return total > 0 && total <= 3650L * 86400 ? Optional.of(total) : Optional.empty();
    }

    /** 秒數 → 「1 天 2 小時」這種寫法。 */
    public static String describeSeconds(long seconds) {
        long s = Math.max(0, seconds);
        long d = s / 86400;
        long h = s % 86400 / 3600;
        long m = s % 3600 / 60;
        long sec = s % 60;
        StringBuilder sb = new StringBuilder();
        if (d > 0) {
            sb.append(d).append(" 天 ");
        }
        if (h > 0) {
            sb.append(h).append(" 小時 ");
        }
        if (m > 0 && d == 0) {
            sb.append(m).append(" 分 ");
        }
        if (sec > 0 && d == 0 && h == 0) {
            sb.append(sec).append(" 秒 ");
        }
        return sb.length() == 0 ? "0 秒" : sb.toString().trim();
    }

    // ---- 存檔 ----

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException ex) {
            log.warning("讀取經驗加成失敗：" + ex.getMessage());
            return;
        }
        for (String k : p.stringPropertyNames()) {
            try {
                int dot = k.indexOf('.');
                UUID u = UUID.fromString(k.substring(0, dot));
                String id = k.substring(dot + 1);
                String[] v = p.getProperty(k).split(";", -1);
                Boost b = new Boost(id, Double.parseDouble(v[0]), Long.parseLong(v[1]), v.length > 2 ? v[2] : ALL_GROUPS);
                boosts.computeIfAbsent(u, x -> new ConcurrentHashMap<>()).put(id, b);
            } catch (RuntimeException ex) {
                log.warning("經驗加成檔有一行讀不出來，略過：" + k);
            }
        }
    }

    private synchronized void save() {
        Properties p = new Properties();
        boosts.forEach((u, m) -> m.forEach((id, b) -> p.setProperty(u + "." + id,
                b.bonus() + ";" + b.expiresAt() + ";" + b.group())));
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                p.store(w, "FoilaRPG xp boosts: uuid.id=bonus;expiresAtMillis(0=permanent);group");
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            log.warning("寫入經驗加成失敗：" + ex.getMessage());
        }
    }
}
