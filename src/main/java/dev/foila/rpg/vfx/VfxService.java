package dev.foila.rpg.vfx;

import com.destroystokyo.paper.ParticleBuilder;
import dev.foila.rpg.core.ActiveSkill;
import dev.foila.rpg.core.SkillEffect;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.vfx.VfxConfig.Effect;
import dev.foila.rpg.vfx.VfxConfig.Layer;
import dev.foila.rpg.vfx.VfxConfig.Phase;
import dev.foila.rpg.vfx.VfxConfig.Quality;
import dev.foila.rpg.vfx.VfxConfig.Shape;
import dev.foila.rpg.vfx.VfxConfig.SoundSpec;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Registry;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * 技能特效（粒子、音效、展示實體）。
 *
 * <p>Folia 規則：
 * <ul>
 *   <li>每個呼叫都在「特效位置所屬的區域執行緒」上畫：施放與光束在施法者執行緒、命中在目標執行緒、
 *       區域效果在 RegionScheduler 上、拖尾排在被跟隨實體自己的 EntityScheduler 上。</li>
 *   <li>收到粒子的玩家只找特效位置 view-distance 格內（只查目前區域，查不到就不畫），選了「只看自己」的玩家略過別人的技能。</li>
 *   <li>全伺服器共用每刻預算（{@link ParticleBudget}）；展示實體有總數上限且不存檔，到時自動移除。</li>
 * </ul>
 */
public final class VfxService {

    public static final String FILE = "vfx.yml";
    /** 同時進行中的動畫上限（每個是一個很短的排程工作）。 */
    private static final int MAX_ANIMATIONS = 800;

    /** 技能的範圍形狀（給範圍提示用）。 */
    public record Geometry(double radius, boolean cone) {
        public static final Geometry NONE = new Geometry(0, false);
    }

    private record Resolved(Particle particle, Object data, BlockData block) {
    }

    /** 一次繪製的位置資訊。 */
    private record Ctx(World world, Location anchor, Vector dir, Location from, Location to, double autoRadius,
                       boolean cone, UUID owner, Entity follow, int ticksOverride) {
        Ctx at(Location a) {
            return new Ctx(world, a, dir, from, to, autoRadius, cone, owner, follow, ticksOverride);
        }
    }

    private record Runtime(VfxConfig cfg, Map<Layer, Resolved> resolved) {
    }

    private final Plugin plugin;
    private final Logger log;
    private final File file;
    private final NamespacedKey arrowKey;
    private final NamespacedKey viewKey;
    private final ParticleBudget budget = new ParticleBudget(2000, 3000);
    private final Set<UUID> ownOnly = ConcurrentHashMap.newKeySet();
    private final Map<String, Map<Phase, Effect>> fxCache = new ConcurrentHashMap<>();
    private final AtomicInteger displays = new AtomicInteger();
    private final AtomicInteger animations = new AtomicInteger();
    private volatile Runtime rt = new Runtime(VfxConfig.DISABLED, Map.of());

    public VfxService(Plugin plugin, Logger log) {
        this.plugin = plugin;
        this.log = log;
        this.file = new File(plugin.getDataFolder(), FILE);
        this.arrowKey = new NamespacedKey(plugin, "vfx_skill");
        this.viewKey = new NamespacedKey(plugin, "vfx_view");
    }

    // ---- 設定 ----

