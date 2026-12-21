package dev.foila.rpg.command;

import dev.foila.rpg.boss.BossService;
import dev.foila.rpg.core.BenchRunner;
import dev.foila.rpg.core.DerivedStat;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.core.PrimaryAttribute;
import dev.foila.rpg.core.RpgClass;
import dev.foila.rpg.core.SkillTree;
import dev.foila.rpg.core.StatCalculator;
import dev.foila.rpg.service.ProfileService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** /foila 指令。玩家指令免權限；boss 與 bench 需要 foila.admin。 */
public final class FoilaCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBS = List.of("status", "class", "attr", "skills", "unlock", "boss", "bench");

    private final ProfileService profiles;
    private final BossService boss;
    private final int levelCap;

    public FoilaCommand(ProfileService profiles, BossService boss, int levelCap) {
        this.profiles = profiles;
        this.boss = boss;
        this.levelCap = levelCap;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(Component.text("用法：/foila status|class|skills|unlock|boss|bench", NamedTextColor.YELLOW));
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> requirePlayer(sender, this::status);
            case "class" -> requirePlayer(sender, p -> chooseClass(p, args));
            case "attr" -> requirePlayer(sender, p -> spendAttribute(p, args));
            case "skills" -> requirePlayer(sender, this::listSkills);
            case "unlock" -> requirePlayer(sender, p -> unlock(p, args));
            case "boss" -> requireAdmin(sender, () -> bossCommand(sender, args));
            case "bench" -> requireAdmin(sender, () -> bench(sender, args));
            default -> sender.sendMessage(Component.text("未知子指令：" + args[0], NamedTextColor.RED));
        }
        return true;
    }

    private void requirePlayer(CommandSender sender, java.util.function.Consumer<Player> action) {
        if (sender instanceof Player p) {
            action.accept(p);
        } else {
            sender.sendMessage(Component.text("此指令只能由玩家執行", NamedTextColor.RED));
        }
    }

    private void requireAdmin(CommandSender sender, Runnable action) {
        if (sender.hasPermission("foila.admin")) {
            action.run();
        } else {
            sender.sendMessage(Component.text("沒有權限", NamedTextColor.RED));
        }
    }

    private void status(Player p) {
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty()) {
            p.sendMessage(Component.text("資料載入中，請稍後再試", NamedTextColor.YELLOW));
            return;
        }
        PlayerProfile.Snapshot s = opt.get().snapshot();
        String className = s.classId() == null ? "未選擇" : profiles.classes().find(s.classId())
                .map(RpgClass::name).orElse(s.classId());
        p.sendMessage(Component.text("職業：" + className + "　等級：" + s.level() + "/" + levelCap
                + "　經驗：" + s.xp() + "　技能點：" + s.skillPoints() + "　屬性點：" + s.attributePoints(),
                NamedTextColor.AQUA));
        StatCalculator.Result r = profiles.derived(p.getUniqueId()).orElse(null);
        if (r == null) {
            return;
        }
        StringBuilder primary = new StringBuilder("基礎：");
        for (PrimaryAttribute a : PrimaryAttribute.values()) {
            primary.append(a.name()).append(' ').append(fmt(r.primary(a))).append("　");
        }
        p.sendMessage(Component.text(primary.toString().trim(), NamedTextColor.GRAY));
        p.sendMessage(Component.text(
                "HP " + fmt(r.derived(DerivedStat.HP)) + "　MP " + fmt(r.derived(DerivedStat.MP))
                        + "　SP " + fmt(r.derived(DerivedStat.SP)) + "　ATK " + fmt(r.derived(DerivedStat.ATK))
                        + "　DEF " + fmt(r.derived(DerivedStat.DEF)) + "　暴擊 " + fmt(r.derived(DerivedStat.CRIT_RATE) * 100) + "%",
                NamedTextColor.GRAY));
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private void spendAttribute(Player p, String[] args) {
        if (args.length < 2) {
            p.sendMessage(Component.text("用法：/foila attr <STR|VIT|AGI|DEX|INT|LUK>", NamedTextColor.YELLOW));
            return;
        }
        Optional<PrimaryAttribute> attr = PrimaryAttribute.find(args[1]);
        if (attr.isEmpty()) {
            p.sendMessage(Component.text("未知的基礎屬性：" + args[1], NamedTextColor.RED));
            return;
        }
        if (profiles.spendAttribute(p, attr.get())) {
            p.sendMessage(Component.text("已提升 " + attr.get().name() + "（" + attr.get().displayName() + "）",
                    NamedTextColor.GREEN));
        } else {
            p.sendMessage(Component.text("沒有可用的屬性點", NamedTextColor.RED));
        }
    }

    private void chooseClass(Player p, String[] args) {
        if (args.length < 2) {
            p.sendMessage(Component.text("用法：/foila class <職業>", NamedTextColor.YELLOW));
            return;
        }
        if (profiles.chooseClass(p, args[1].toLowerCase(Locale.ROOT))) {
            p.sendMessage(Component.text("已選擇職業：" + args[1], NamedTextColor.GREEN));
        } else {
            p.sendMessage(Component.text("無法選擇：可能已選過職業、職業不存在或不是初始職業", NamedTextColor.RED));
        }
    }

    private void listSkills(Player p) {
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty()) {
            p.sendMessage(Component.text("資料載入中，請稍後再試", NamedTextColor.YELLOW));
            return;
        }
        PlayerProfile.Snapshot s = opt.get().snapshot();
        if (s.classId() == null) {
            p.sendMessage(Component.text("請先選擇職業：/foila class <職業>", NamedTextColor.YELLOW));
            return;
        }
        p.sendMessage(Component.text("技能點：" + s.skillPoints(), NamedTextColor.AQUA));
        for (SkillTree.Skill skill : profiles.skills().forClass(s.classId())) {
            String state = s.unlocked().contains(skill.id()) ? "[已學會]" : "[未學會]";
            String req = skill.requires().isEmpty() ? "" : "　前置：" + String.join(",", skill.requires());
            p.sendMessage(Component.text(state + " " + skill.id() + "　" + skill.name()
                    + "　消耗 " + skill.cost() + req, NamedTextColor.GRAY));
        }
    }

    private void unlock(Player p, String[] args) {
        if (args.length < 2) {
            p.sendMessage(Component.text("用法：/foila unlock <技能 id>", NamedTextColor.YELLOW));
            return;
        }
        SkillTree.UnlockResult r = profiles.unlock(p, args[1].toLowerCase(Locale.ROOT));
        String msg = switch (r) {
            case OK -> "已學會 " + args[1];
            case UNKNOWN_SKILL -> "技能不存在";
            case WRONG_CLASS -> "此技能不屬於你的職業";
            case ALREADY_UNLOCKED -> "已經學會了";
            case MISSING_PREREQUISITE -> "尚未學會前置技能";
            case NOT_ENOUGH_POINTS -> "技能點不足";
        };
        p.sendMessage(Component.text(msg, r == SkillTree.UnlockResult.OK ? NamedTextColor.GREEN : NamedTextColor.RED));
    }

    private void bossCommand(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "spawn" -> sender.sendMessage(Component.text(
                    boss.spawn() ? "已生成 Boss" : "無法生成：Boss 已停用或世界不存在", NamedTextColor.YELLOW));
            case "status" -> sender.sendMessage(Component.text(
                    boss.hasActiveBoss() ? "Boss 戰鬥中" : "目前沒有進行中的 Boss", NamedTextColor.YELLOW));
            default -> sender.sendMessage(Component.text("用法：/foila boss spawn|status", NamedTextColor.YELLOW));
        }
    }

    /** 壓測：在獨立執行緒上做屬性重算，不佔用任何遊戲區域執行緒。 */
    private void bench(CommandSender sender, String[] args) {
        int n = 1000;
        if (args.length > 1) {
            try {
                n = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                sender.sendMessage(Component.text("玩家數必須是整數", NamedTextColor.RED));
                return;
            }
        }
        if (n < 1 || n > 1_000_000) {
            sender.sendMessage(Component.text("玩家數需介於 1 與 1000000 之間", NamedTextColor.RED));
            return;
        }
        final int players = n;
        RpgClass cls = profiles.classes().all().stream().findFirst().orElse(null);
        if (cls == null) {
            sender.sendMessage(Component.text("沒有可用職業", NamedTextColor.RED));
            return;
        }
        sender.sendMessage(Component.text("開始壓測：" + players + " 名玩家的屬性重算…", NamedTextColor.YELLOW));
        Thread t = new Thread(() -> {
            BenchRunner.Result r = BenchRunner.run(players, cls, profiles.skills(), profiles.formulas());
            String line = String.format(Locale.ROOT,
                    "壓測完成：%d 人，總耗時 %.2f ms，每次重算 %.1f ns",
                    r.players(), r.millis(), r.nanosPerRecalc());
            // 一律寫進伺服器 log：從 RCON 送出的指令在這時已經回應完畢，訊息傳不回 RCON，
            // 壓測腳本（scripts/stress/foila_stress.py）是從 logs/latest.log 讀這一行
            var plugin = Bukkit.getPluginManager().getPlugin("FoilaRPG");
            if (plugin == null) {
                return;
            }
            plugin.getLogger().info(line);
            // 回報改由全域執行緒送出，避免從非伺服器執行緒操作送訊息
            Bukkit.getGlobalRegionScheduler().execute(plugin,
                    () -> sender.sendMessage(Component.text(line, NamedTextColor.GREEN)));
        }, "FoilaRPG-Bench");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(SUBS, args[0]);
        }
        if (args.length == 2) {
            return switch (args[0].toLowerCase(Locale.ROOT)) {
                case "class" -> filter(profiles.classes().all().stream().filter(RpgClass::defaultClass)
                        .map(RpgClass::id).toList(), args[1]);
                case "unlock" -> filter(profiles.skills().all().stream().map(SkillTree.Skill::id).toList(), args[1]);
                case "boss" -> filter(List.of("spawn", "status"), args[1]);
                default -> List.of();
            };
        }
        return List.of();
    }

    private static List<String> filter(List<String> options, String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        Set<String> seen = new java.util.LinkedHashSet<>();
        for (String o : options) {
            if (o.toLowerCase(Locale.ROOT).startsWith(p)) {
                seen.add(o);
            }
        }
        return new ArrayList<>(seen);
    }
}
