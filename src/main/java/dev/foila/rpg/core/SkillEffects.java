package dev.foila.rpg.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 從 skills.yml 的 effects 清單（YAML 讀出來的 Map）解析效果組件（純函式，不依賴 Bukkit）。
 *
 * <pre>
 * effects:
 *   - {type: damage, scale: atk, multiplier: 1.8, target: cone, radius: 4}
 *   - {type: potion, effect: SLOWNESS, seconds: 3, amplifier: 1, target: cone, radius: 4}
 *   - {type: zone, delay: 1, duration: 6, interval: 1, radius: 3, at: target, range: 20,
 *      effects: [{type: damage, scale: matk, multiplier: 0.6}]}
 * </pre>
 */
public final class SkillEffects {

    private SkillEffects() {
    }

    /** 解析一串效果；錯誤寫進 problems（前面加上 where），回傳成功解析的部分。 */
    public static List<SkillEffect> parseList(List<?> raw, String where, List<String> problems, boolean insideZone) {
        List<SkillEffect> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        int i = 0;
        for (Object o : raw) {
            i++;
            if (!(o instanceof Map<?, ?> m)) {
                problems.add(where + " 第 " + i + " 個效果不是物件");
                continue;
            }
            try {
                out.add(parse(m, where + " 第 " + i + " 個效果", problems, insideZone));
            } catch (RuntimeException ex) {
                problems.add(where + " 第 " + i + " 個效果：" + ex.getMessage());
            }
        }
        return out;
    }