    /** 讀取（或重新讀取）vfx.yml。回傳問題清單；有問題的圖層會略過，其他照常運作。 */
    public List<String> reload() {
        List<String> problems = new ArrayList<>();
        VfxConfig cfg;
        try {
            cfg = VfxConfig.load(YamlConfiguration.loadConfiguration(file), problems);
        } catch (RuntimeException ex) {
            problems.add("讀取 " + FILE + " 失敗：" + ex.getMessage());
            cfg = VfxConfig.DISABLED;
        }
        Map<Layer, Resolved> resolved = new HashMap<>();
        for (Map.Entry<String, Map<Phase, Effect>> st : cfg.styles().entrySet()) {
            resolveAll(st.getValue(), "風格 " + st.getKey(), resolved, problems);
        }
        for (Map.Entry<String, VfxConfig.SkillVfx> sk : cfg.skills().entrySet()) {
            resolveAll(sk.getValue().replace(), "技能 " + sk.getKey(), resolved, problems);
            resolveAll(sk.getValue().add(), "技能 " + sk.getKey(), resolved, problems);
        }
        budget.set(cfg.softBudget(), cfg.hardBudget());
        fxCache.clear();
        rt = new Runtime(cfg, Map.copyOf(resolved));
        for (String p : problems) {
            log.warning("[特效] " + p);
        }
        log.info("[特效] " + (cfg.enabled() ? "已啟用" : "已停用") + "，品質 " + cfg.quality().name().toLowerCase()
                + "，風格 " + cfg.styles().size() + " 個，技能設定 " + cfg.skills().size() + " 個"
                + (problems.isEmpty() ? "" : "，" + problems.size() + " 個問題（見上方）"));
        return problems;
    }

    public VfxConfig config() {
        return rt.cfg();
    }

    public boolean enabled() {
        return rt.cfg().enabled();
    }

    public ParticleBudget budget() {
        return budget;
    }

    public int activeDisplays() {
        return displays.get();
    }

    public int activeAnimations() {
        return animations.get();
    }

    /** 改品質並寫回 vfx.yml。 */
    public void setQuality(Quality q) throws java.io.IOException {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        y.set("settings.quality", q.name().toLowerCase());
        y.save(file);
        reload();
    }

    /** 開關整個特效系統並寫回 vfx.yml。 */
    public void setEnabled(boolean on) throws java.io.IOException {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        y.set("settings.enabled", on);
        y.save(file);
        reload();
    }

    private void resolveAll(Map<Phase, Effect> phases, String where, Map<Layer, Resolved> out, List<String> problems) {
        for (Map.Entry<Phase, Effect> e : phases.entrySet()) {
            for (Layer l : e.getValue().layers()) {
                if (out.containsKey(l)) {
                    continue;
                }
                try {
                    out.put(l, resolve(l));
                } catch (IllegalArgumentException ex) {
                    problems.add(where + " 的 " + e.getKey().key() + "：" + ex.getMessage());
                }
            }
        }
    }

    private static Resolved resolve(Layer l) {
        BlockData block = null;
        Material mat = null;
        if (l.block() != null) {
            mat = Material.matchMaterial(l.block());
            if (mat == null) {
                throw new IllegalArgumentException("找不到方塊或物品 " + l.block());
            }
        }
        if (l.shape() == Shape.PILLARS) {
            Material m = mat == null ? Material.STONE : mat;
            if (!m.isBlock()) {
                throw new IllegalArgumentException("pillars 要用方塊：" + l.block());
            }
            return new Resolved(null, null, m.createBlockData());
        }
        Particle p = Registry.PARTICLE_TYPE.get(NamespacedKey.minecraft(l.particle()));
        if (p == null) {
            throw new IllegalArgumentException("找不到粒子 " + l.particle());
        }
        Color c1 = Color.fromRGB(l.color() == null ? 0xFFFFFF : l.color());
        Color c2 = l.colorTo() == null ? c1 : Color.fromRGB(l.colorTo());
        Class<?> dt = p.getDataType();
        Object data;
        if (dt == Void.class) {
            data = null;
        } else if (dt == Particle.DustTransition.class) {
            data = new Particle.DustTransition(c1, c2, l.size());
        } else if (dt == Particle.DustOptions.class) {
            data = new Particle.DustOptions(c1, l.size());
        } else if (dt == Color.class) {
            data = c1;
        } else if (BlockData.class.isAssignableFrom(dt)) {
            Material m = mat == null ? Material.DIRT : mat;
            if (!m.isBlock()) {
                throw new IllegalArgumentException("粒子 " + l.particle() + " 要用方塊：" + l.block());
            }
            data = m.createBlockData();
        } else if (dt == ItemStack.class) {
            data = new ItemStack(mat == null ? Material.STICK : mat);
        } else if (dt == Float.class) {
            data = 0f;
        } else if (dt == Integer.class) {
            data = 0;
        } else {
            throw new IllegalArgumentException("粒子 " + l.particle() + " 需要的資料類型 " + dt.getSimpleName()
                    + " 還不支援，請換一種粒子");
        }
        return new Resolved(p, data, null);
    }

