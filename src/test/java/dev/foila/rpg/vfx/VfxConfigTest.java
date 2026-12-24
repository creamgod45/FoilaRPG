package dev.foila.rpg.vfx;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** 內建 vfx.yml 能讀、每個主動技能都有特效、預算規則正確。 */
class VfxConfigTest {

    private static YamlConfiguration resource(String name) throws Exception {
        try (var in = VfxConfigTest.class.getClassLoader().getResourceAsStream(name)) {
            Assertions.assertNotNull(in, "找不到資源 " + name);
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void defaultFileLoadsWithoutProblems() throws Exception {
        List<String> problems = new ArrayList<>();
        VfxConfig cfg = VfxConfig.load(resource("vfx.yml"), problems);
        Assertions.assertEquals(List.of(), problems);
        Assertions.assertTrue(cfg.enabled());
        Assertions.assertEquals(VfxConfig.Quality.HIGH, cfg.quality());
        Assertions.assertEquals(VfxConfig.CONFIG_VERSION, resource("vfx.yml").getInt("config-version"));
        Assertions.assertTrue(cfg.hardBudget() >= cfg.softBudget());
    }

    @Test
    void everyCastableSkillHasItsOwnVisuals() throws Exception {
        VfxConfig cfg = VfxConfig.load(resource("vfx.yml"), new ArrayList<>());
        ConfigurationSection skills = resource("skills.yml").getConfigurationSection("skills");
        Assertions.assertNotNull(skills);
        int castable = 0;
        for (String id : skills.getKeys(false)) {
            String type = skills.getString(id + ".type", "passive");
            if ("passive".equals(type)) {
                continue;
            }
            castable++;
            Assertions.assertTrue(cfg.skills().containsKey(id), "vfx.yml 缺少技能 " + id);
            String cls = skills.getString(id + ".class");
            Map<VfxConfig.Phase, VfxConfig.Effect> fx = cfg.resolve(id,
                    skills.getStringList(id + ".tags"), List.of(cls));
            Assertions.assertTrue(fx.containsKey(VfxConfig.Phase.CAST), id + " 沒有施放特效");
            boolean damaging = skills.getMapList(id + ".effects").stream()
                    .anyMatch(e -> "damage".equals(e.get("type")) || "projectile".equals(e.get("type"))
                            || "zone".equals(e.get("type")));
            if (damaging) {
                Assertions.assertTrue(fx.containsKey(VfxConfig.Phase.HIT) || fx.containsKey(VfxConfig.Phase.PULSE),
                        id + " 會造成傷害但沒有命中特效");
            }
        }
        Assertions.assertTrue(castable >= 40, "主動技能數量不對：" + castable);
    }

    @Test
    void skillOverridesAndAdditionsMerge() throws Exception {
        VfxConfig cfg = VfxConfig.load(resource("vfx.yml"), new ArrayList<>());
        Map<VfxConfig.Phase, VfxConfig.Effect> fireball = cfg.resolve("fireball", Set.of("fire"), List.of("mage"));
        Map<VfxConfig.Phase, VfxConfig.Effect> flameWave = cfg.resolve("flame_wave", Set.of("fire"), List.of("mage"));
        Assertions.assertEquals(flameWave.get(VfxConfig.Phase.HIT).layers().size() + 1,
                fireball.get(VfxConfig.Phase.HIT).layers().size(), "add 應該加在風格後面");
        Map<VfxConfig.Phase, VfxConfig.Effect> sunder = cfg.resolve("sunder", Set.of(), List.of("warrior"));
        Assertions.assertEquals("block", sunder.get(VfxConfig.Phase.DEBUFF).layers().get(0).particle(),
                "直接寫階段名應該整段取代");
        Assertions.assertTrue(cfg.resolve("earthshatter", Set.of(), List.of("warrior")).get(VfxConfig.Phase.TELEGRAPH)
                .layers().stream().anyMatch(l -> l.shape() == VfxConfig.Shape.PILLARS));
        // 沒設定的技能：依標籤、職業、預設風格
        Assertions.assertEquals("frost", cfg.styleFor("new_skill", List.of("frost"), List.of("warrior")));
        Assertions.assertEquals("holy", cfg.styleFor("new_skill", List.of(), List.of("priest")));
        Assertions.assertEquals("steel", cfg.styleFor("new_skill", List.of(), List.of("unknown")));
    }

    @Test
    void badLayersAreReportedNotFatal() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("default-style", "a");
        y.set("styles.a.cast.layers", List.of(
                Map.of("shape", "ring", "particle", "flame"),
                Map.of("shape", "triangle", "particle", "flame"),
                Map.of("shape", "burst", "particle", "dust", "color", "red"),
                Map.of("shape", "burst")));
        y.set("styles.a.cast.sound", List.of("entity.blaze.shoot loud"));
        y.set("skills.x", "missing");
        List<String> problems = new ArrayList<>();
        VfxConfig cfg = VfxConfig.load(y, problems);
        Assertions.assertEquals(5, problems.size(), String.join("\n", problems));
        Assertions.assertEquals(1, cfg.styles().get("a").get(VfxConfig.Phase.CAST).layers().size());
        VfxConfig.Layer ring = cfg.styles().get("a").get(VfxConfig.Phase.CAST).layers().get(0);
        Assertions.assertTrue(ring.autoRadius(), "沒寫 radius 時用技能半徑");
    }

    @Test
    void budgetResetsEveryTickAndKeepsRoomForImportantLayers() {
        AtomicLong now = new AtomicLong(1_000_000_000L);
        ParticleBudget b = new ParticleBudget(100, 150, now::get);
        Assertions.assertTrue(b.tryTake(80, false));
        Assertions.assertFalse(b.tryTake(30, false), "一般圖層不能超過 soft");
        Assertions.assertTrue(b.tryTake(30, true), "重要圖層可以用到 hard");
        Assertions.assertFalse(b.tryTake(50, true));
        Assertions.assertEquals(2, b.dropped());
        now.addAndGet(50_000_000L);
        Assertions.assertTrue(b.tryTake(100, false), "下一刻重新計算");
    }
}