    static SkillEffect parse(Map<?, ?> m, String where, List<String> problems, boolean insideZone) {
        String type = str(m, "type", "").toLowerCase(Locale.ROOT);
        SkillEffect.Target defTarget = insideZone ? SkillEffect.Target.AREA : SkillEffect.Target.SINGLE;
        return switch (type) {
            case "damage" -> {
                double mult = num(m, "multiplier", 1.0);
                double flat = num(m, "flat", 0);
                nonNegative(mult, "multiplier");
                nonNegative(flat, "flat");
                boolean magic = bool(m, "magic", false);
                SkillEffect.Scale scale = SkillEffect.Scale.parse(str(m, "scale", null),
                        magic ? SkillEffect.Scale.MATK : SkillEffect.Scale.ATK);
                SkillEffect.Target t = SkillEffect.Target.parse(str(m, "target", null), defTarget);
                if (t == SkillEffect.Target.SELF || t == SkillEffect.Target.ALLIES) {
                    throw new IllegalArgumentException("傷害的對象不能是 self 或 allies");
                }
                yield new SkillEffect.Damage(scale, mult, flat, t, radius(m, 4), range(m), magic);
            }
            case "heal" -> {
                double mult = num(m, "multiplier", 0);
                double flat = num(m, "flat", 0);
                nonNegative(mult, "multiplier");
                nonNegative(flat, "flat");
                SkillEffect.Target t = SkillEffect.Target.parse(str(m, "target", null),
                        insideZone ? SkillEffect.Target.ALLIES : SkillEffect.Target.SELF);
                if (t != SkillEffect.Target.SELF && t != SkillEffect.Target.ALLIES) {
                    throw new IllegalArgumentException("治療的對象只能是 self 或 allies");
                }
                yield new SkillEffect.Heal(SkillEffect.Scale.parse(str(m, "scale", null), SkillEffect.Scale.MATK),
                        mult, flat, t, radius(m, 6));
            }
            case "dash" -> {
                if (insideZone) {
                    throw new IllegalArgumentException("區域效果裡不能有 dash");
                }
                yield new SkillEffect.Dash(num(m, "power", 1.2), num(m, "up", 0.2));
            }
            case "potion" -> {
                String effect = str(m, "effect", "");
                if (effect.isBlank()) {
                    throw new IllegalArgumentException("potion 缺少 effect（原版效果名稱，例如 SLOWNESS）");
                }
                int seconds = (int) num(m, "seconds", 3);
                int amp = (int) num(m, "amplifier", 0);
                if (seconds < 1 || amp < 0 || amp > 9) {
                    throw new IllegalArgumentException("potion 的 seconds 至少 1，amplifier 介於 0 與 9");
                }
                yield new SkillEffect.Potion(effect.trim().toUpperCase(Locale.ROOT), seconds, amp,
                        SkillEffect.Target.parse(str(m, "target", null), defTarget), radius(m, 4), range(m));
            }
            case "buff" -> {
                StatModifier mod = new StatModifier(str(m, "stat", ""),
                        StatModifier.Operation.parse(str(m, "op", "scalar")), num(m, "amount", 0));
                double seconds = num(m, "seconds", 8);
                if (!(seconds > 0)) {
                    throw new IllegalArgumentException("buff 的 seconds 必須 > 0");
                }
                SkillEffect.Target t = SkillEffect.Target.parse(str(m, "target", null),
                        insideZone ? SkillEffect.Target.ALLIES : SkillEffect.Target.SELF);
                if (t != SkillEffect.Target.SELF && t != SkillEffect.Target.ALLIES) {
                    throw new IllegalArgumentException("buff 的對象只能是 self 或 allies");
                }
                yield new SkillEffect.Buff(mod, seconds, t, radius(m, 6));
            }
            case "projectile" -> {
                if (insideZone) {
                    throw new IllegalArgumentException("區域效果裡不能有 projectile");
                }
                int count = (int) num(m, "count", 1);
                if (count < 1 || count > 20) {
                    throw new IllegalArgumentException("projectile 的 count 介於 1 與 20");
                }
                double mult = num(m, "multiplier", 1.0);
                nonNegative(mult, "multiplier");
                yield new SkillEffect.Projectile(count, num(m, "spread", 10), num(m, "speed", 2.5), mult);
            }
            case "zone" -> {
                if (insideZone) {
                    throw new IllegalArgumentException("區域效果不能巢狀");
                }
                double delay = num(m, "delay", 0);
                double duration = num(m, "duration", 0);
                double interval = num(m, "interval", 1);
                if (delay < 0 || duration < 0 || !(interval > 0) || duration > 60) {
                    throw new IllegalArgumentException("zone 的 delay、duration 不可為負數（duration 最多 60 秒），interval 必須 > 0");
                }
                String at = str(m, "at", "self").toLowerCase(Locale.ROOT);
                if (!at.equals("self") && !at.equals("target")) {
                    throw new IllegalArgumentException("zone 的 at 只能是 self 或 target");
                }
                Object inner = m.get("effects");
                List<SkillEffect> effects = parseList(inner instanceof List<?> l ? l : null, where + " 的 zone",
                        problems, true);
                if (effects.isEmpty()) {
                    throw new IllegalArgumentException("zone 至少要有一個效果");
                }
                yield new SkillEffect.Zone(delay, duration, interval, radius(m, 3), at.equals("target"), range(m),
                        effects);
            }
            case "taunt" -> new SkillEffect.Taunt(radius(m, 8));
            case "restore" -> {
                double amount = num(m, "amount", 0);
                if (!(amount > 0)) {
                    throw new IllegalArgumentException("restore 的 amount 必須 > 0");
                }
                yield new SkillEffect.Restore(amount);
            }
            case "cleanse" -> {
                SkillEffect.Target t = SkillEffect.Target.parse(str(m, "target", null), SkillEffect.Target.SELF);
                if (t != SkillEffect.Target.SELF && t != SkillEffect.Target.ALLIES) {
                    throw new IllegalArgumentException("cleanse 的對象只能是 self 或 allies");
                }
                yield new SkillEffect.Cleanse(t, radius(m, 6));
            }
            default -> throw new IllegalArgumentException("未知的效果 type：" + type
                    + "（damage、heal、dash、potion、buff、projectile、zone、taunt、restore、cleanse）");
        };
    }

    private static double radius(Map<?, ?> m, double def) {
        double r = num(m, "radius", def);
        if (!(r > 0) || r > 32) {
            throw new IllegalArgumentException("radius 必須介於 0 與 32 之間");
        }
        return r;
    }

    private static double range(Map<?, ?> m) {
        double r = num(m, "range", 16);
        if (!(r > 0) || r > 64) {
            throw new IllegalArgumentException("range 必須介於 0 與 64 之間");
        }
        return r;
    }

    private static void nonNegative(double v, String key) {
        if (!(v >= 0) || !Double.isFinite(v)) {
            throw new IllegalArgumentException(key + " 必須是 0 以上的數字");
        }
    }

    static String str(Map<?, ?> m, String key, String def) {
        Object v = m.get(key);
        return v == null ? def : String.valueOf(v);
    }

    static double num(Map<?, ?> m, String key, double def) {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(key + " 不是數字：" + v);
        }
    }

    static boolean bool(Map<?, ?> m, String key, boolean def) {
        Object v = m.get(key);
        if (v == null) {
            return def;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        return Boolean.parseBoolean(String.valueOf(v).trim());
    }
}