    // ---- 玩家的觀看設定 ----

    /** 玩家上線：讀取「只看自己」設定（在玩家的執行緒上呼叫）。 */
    public void onJoin(Player p) {
        String v = p.getPersistentDataContainer().get(viewKey, PersistentDataType.STRING);
        if ("own".equals(v)) {
            ownOnly.add(p.getUniqueId());
        } else {
            ownOnly.remove(p.getUniqueId());
        }
    }

    public void onQuit(UUID id) {
        ownOnly.remove(id);
    }

    public boolean ownOnly(UUID id) {
        return ownOnly.contains(id);
    }

    /** 設定玩家只看自己的技能特效（true）或看全部（false）。在玩家的執行緒上呼叫。 */
    public void setOwnOnly(Player p, boolean own) {
        if (own) {
            ownOnly.add(p.getUniqueId());
            p.getPersistentDataContainer().set(viewKey, PersistentDataType.STRING, "own");
        } else {
            ownOnly.remove(p.getUniqueId());
            p.getPersistentDataContainer().remove(viewKey);
        }
    }

    // ---- 技能用的入口 ----

    /** 技能的範圍：第一個範圍型效果的半徑（扇形或圓形）。 */
    public static Geometry geometry(ActiveSkill active) {
        for (SkillEffect e : active.effects()) {
            Geometry g = switch (e) {
                case SkillEffect.Damage d -> areaOf(d.target(), d.radius());
                case SkillEffect.Potion p -> areaOf(p.target(), p.radius());
                case SkillEffect.Heal h -> areaOf(h.target(), h.radius());
                case SkillEffect.Buff b -> areaOf(b.target(), b.radius());
                case SkillEffect.Cleanse c -> areaOf(c.target(), c.radius());
                case SkillEffect.Taunt t -> new Geometry(t.radius(), false);
                default -> Geometry.NONE;
            };
            if (g.radius() > 0) {
                return g;
            }
        }
        return Geometry.NONE;
    }

    private static Geometry areaOf(SkillEffect.Target t, double radius) {
        return switch (t) {
            case AREA, ALLIES -> new Geometry(radius, false);
            case CONE -> new Geometry(radius, true);
            default -> Geometry.NONE;
        };
    }

    private Map<Phase, Effect> fx(SkillTree.Skill skill) {
        return fxCache.computeIfAbsent(skill.id(), id -> rt.cfg().resolve(id,
                skill.active() == null ? Set.of() : skill.active().tags(), List.of(skill.classId())));
    }

    /** 施放：施法者腳下的施放特效與範圍提示。在施法者的執行緒上呼叫。 */
    public void cast(Player caster, SkillTree.Skill skill) {
        if (!enabled()) {
            return;
        }
        Map<Phase, Effect> fx = fx(skill);
        Location at = caster.getLocation();
        Vector dir = flat(at.getDirection());
        Geometry g = skill.active() == null ? Geometry.NONE : geometry(skill.active());
        Ctx c = new Ctx(at.getWorld(), at, dir, null, null, g.radius(), g.cone(), caster.getUniqueId(), null, 0);
        render(fx, Phase.CAST, c);
        if (g.radius() > 0) {
            render(fx, Phase.TELEGRAPH, c);
        }
    }

    /** 單體技能的光束：從眼睛到 to（目標或射程盡頭）。在施法者的執行緒上呼叫。 */
    public void beam(Player caster, SkillTree.Skill skill, Location to) {
        if (!enabled()) {
            return;
        }
        Location eye = caster.getEyeLocation();
        Location from = eye.clone().add(eye.getDirection().normalize().multiply(0.6)).add(0, -0.25, 0);
        Ctx c = new Ctx(eye.getWorld(), from, flat(eye.getDirection()), from, to, 1, false, caster.getUniqueId(),
                null, 0);
        render(fx(skill), Phase.TRAIL, c);
    }

