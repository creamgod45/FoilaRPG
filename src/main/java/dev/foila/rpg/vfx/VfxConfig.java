package dev.foila.rpg.vfx;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * vfx.yml 的內容（技能的粒子與音效）。只做解析與合併，不碰伺服器物件，方便測試；
 * 粒子名稱的檢查與實際播放在 {@link VfxService}。
 *
 * <p>每個技能套一個風格（style），風格定義各階段（施放、範圍提示、軌跡、命中、暴擊…）的圖層與音效；
 * 技能可以整段取代某個階段，或用 add 在風格上多加圖層。
 */
public record VfxConfig(boolean enabled, Quality quality, double viewDistance, int softBudget, int hardBudget,
                        int maxPointsPerLayer, boolean displayEntities, int maxDisplays, String defaultStyle,
                        Map<String, String> tagStyles, Map<String, String> classStyles,
                        Map<String, Map<Phase, Effect>> styles, Map<String, SkillVfx> skills) {

    public static final int CONFIG_VERSION = 1;

    /** 停用（設定讀不到時用）。 */
    public static final VfxConfig DISABLED = new VfxConfig(false, Quality.HIGH, 32, 0, 0, 0, false, 0, "",
            Map.of(), Map.of(), Map.of(), Map.of());

    public VfxConfig {
        tagStyles = Map.copyOf(tagStyles);
        classStyles = Map.copyOf(classStyles);
        styles = Map.copyOf(styles);
        skills = Map.copyOf(skills);
    }

    /** 品質等級：粒子數量與點數的倍率；低品質不產生展示實體，動畫隔一刻才畫一次。 */
    public enum Quality {
        LOW(0.35, 0.5, 2),
        MEDIUM(0.65, 0.75, 1),
        HIGH(1.0, 1.0, 1);

        public final double countScale;
        public final double pointScale;
        public final int animationStep;

        Quality(double countScale, double pointScale, int animationStep) {
            this.countScale = countScale;
            this.pointScale = pointScale;
            this.animationStep = animationStep;
        }

        static Quality parse(String raw) {
            return switch (raw == null ? "high" : raw.trim().toLowerCase(Locale.ROOT)) {
                case "low" -> LOW;
                case "medium", "mid" -> MEDIUM;
                case "high" -> HIGH;
                default -> throw new IllegalArgumentException("quality 只能是 low、medium、high：" + raw);
            };
        }
    }

    /** 技能特效的階段。 */
    public enum Phase {
        /** 施放瞬間，在施法者腳下。 */
        CAST(false),
        /** 範圍提示：範圍技能畫出半徑或扇形；區域技能在延遲期間顯示落點。 */
        TELEGRAPH(false),
        /** 軌跡：單體技能從眼睛到目標的光束、箭矢與衝刺的拖尾。 */
        TRAIL(false),
        /** 命中，在目標身體中心。 */
        HIT(true),
        /** 暴擊時在命中之外再加的效果。 */
        CRIT(true),
        /** 被閃避。 */
        MISS(true),
        /** 治療、增益、淨化落在隊友（含自己）身上。 */
        ALLY(true),
        /** 負面效果或嘲諷落在敵人身上。 */
        DEBUFF(true),
        /** 區域效果每次觸發。 */
        PULSE(false),
        /** 區域效果最後一次觸發。 */
        END(false);

        /** 重要的階段在預算吃緊時仍可使用上限較高的那一份預算（讓玩家至少看得出有沒有打中）。 */
        public final boolean important;

        Phase(boolean important) {
            this.important = important;
        }

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** 圖層形狀。 */
    public enum Shape {
        /** 一次噴出 count 顆，在 spread 範圍內散開。 */
        BURST,
        /** 半徑 radius 的圓環，points 個點。 */
        RING,
        /** 半徑內隨機散布 points 個點。 */
        CIRCLE,
        /** 繞著中心往上轉的螺旋（高度 height、turns 圈）。 */
        SPIRAL,
        /** 垂直的柱子（高度 height）。 */
        COLUMN,
        /** 從起點到終點的線（每格 density 個點），用在單體技能的光束。 */
        LINE,
        /** 施法者前方 angle 度的弧線與兩側邊線（扇形範圍）。 */
        ARC,
        /** 球面 points 個點。 */
        SPHERE,
        /** 從 height 高處往下掉的一團粒子（需要 ticks，隨時間下降）。 */
        FALL,
        /** 從地面升起的方塊柱（展示實體，只在高品質且 display-entities 開啟時產生）。 */
        PILLARS;

        static Shape parse(String raw) {
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("未知的形狀：" + raw
                        + "（burst、ring、circle、spiral、column、line、arc、sphere、fall、pillars）");
            }
        }
    }

    /**
     * 一個圖層。radius 為負數代表 auto（用技能本身的半徑；沒有時用 1）。
     *
     * @param particle 原版粒子 id（例如 flame、dust、end_rod）
     * @param count    每個點噴幾顆（burst 是總數）
     * @param points   環、圓、螺旋、球的點數；柱子的方塊數
     * @param density  線與柱子每格幾個點
     * @param scale    auto 半徑的倍率
     * @param y        相對錨點的高度
     * @param spread   每個點的隨機偏移
     * @param speed    粒子速度（原版的 extra）
     * @param color    dust 類粒子的顏色 #RRGGBB；colorTo 為漸層的結束顏色（dust_color_transition）
     * @param block    block、falling_dust、dust_pillar、item 類粒子與 pillars 用的方塊或物品
     * @param ticks    動畫長度（刻）；1 代表只畫一次
     * @param grow     動畫期間半徑從 0 長到 radius（衝擊波）
     */
    public record Layer(Shape shape, String particle, int count, int points, double density, double radius,
                        double scale, double height, double y, double spread, double speed, Integer color,
                        Integer colorTo, float size, String block, int ticks, boolean grow, double turns,
                        double angle) {

        public boolean autoRadius() {
            return radius < 0;
        }
    }

    /** 音效：原版或材質包的音效 id。 */
    public record SoundSpec(String key, float volume, float pitch) {
    }

    /** 一個階段的圖層與音效。 */
    public record Effect(List<Layer> layers, List<SoundSpec> sounds) {
        public static final Effect EMPTY = new Effect(List.of(), List.of());

        public Effect {
            layers = List.copyOf(layers);
            sounds = List.copyOf(sounds);
        }

        public boolean isEmpty() {
            return layers.isEmpty() && sounds.isEmpty();
        }

        Effect plus(Effect other) {
            if (other == null || other.isEmpty()) {
                return this;
            }
            List<Layer> l = new ArrayList<>(layers);
            l.addAll(other.layers);
            List<SoundSpec> s = new ArrayList<>(sounds);
            s.addAll(other.sounds);
            return new Effect(l, s);
        }
    }

    /** 技能的設定：風格、整段取代的階段、額外加上的圖層。 */
    public record SkillVfx(String style, Map<Phase, Effect> replace, Map<Phase, Effect> add) {
        public SkillVfx {
            replace = Map.copyOf(replace);
            add = Map.copyOf(add);
        }
    }

    // ---- 合併 ----

    /** 技能沒有設定時，依標籤、職業、預設風格挑一個。 */
    public String styleFor(String skillId, Collection<String> tags, Collection<String> lineage) {
        SkillVfx s = skills.get(skillId);
        if (s != null && s.style() != null && styles.containsKey(s.style())) {
            return s.style();
        }
        for (String t : tags) {
            String st = tagStyles.get(t);
            if (st != null && styles.containsKey(st)) {
                return st;
            }
        }
        for (String c : lineage) {
            String st = classStyles.get(c);
            if (st != null && styles.containsKey(st)) {
                return st;
            }
        }
        return defaultStyle;
    }

    /** 技能最終的各階段效果。 */
    public Map<Phase, Effect> resolve(String skillId, Collection<String> tags, Collection<String> lineage) {
        Map<Phase, Effect> base = styles.getOrDefault(styleFor(skillId, tags, lineage), Map.of());
        SkillVfx s = skills.get(skillId);
        Map<Phase, Effect> out = new EnumMap<>(Phase.class);
        for (Phase p : Phase.values()) {
            Effect e = s != null && s.replace().containsKey(p) ? s.replace().get(p) : base.getOrDefault(p, Effect.EMPTY);
            if (s != null) {
                e = e.plus(s.add().get(p));
            }
            if (!e.isEmpty()) {
                out.put(p, e);
            }
        }
        return out;
    }

    // ---- 載入 ----

    /**
     * 讀取設定。單一圖層或技能寫錯只記在 problems 並略過，不會讓整個特效系統停用。
     */
    public static VfxConfig load(ConfigurationSection root, List<String> problems) {
        ConfigurationSection g = root.getConfigurationSection("settings");
        if (g == null) {
            g = root.createSection("settings");
        }
        boolean enabled = g.getBoolean("enabled", true);
        Quality quality;
        try {
            quality = Quality.parse(g.getString("quality", "high"));
        } catch (IllegalArgumentException ex) {
            problems.add(ex.getMessage());
            quality = Quality.HIGH;
        }
        double view = clamp(g.getDouble("view-distance", 32), 8, 96);
        int soft = Math.max(100, g.getInt("budget.per-tick", 2000));
        int hard = Math.max(soft, g.getInt("budget.per-tick-important", 3000));
        int maxPoints = Math.max(8, g.getInt("max-points-per-layer", 96));
        boolean displays = g.getBoolean("display-entities", true);
        int maxDisplays = Math.max(0, g.getInt("max-display-entities", 160));
        String defaultStyle = root.getString("default-style", "steel");

        Map<String, Map<Phase, Effect>> styles = new LinkedHashMap<>();
        ConfigurationSection st = root.getConfigurationSection("styles");
        if (st != null) {
            for (String name : st.getKeys(false)) {
                ConfigurationSection sec = st.getConfigurationSection(name);
                if (sec == null) {
                    problems.add("風格 " + name + " 不是區段");
                    continue;
                }
                styles.put(name, phases(sec, "風格 " + name, problems));
            }
        }
        if (!styles.containsKey(defaultStyle)) {
            problems.add("default-style " + defaultStyle + " 不存在");
        }
        Map<String, String> tagStyles = stringMap(root.getConfigurationSection("tag-styles"), styles.keySet(),
                "tag-styles", problems);
        Map<String, String> classStyles = stringMap(root.getConfigurationSection("class-styles"), styles.keySet(),
                "class-styles", problems);

        Map<String, SkillVfx> skills = new LinkedHashMap<>();
        ConfigurationSection sk = root.getConfigurationSection("skills");
        if (sk != null) {
            for (String id : sk.getKeys(false)) {
                ConfigurationSection sec = sk.getConfigurationSection(id);
                if (sec == null) {
                    // 只寫風格名稱的簡寫：fireball: fire
                    String style = sk.getString(id);
                    if (style != null && !styles.containsKey(style)) {
                        problems.add("技能 " + id + " 的風格 " + style + " 不存在");
                    }
                    skills.put(id, new SkillVfx(style, Map.of(), Map.of()));
                    continue;
                }
                String style = sec.getString("style");
                if (style != null && !styles.containsKey(style)) {
                    problems.add("技能 " + id + " 的風格 " + style + " 不存在");
                }
                Map<Phase, Effect> replace = phases(sec, "技能 " + id, problems);
                ConfigurationSection add = sec.getConfigurationSection("add");
                Map<Phase, Effect> extra = add == null ? Map.of() : phases(add, "技能 " + id + " 的 add", problems);
                skills.put(id, new SkillVfx(style, replace, extra));
            }
        }
        return new VfxConfig(enabled, quality, view, soft, hard, maxPoints, displays, maxDisplays, defaultStyle,
                tagStyles, classStyles, styles, skills);
    }

    private static Map<String, String> stringMap(ConfigurationSection sec, Set<String> styles, String where,
                                                 List<String> problems) {
        Map<String, String> out = new LinkedHashMap<>();
        if (sec == null) {
            return out;
        }
        for (String k : sec.getKeys(false)) {
            String v = sec.getString(k);
            if (v == null || !styles.contains(v)) {
                problems.add(where + "." + k + " 的風格 " + v + " 不存在");
                continue;
            }
            out.put(k.toLowerCase(Locale.ROOT), v);
        }
        return out;
    }

    private static Map<Phase, Effect> phases(ConfigurationSection sec, String where, List<String> problems) {
        Map<Phase, Effect> out = new EnumMap<>(Phase.class);
        for (Phase p : Phase.values()) {
            if (!sec.contains(p.key())) {
                continue;
            }
            String at = where + " 的 " + p.key();
            List<Layer> layers = new ArrayList<>();
            List<SoundSpec> sounds = new ArrayList<>();
            ConfigurationSection ps = sec.getConfigurationSection(p.key());
            List<Map<?, ?>> raw;
            if (ps != null) {
                raw = ps.getMapList("layers");
                for (String s : ps.getStringList("sound")) {
                    SoundSpec spec = sound(s, at, problems);
                    if (spec != null) {
                        sounds.add(spec);
                    }
                }
            } else {
                // 簡寫：階段直接寫成圖層清單
                raw = sec.getMapList(p.key());
            }
            for (int i = 0; i < raw.size(); i++) {
                try {
                    layers.add(layer(raw.get(i)));
                } catch (IllegalArgumentException ex) {
                    problems.add(at + " 第 " + (i + 1) + " 個圖層：" + ex.getMessage());
                }
            }
            out.put(p, new Effect(layers, sounds));
        }
        return out;
    }

    static SoundSpec sound(String raw, String where, List<String> problems) {
        String[] parts = raw.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return null;
        }
        try {
            float vol = parts.length > 1 ? Float.parseFloat(parts[1]) : 1f;
            float pitch = parts.length > 2 ? Float.parseFloat(parts[2]) : 1f;
            return new SoundSpec(parts[0].toLowerCase(Locale.ROOT), Math.max(0f, Math.min(4f, vol)),
                    Math.max(0.5f, Math.min(2f, pitch)));
        } catch (NumberFormatException ex) {
            problems.add(where + " 的音效格式要寫「id 音量 音高」：" + raw);
            return null;
        }
    }

    static Layer layer(Map<?, ?> m) {
        Object shapeRaw = m.get("shape");
        if (shapeRaw == null) {
            throw new IllegalArgumentException("缺少 shape");
        }
        Shape shape = Shape.parse(String.valueOf(shapeRaw));
        Object particleRaw = m.get("particle");
        if (particleRaw == null && shape != Shape.PILLARS) {
            throw new IllegalArgumentException("缺少 particle");
        }
        String particle = particleRaw == null ? "" : String.valueOf(particleRaw).trim().toLowerCase(Locale.ROOT);
        if (particle.startsWith("minecraft:")) {
            particle = particle.substring("minecraft:".length());
        }
        double radius;
        Object r = m.get("radius");
        if (r == null || "auto".equalsIgnoreCase(String.valueOf(r))) {
            radius = -1;
        } else {
            radius = clamp(num(r, "radius"), 0, 32);
        }
        int defaultCount = shape == Shape.BURST || shape == Shape.FALL ? 10 : 1;
        int defaultPoints = shape == Shape.PILLARS ? 6 : 24;
        return new Layer(shape, particle,
                (int) clamp(num(opt(m, "count", defaultCount), "count"), 1, 200),
                (int) clamp(num(opt(m, "points", defaultPoints), "points"), 1, 256),
                clamp(num(opt(m, "density", 3), "density"), 0.25, 10),
                radius,
                clamp(num(opt(m, "scale", 1), "scale"), 0.05, 4),
                clamp(num(opt(m, "height", 2), "height"), 0, 32),
                clamp(num(opt(m, "y", 0), "y"), -4, 32),
                clamp(num(opt(m, "spread", shape == Shape.BURST || shape == Shape.FALL ? 0.3 : 0), "spread"), 0, 8),
                clamp(num(opt(m, "speed", 0), "speed"), 0, 4),
                color(m.get("color")),
                color(m.get("color-to")),
                (float) clamp(num(opt(m, "size", 1), "size"), 0.1, 4),
                m.get("block") == null ? null : String.valueOf(m.get("block")).trim().toLowerCase(Locale.ROOT),
                (int) clamp(num(opt(m, "ticks", shape == Shape.FALL ? 20 : 1), "ticks"), 1, 200),
                Boolean.parseBoolean(String.valueOf(opt(m, "grow", false))),
                clamp(num(opt(m, "turns", 2), "turns"), 0.25, 12),
                clamp(num(opt(m, "angle", 90), "angle"), 10, 360));
    }

    private static Object opt(Map<?, ?> m, String key, Object fallback) {
        Object v = m.get(key);
        return v == null ? fallback : v;
    }

    static Integer color(Object raw) {
        if (raw == null) {
            return null;
        }
        String s = String.valueOf(raw).trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        if (!s.matches("[0-9a-fA-F]{6}")) {
            throw new IllegalArgumentException("顏色要寫成 #RRGGBB：" + raw);
        }
        return Integer.parseInt(s, 16);
    }

    private static double num(Object raw, String key) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " 要是數字：" + raw);
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