    /** 命中（暴擊時再加暴擊特效）。在目標的執行緒上呼叫。 */
    public void hit(SkillTree.Skill skill, UUID owner, LivingEntity target, boolean crit) {
        if (!enabled()) {
            return;
        }
        Map<Phase, Effect> fx = fx(skill);
        Ctx c = onEntity(target, owner, true);
        render(fx, Phase.HIT, c);
        if (crit) {
            render(fx, Phase.CRIT, c);
        }
    }

    /** 被閃避。在目標的執行緒上呼叫。 */
    public void miss(SkillTree.Skill skill, UUID owner, LivingEntity target) {
        if (enabled()) {
            render(fx(skill), Phase.MISS, onEntity(target, owner, true));
        }
    }

    /** 治療、增益、淨化落在隊友身上。在隊友的執行緒上呼叫（或與隊友同一區域）。 */
    public void ally(SkillTree.Skill skill, UUID owner, LivingEntity ally) {
        if (enabled()) {
            render(fx(skill), Phase.ALLY, onEntity(ally, owner, false));
        }
    }

    /** 負面效果、嘲諷落在敵人身上。在目標的執行緒上呼叫。 */
    public void debuff(SkillTree.Skill skill, UUID owner, LivingEntity target) {
        if (enabled()) {
            render(fx(skill), Phase.DEBUFF, onEntity(target, owner, true));
        }
    }

    /** 衝刺的拖尾：跟著施法者。在施法者的執行緒上呼叫。 */
    public void dash(SkillTree.Skill skill, Player caster) {
        if (!enabled()) {
            return;
        }
        Location at = caster.getLocation();
        render(fx(skill), Phase.TRAIL, new Ctx(at.getWorld(), at, flat(at.getDirection()), null, null, 1, false,
                caster.getUniqueId(), caster, 0));
    }

    /** 技能射出的箭：標記技能（命中時畫命中特效）並加上飛行拖尾。在施法者的執行緒上呼叫。 */
    public void arrow(SkillTree.Skill skill, UUID owner, AbstractArrow arrow) {
        if (!enabled()) {
            return;
        }
        arrow.getPersistentDataContainer().set(arrowKey, PersistentDataType.STRING, skill.id() + "|" + owner);
        Location at = arrow.getLocation();
        render(fx(skill), Phase.TRAIL, new Ctx(at.getWorld(), at, flat(arrow.getVelocity()), null, null, 1, false,
                owner, arrow, 60));
    }

    /** 箭命中（ProjectileHitEvent，在箭的執行緒上）。 */
    public void onProjectileHit(Projectile p, Entity hit, java.util.function.Function<String, SkillTree.Skill> skills) {
        String tag = p.getPersistentDataContainer().get(arrowKey, PersistentDataType.STRING);
        if (tag == null) {
            return;
        }
        p.getPersistentDataContainer().remove(arrowKey);
        if (!enabled()) {
            return;
        }
        int bar = tag.indexOf('|');
        if (bar < 0) {
            return;
        }
        SkillTree.Skill skill = skills.apply(tag.substring(0, bar));
        if (skill == null) {
            return;
        }
        UUID owner;
        try {
            owner = UUID.fromString(tag.substring(bar + 1));
        } catch (IllegalArgumentException ex) {
            return;
        }
        Ctx c = hit instanceof LivingEntity le ? onEntity(le, owner, true)
                : new Ctx(p.getWorld(), p.getLocation(), flat(p.getVelocity()), null, null, 1, false, owner, null, 0);
        render(fx(skill), Phase.HIT, c);
    }

    /**
     * 區域效果放下時：在延遲期間顯示落點（delayTicks 刻）。任何執行緒都可呼叫，會排到該位置的區域執行緒。
     */
    public void zoneStart(SkillTree.Skill skill, UUID owner, Location at, double radius, long delayTicks) {
        if (!enabled()) {
            return;
        }
        Location loc = at.clone();
        Bukkit.getRegionScheduler().run(plugin, loc, t -> render(fx(skill), Phase.TELEGRAPH,
                new Ctx(loc.getWorld(), loc, new Vector(1, 0, 0), null, null, radius, false, owner, null,
                        delayTicks >= 2 ? (int) Math.min(200, delayTicks) : 0)));
    }

    /** 區域效果每次觸發（last 為最後一次）。在該位置的區域執行緒上呼叫。 */
    public void zonePulse(SkillTree.Skill skill, UUID owner, Location at, double radius, boolean last) {
        if (!enabled()) {
            return;
        }
        Map<Phase, Effect> fx = fx(skill);
        Ctx c = new Ctx(at.getWorld(), at, new Vector(1, 0, 0), null, null, radius, false, owner, null, 0);
        render(fx, Phase.PULSE, c);
        if (last) {
            render(fx, Phase.END, c);
        }
    }

    /** 管理員預覽：在自己身上與前方 8 格播完整套特效（不造成任何效果）。在玩家的執行緒上呼叫。 */
    public void preview(Player p, SkillTree.Skill skill) {
        Map<Phase, Effect> fx = fx(skill);
        Location at = p.getLocation();
        Vector dir = flat(at.getDirection());
        Geometry g = skill.active() == null ? Geometry.NONE : geometry(skill.active());
        UUID id = p.getUniqueId();
        Ctx c = new Ctx(at.getWorld(), at, dir, null, null, g.radius(), g.cone(), id, null, 0);
        render(fx, Phase.CAST, c);
        render(fx, Phase.TELEGRAPH, new Ctx(at.getWorld(), at, dir, null, null, g.radius() > 0 ? g.radius() : 3,
                g.cone(), id, null, 0));
        Location eye = p.getEyeLocation();
        Location target = eye.clone().add(eye.getDirection().normalize().multiply(8));
        Location from = eye.clone().add(eye.getDirection().normalize().multiply(0.6)).add(0, -0.25, 0);
        render(fx, Phase.TRAIL, new Ctx(at.getWorld(), from, dir, from, target, 1, false, id, null, 0));
        Ctx onTarget = new Ctx(at.getWorld(), target, dir, null, null, 1, false, id, null, 0);
        render(fx, Phase.HIT, onTarget);
        render(fx, Phase.CRIT, onTarget);
        render(fx, Phase.DEBUFF, onTarget);
        render(fx, Phase.ALLY, new Ctx(at.getWorld(), at, dir, null, null, 1, false, id, null, 0));
        Location ground = target.clone();
        ground.setY(at.getY());
        double zr = g.radius() > 0 ? g.radius() : 4;
        render(fx, Phase.TELEGRAPH, new Ctx(at.getWorld(), ground, dir, null, null, zr, false, id, null, 20));
        Bukkit.getRegionScheduler().runDelayed(plugin, ground, t -> zonePulse(skill, id, ground, zr, true), 22L);
    }

    // ---- 繪製 ----

    private Ctx onEntity(LivingEntity e, UUID owner, boolean center) {
        Location at = e.getLocation();
        if (center) {
            at.add(0, e.getHeight() * 0.55, 0);
        }
        return new Ctx(at.getWorld(), at, flat(at.getDirection()), null, null, Math.max(0.6, e.getWidth()), false,
                owner, null, 0);
    }

    private void render(Map<Phase, Effect> fx, Phase phase, Ctx c) {
        Effect e = fx.get(phase);
        if (e == null || c.world() == null) {
            return;
        }
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (SoundSpec s : e.sounds()) {
            float pitch = (float) Math.max(0.5, Math.min(2.0, s.pitch() + (rnd.nextDouble() - 0.5) * 0.08));
            c.world().playSound(c.anchor(), s.key(), SoundCategory.PLAYERS, s.volume(), pitch);
        }
        List<Player> receivers = null;
        for (Layer l : e.layers()) {
            try {
                if (l.shape() == Shape.PILLARS) {
                    pillars(l, c);
                } else if (l.ticks() > 1 || c.ticksOverride() > 0 || (c.follow() != null)) {
                    animate(l, c, phase.important);
                } else {
                    if (receivers == null) {
                        receivers = receivers(c.anchor(), c.owner(), c.to() == null ? 0
                                : c.anchor().distance(c.to()) / 2);
                    }
                    draw(l, c, phase.important, 1.0, receivers);
                }
            } catch (RuntimeException ex) {
                log.fine("[特效] 繪製失敗：" + ex);
            }
        }
    }

    private void animate(Layer l, Ctx c, boolean important) {
        if (animations.incrementAndGet() > MAX_ANIMATIONS) {
            animations.decrementAndGet();
            return;
        }
        int total = c.ticksOverride() > 0 ? c.ticksOverride() : l.ticks();
        int step = Math.max(rt.cfg().quality().animationStep, total > 60 ? 2 : 1);
        int[] k = {0};
        AtomicBoolean done = new AtomicBoolean();
        Runnable finish = () -> {
            if (done.compareAndSet(false, true)) {
                animations.decrementAndGet();
            }
        };
        Entity follow = c.follow();
        Consumer<ScheduledTask> body = task -> {
            int i = k[0];
            k[0] += step;
            if (i >= total || !enabled()) {
                task.cancel();
                finish.run();
                return;
            }
            Ctx now = c;
            if (follow != null) {
                if (!follow.isValid() || follow instanceof AbstractArrow a && (a.isInBlock() || a.isOnGround())) {
                    task.cancel();
                    finish.run();
                    return;
                }
                now = c.at(follow.getLocation());
            }
            try {
                draw(l, now, important, (i + 1) / (double) total, receivers(now.anchor(), c.owner(), 0));
            } catch (RuntimeException ex) {
                task.cancel();
                finish.run();
            }
        };
        if (follow != null) {
            ScheduledTask t = follow.getScheduler().runAtFixedRate(plugin, body, finish, 1L, step);
            if (t == null) {
                finish.run();
            }
        } else {
            Bukkit.getRegionScheduler().runAtFixedRate(plugin, c.anchor(), body, 1L, step);
        }
    }

    private List<Player> receivers(Location at, UUID owner, double extra) {
        Collection<Player> near;
        try {
            near = at.getWorld().getNearbyPlayers(at, rt.cfg().viewDistance() + extra);
        } catch (RuntimeException ex) {
            return List.of();
        }
        if (near.isEmpty()) {
            return List.of();
        }
        List<Player> out = new ArrayList<>(near.size());
        for (Player p : near) {
            if (p.getUniqueId().equals(owner) || !ownOnly.contains(p.getUniqueId())) {
                out.add(p);
            }
        }
        return out;
    }

    private void draw(Layer l, Ctx c, boolean important, double progress, List<Player> receivers) {
        if (receivers.isEmpty()) {
            return;
        }
        Runtime r = rt;
        Resolved res = r.resolved().get(l);
        if (res == null || res.particle() == null) {
            return;
        }
        Quality q = r.cfg().quality();
        double radius = radius(l, c);
        if (l.grow()) {
            radius *= Math.max(0.05, progress);
        }
        List<double[]> pts = points(l, c, radius, progress, q, r.cfg().maxPointsPerLayer());
        if (pts.isEmpty() || !budget.tryTake(pts.size() * receivers.size(), important)) {
            return;
        }
        int count = (int) Math.max(1, Math.round(l.count() * q.countScale));
        ParticleBuilder b = new ParticleBuilder(res.particle())
                .count(count)
                .offset(l.spread(), l.spread() * (l.shape() == Shape.BURST ? 1 : 0.5), l.spread())
                .extra(l.speed())
                .receivers(receivers)
                .force(r.cfg().viewDistance() > 32);
        if (res.data() != null) {
            b.data(res.data());
        }
        World w = c.world();
        for (double[] p : pts) {
            b.location(w, p[0], p[1], p[2]).spawn();
        }
    }

    private static double radius(Layer l, Ctx c) {
        if (!l.autoRadius()) {
            return l.radius();
        }
        return (c.autoRadius() > 0 ? c.autoRadius() : 1.0) * l.scale();
    }

    /** 依形狀算出所有點（世界座標）。 */
    static List<double[]> points(Layer l, Ctx c, double r, double progress, Quality q, int maxPoints) {
        Location a = c.anchor();
        double ax = a.getX();
        double ay = a.getY() + l.y();
        double az = a.getZ();
        int n = (int) Math.max(3, Math.round(l.points() * q.pointScale));
        List<double[]> out = new ArrayList<>();
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        Shape shape = l.shape();
        boolean cone = c.cone() && (shape == Shape.RING || shape == Shape.CIRCLE);
        if (cone) {
            arc(out, ax, ay, az, c.dir(), r, 90, n, shape == Shape.CIRCLE, rnd);
            return cap(out, maxPoints);
        }
        switch (shape) {
            case BURST -> out.add(new double[]{ax, ay, az});
            case RING -> {
                double off = progress * Math.PI;
                for (int i = 0; i < n; i++) {
                    double ang = off + 2 * Math.PI * i / n;
                    out.add(new double[]{ax + Math.cos(ang) * r, ay, az + Math.sin(ang) * r});
                }
            }
            case CIRCLE -> {
                for (int i = 0; i < n; i++) {
                    double d = r * Math.sqrt(rnd.nextDouble());
                    double ang = rnd.nextDouble() * 2 * Math.PI;
                    out.add(new double[]{ax + Math.cos(ang) * d, ay, az + Math.sin(ang) * d});
                }
            }
            case SPIRAL -> {
                double spin = progress * 2 * Math.PI;
                for (int i = 0; i < n; i++) {
                    double t = n == 1 ? 0 : i / (double) (n - 1);
                    double ang = spin + t * l.turns() * 2 * Math.PI;
                    out.add(new double[]{ax + Math.cos(ang) * r, ay + t * l.height(), az + Math.sin(ang) * r});
                }
            }
            case COLUMN -> {
                int m = (int) Math.max(2, Math.ceil(l.height() * l.density() * q.pointScale));
                for (int i = 0; i < m; i++) {
                    out.add(new double[]{ax, ay + l.height() * i / (m - 1), az});
                }
            }
            case LINE -> {
                Location from = c.from() != null ? c.from() : a;
                Location to = c.to() != null ? c.to() : a.clone().add(c.dir().clone().multiply(r));
                double fx = from.getX();
                double fy = from.getY() + (c.from() != null ? 0 : l.y());
                double fz = from.getZ();
                double dx = to.getX() - fx;
                double dy = to.getY() - fy;
                double dz = to.getZ() - fz;
                double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                int m = (int) Math.max(2, Math.ceil(dist * l.density() * q.pointScale));
                for (int i = 0; i < m; i++) {
                    double t = i / (double) (m - 1);
                    out.add(new double[]{fx + dx * t, fy + dy * t, fz + dz * t});
                }
            }
            case ARC -> arc(out, ax, ay, az, c.dir(), r, l.angle(), n, false, rnd);
            case SPHERE -> {
                double golden = Math.PI * (3 - Math.sqrt(5));
                for (int i = 0; i < n; i++) {
                    double yy = 1 - (i / (double) Math.max(1, n - 1)) * 2;
                    double rad = Math.sqrt(Math.max(0, 1 - yy * yy));
                    double th = golden * i + progress * Math.PI;
                    out.add(new double[]{ax + Math.cos(th) * rad * r, ay + yy * r, az + Math.sin(th) * rad * r});
                }
            }
            case FALL -> out.add(new double[]{ax, ay + l.height() * (1 - progress), az});
            default -> {
            }
        }
        return cap(out, maxPoints);
    }

    private static void arc(List<double[]> out, double ax, double ay, double az, Vector dir, double r, double angle,
                            int n, boolean filled, ThreadLocalRandom rnd) {
        double base = Math.atan2(dir.getZ(), dir.getX());
        double half = Math.toRadians(angle) / 2;
        if (filled) {
            for (int i = 0; i < n; i++) {
                double d = r * Math.sqrt(rnd.nextDouble());
                double ang = base - half + rnd.nextDouble() * 2 * half;
                out.add(new double[]{ax + Math.cos(ang) * d, ay, az + Math.sin(ang) * d});
            }
            return;
        }
        for (int i = 0; i < n; i++) {
            double ang = base - half + 2 * half * i / Math.max(1, n - 1);
            out.add(new double[]{ax + Math.cos(ang) * r, ay, az + Math.sin(ang) * r});
        }
        if (angle < 360) {
            int edge = (int) Math.max(2, Math.ceil(r * 2));
            for (double side : new double[]{base - half, base + half}) {
                for (int i = 1; i < edge; i++) {
                    double d = r * i / edge;
                    out.add(new double[]{ax + Math.cos(side) * d, ay, az + Math.sin(side) * d});
                }
            }
        }
    }

    private static List<double[]> cap(List<double[]> pts, int max) {
        if (pts.size() <= max) {
            return pts;
        }
        List<double[]> out = new ArrayList<>(max);
        double step = pts.size() / (double) max;
        for (int i = 0; i < max; i++) {
            out.add(pts.get((int) (i * step)));
        }
        return out;
    }

    /** 從地面升起再沉下去的方塊柱（展示實體）。只在目前區域擁有的位置產生。 */
    private void pillars(Layer l, Ctx c) {
        Runtime r = rt;
        if (!r.cfg().displayEntities() || r.cfg().quality() != Quality.HIGH) {
            return;
        }
        Resolved res = r.resolved().get(l);
        if (res == null || res.block() == null) {
            return;
        }
        double radius = radius(l, c);
        int n = Math.min(l.points(), 24);
        int life = Math.max(10, l.ticks() > 1 ? l.ticks() : 30);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        World w = c.world();
        for (int i = 0; i < n; i++) {
            double ang = 2 * Math.PI * i / n + rnd.nextDouble() * 0.4;
            double d = radius * (0.55 + rnd.nextDouble() * 0.45);
            Location at = c.anchor().clone().add(Math.cos(ang) * d, l.y(), Math.sin(ang) * d);
            at.setYaw(0);
            at.setPitch(0);
            if (!Bukkit.isOwnedByCurrentRegion(at)) {
                continue;
            }
            if (displays.incrementAndGet() > r.cfg().maxDisplays()) {
                displays.decrementAndGet();
                return;
            }
            float width = (float) (l.size() * (0.7 + rnd.nextDouble() * 0.5));
            float height = (float) (l.height() * (0.6 + rnd.nextDouble() * 0.6));
            Quaternionf tilt = new Quaternionf().rotateY((float) (rnd.nextDouble() * Math.PI))
                    .rotateX((float) ((rnd.nextDouble() - 0.5) * 0.5));
            Transformation down = new Transformation(new Vector3f(-width / 2, -height - 0.2f, -width / 2), tilt,
                    new Vector3f(width, height, width), new Quaternionf());
            Transformation up = new Transformation(new Vector3f(-width / 2, -height * 0.25f, -width / 2), tilt,
                    new Vector3f(width, height, width), new Quaternionf());
            AtomicBoolean released = new AtomicBoolean();
            Runnable release = () -> {
                if (released.compareAndSet(false, true)) {
                    displays.decrementAndGet();
                }
            };
            Consumer<BlockDisplay> init = e -> {
                e.setPersistent(false);
                e.setBlock(res.block());
                e.setTransformation(down);
                e.setBrightness(new Display.Brightness(15, 15));
                e.setViewRange(0.6f);
            };
            BlockDisplay disp;
            try {
                disp = w.spawn(at, BlockDisplay.class, init);
            } catch (RuntimeException ex) {
                release.run();
                continue;
            }
            int delay = 2 + i % 3;
            disp.getScheduler().runDelayed(plugin, t -> {
                disp.setInterpolationDelay(0);
                disp.setInterpolationDuration(3);
                disp.setTransformation(up);
            }, release, delay);
            disp.getScheduler().runDelayed(plugin, t -> {
                disp.setInterpolationDelay(0);
                disp.setInterpolationDuration(6);
                disp.setTransformation(down);
            }, release, Math.max(delay + 4, life - 6));
            ScheduledTask end = disp.getScheduler().runDelayed(plugin, t -> {
                disp.remove();
                release.run();
            }, release, life);
            if (end == null) {
                release.run();
            }
        }
    }

    private static Vector flat(Vector v) {
        Vector d = v.clone().setY(0);
        return d.lengthSquared() < 1e-6 ? new Vector(1, 0, 0) : d.normalize();
    }
}
