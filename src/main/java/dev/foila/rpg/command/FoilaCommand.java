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

    private static final List<String> SUBS = List.of("status", "class", "advance", "attr", "skills", "menu", "unlock",
            "bind", "mode", "skillmode", "hub", "notify", "boss", "bench");

    private dev.foila.rpg.admin.ClassResetService classReset;

    private dev.foila.rpg.notify.NotifyCommands notify;

    /** 玩家自己的通知開關（/foila notify）。 */
    public void setNotify(dev.foila.rpg.notify.NotifyCommands notify) {
        this.notify = notify;
    }

    /** 玩家重設職業（/foila class reset）。 */
    public void setClassReset(dev.foila.rpg.admin.ClassResetService classReset) {
        this.classReset = classReset;
    }

    private final ProfileService profiles;
    private final BossService boss;
    private final int levelCap;
    private final dev.foila.rpg.skill.SkillService skillService;
    private final dev.foila.rpg.economy.EconomyService economy;
    private dev.foila.rpg.skill.SkillTreeMenu menu;
    /** 世界模式：城市不能選職業、學或放技能，只能分配體能類屬性。沒有設定時不限制。 */
    private volatile dev.foila.rpg.world.WorldModes modes;

    public void setWorldModes(dev.foila.rpg.world.WorldModes modes) {
        this.modes = modes;
    }

    /** 職業與技能相關的子指令在這個模式能不能用；不能用時告訴玩家並回傳 false。 */
    private boolean classAndSkillAllowed(Player p, boolean skill) {
        dev.foila.rpg.world.WorldModes m = modes;
        if (m == null) {
            return true;
        }
        dev.foila.rpg.api.WorldMode mode = m.modeOf(p.getWorld().getName());
        dev.foila.rpg.core.ModeProfile profile = m.profile(mode);
        if (skill ? profile.skills() : profile.classes()) {
            return true;
        }
        p.sendMessage(Component.text(mode.displayName() + "不能" + (skill ? "學或放技能" : "選職業或轉職")
                + "，請回到 RPG 世界再操作", NamedTextColor.RED));
        return false;
    }

    private dev.foila.rpg.menu.CharacterMenu characterMenu;
    private dev.foila.rpg.menu.ClassAdvanceService advanceService;

    /** 屬性、職業、進階轉職的 GUI 與轉職服務（轉職費用）。 */
    public void setCharacterMenu(dev.foila.rpg.menu.CharacterMenu menu, dev.foila.rpg.menu.ClassAdvanceService advance) {
        this.characterMenu = menu;
        this.advanceService = advance;
    }

    /** 技能樹 GUI（共用編輯器函式庫）。 */
    public void setMenu(dev.foila.rpg.skill.SkillTreeMenu menu) {
        this.menu = menu;
    }

    public FoilaCommand(ProfileService profiles, BossService boss, int levelCap) {
        this(profiles, boss, levelCap, null, null);
    }

    public FoilaCommand(ProfileService profiles, BossService boss, int levelCap,
                        dev.foila.rpg.skill.SkillService skillService, dev.foila.rpg.economy.EconomyService economy) {
        this.profiles = profiles;
        this.boss = boss;
        this.levelCap = levelCap;
        this.skillService = skillService;
        this.economy = economy;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 && sender instanceof Player && characterMenu != null) {
            requirePlayer(sender, characterMenu::openHub);
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(Component.text("用法：/foila status|class [reset]|advance|attr|skills|unlock|bind|mode|boss|bench",
                    NamedTextColor.YELLOW));
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> requirePlayer(sender, this::status);
            case "hub", "character" -> requirePlayer(sender, p -> {
                if (characterMenu != null) {
                    characterMenu.openHub(p);
                }
            });
            case "class" -> requirePlayer(sender, p -> {
                if (classAndSkillAllowed(p, false)) {
                    if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
                        if (classReset == null) {
                            p.sendMessage(Component.text("重設職業尚未啟用", NamedTextColor.RED));
                        } else {
                            classReset.request(p, args.length >= 3 && args[2].equalsIgnoreCase("confirm"));
                        }
                    } else if (args.length < 2 && characterMenu != null) {
                        characterMenu.openClasses(p);
                    } else {
                        chooseClass(p, args);
                    }
                }
            });
            case "attr" -> requirePlayer(sender, p -> {
                if (args.length < 2 && characterMenu != null) {
                    characterMenu.openAttributes(p);
                } else {
                    spendAttribute(p, args);
                }
            });
            case "skills" -> requirePlayer(sender, p -> {
                if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
                    if (classAndSkillAllowed(p, true)) {
                        resetSkills(p, args.length >= 3 && args[2].equalsIgnoreCase("confirm"));
                    }
                } else {
                    listSkills(p);
                }
            });
            case "unlock" -> requirePlayer(sender, p -> {
                if (classAndSkillAllowed(p, true)) {
                    unlock(p, args);
                }
            });
            case "advance" -> requirePlayer(sender, p -> {
                if (classAndSkillAllowed(p, false)) {
                    if (args.length < 2 && characterMenu != null) {
                        characterMenu.openAdvance(p);
                    } else {
                        advance(p, args);
                    }
                }
            });
            case "menu" -> requirePlayer(sender, p -> {
                if (menu != null && classAndSkillAllowed(p, true)) {
                    menu.open(p);
                }
            });
            case "bind" -> requirePlayer(sender, p -> {
                if (classAndSkillAllowed(p, true)) {
                    bind(p, args);
                }
            });
            case "mode", "skillmode", "sm" -> requirePlayer(sender, p -> {
                if (skillService == null) {
                    return;
                }
                // 已在技能模式：一律可以離開（不管現在在哪個世界）
                if (skillService.inMode(p.getUniqueId())) {
                    skillService.exitMode(p);
                } else if (classAndSkillAllowed(p, true)) {
                    skillService.toggleMode(p);
                }
            });
            case "notify" -> requirePlayer(sender, p -> {
                if (notify != null) {
                    notify.personal(p, java.util.Arrays.asList(args).subList(1, args.length));
                }
            });
            case "boss" -> requireAdmin(sender, () -> bossCommand(sender, args));
            case "bench" -> requireAdmin(sender, () -> bench(sender, args));
            default -> sender.sendMessage(Component.text("未知子指令：" + args[0], NamedTextColor.RED));
        }
        return true;
    }

    private void requirePlayer(CommandSender sender, java.util.function.Consumer<Player> action) {
        if (sender instanceof Player p) {
            // 先用玩家實際所在的世界確認模式與進度群組（換世界事件可能漏掉），再讀資料
            dev.foila.rpg.world.WorldModes wm = modes;
            if (wm != null) {
                wm.sync(p);
            }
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
        dev.foila.rpg.world.WorldModes wm = modes;
        dev.foila.rpg.api.WorldMode mode = wm == null ? null : wm.modeOf(p.getWorld().getName());
        dev.foila.rpg.core.ModeProfile mp = wm == null ? dev.foila.rpg.core.ModeProfile.FULL : wm.profile(mode);
        if (mode != null) {
            p.sendMessage(Component.text("目前在" + mode.displayName()
                    + (mp.classes() && mp.skills() ? "：職業與技能生效" : "：職業與技能不生效，只有標 ✔ 的屬性生效"),
                    NamedTextColor.GOLD));
        }
        profiles.activeGroup(p.getUniqueId()).ifPresent(g -> p.sendMessage(Component.text(
                "等級與屬性：進度群組 " + g + "（每個進度群組各自計算，換世界群組時換成那邊的進度）", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("職業：" + className + "　等級：" + s.level() + "/" + levelCap
                + "　經驗：" + s.xp() + "　技能點：" + s.skillPoints() + "　屬性點：" + s.attributePoints(),
                NamedTextColor.AQUA));
        StatCalculator.Result r = profiles.derived(p.getUniqueId()).orElse(null);
        if (r == null) {
            return;
        }
        StringBuilder primary = new StringBuilder("基礎：");
        for (PrimaryAttribute a : PrimaryAttribute.values()) {
            primary.append(a.name()).append(' ').append(fmt(r.primary(a)));
            if (mode != null && mp.attributes().size() < PrimaryAttribute.values().length) {
                primary.append(mp.active(a) ? " ✔" : "（已分配 " + s.allocated().getOrDefault(a, 0) + "，這裡不生效）");
            }
            primary.append("　");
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
        dev.foila.rpg.world.WorldModes wm = modes;
        if (wm != null) {
            dev.foila.rpg.api.WorldMode mode = wm.modeOf(p.getWorld().getName());
            if (!wm.profile(mode).active(attr.get())) {
                p.sendMessage(Component.text(attr.get().displayName() + "在" + mode.displayName()
                        + "不生效，請到 RPG 世界再分配（點數會保留）", NamedTextColor.RED));
                return;
            }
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
        SkillTree tree = profiles.skills();
        p.sendMessage(Component.text("技能點：" + s.skillPoints() + "　技能列：" + String.join(" | ",
                s.loadout().stream().map(id -> id.isEmpty() ? "－" : tree.find(id).map(SkillTree.Skill::name).orElse(id))
                        .toList()), NamedTextColor.AQUA));
        java.util.Set<String> lineage = profiles.lineage(p.getUniqueId());
        String lastHeader = "";
        for (SkillTree.Skill skill : tree.forLineage(lineage)) {
            String header = skill.classId() + " / " + skill.branch();
            if (!header.equals(lastHeader)) {
                int invested = tree.pointsInBranch(skill.classId(), skill.branch(), s.unlocked());
                p.sendMessage(Component.text("── " + profiles.classes().find(skill.classId()).map(RpgClass::name)
                        .orElse(skill.classId()) + "・" + skill.branch() + "（已投入 " + invested + " 點）", NamedTextColor.GOLD));
                lastHeader = header;
            }
            String state = s.unlocked().contains(skill.id()) ? "[已學會]" : "[未學會]";
            String kind = switch (skill.type()) {
                case PASSIVE -> "被動";
                case ACTIVE -> "主動";
                case ULTIMATE -> "終極";
            };
            String req = skill.requires().isEmpty() ? "" : "　前置：" + String.join(",", skill.requires());
            String gate = "　第" + skill.tier() + "層（需 " + tree.tierPoints().getOrDefault(skill.tier(), 0) + " 點）"
                    + (skill.minLevel() > 1 ? "　" + skill.minLevel() + " 級" : "");
            String cast = skill.active() == null ? "" : String.format(Locale.ROOT, "　資源 %.0f　冷卻 %.0fs",
                    skill.active().cost(), skill.active().cooldownSeconds());
            p.sendMessage(Component.text(state + " " + skill.id() + "　" + skill.name() + "（" + kind + "）"
                    + "　消耗 " + skill.cost() + gate + req + cast, s.unlocked().contains(skill.id())
                    ? NamedTextColor.GREEN : NamedTextColor.GRAY));
            if (!skill.description().isEmpty()) {
                p.sendMessage(Component.text("    " + skill.description(), NamedTextColor.DARK_GRAY));
            }
        }
        p.sendMessage(Component.text("學技能：/foila unlock <id>　放進技能列：/foila bind <1-8> <id>　重置：/foila skills reset",
                NamedTextColor.YELLOW));
    }

    private void bind(Player p, String[] args) {
        if (args.length < 3) {
            p.sendMessage(Component.text("用法：/foila bind <1-8> <技能 id|clear>", NamedTextColor.YELLOW));
            return;
        }
        int slot;
        try {
            slot = Integer.parseInt(args[1]) - 1;
        } catch (NumberFormatException ex) {
            slot = -1;
        }
        if (slot < 0 || slot >= PlayerProfile.Snapshot.LOADOUT_SLOTS) {
            p.sendMessage(Component.text("格數必須是 1 到 " + PlayerProfile.Snapshot.LOADOUT_SLOTS, NamedTextColor.RED));
            return;
        }
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty()) {
            p.sendMessage(Component.text("資料載入中，請稍後再試", NamedTextColor.YELLOW));
            return;
        }
        String id = args[2].toLowerCase(Locale.ROOT);
        if (id.equals("clear")) {
            opt.get().bind(slot, "");
            p.sendMessage(Component.text("已清空技能列第 " + (slot + 1) + " 格", NamedTextColor.GREEN));
            return;
        }
        Optional<SkillTree.Skill> skill = profiles.skills().find(id);
        if (skill.isEmpty() || !skill.get().type().castable()) {
            p.sendMessage(Component.text("只能放主動或終極技能", NamedTextColor.RED));
            return;
        }
        if (!opt.get().bind(slot, id)) {
            p.sendMessage(Component.text("還沒學會這個技能", NamedTextColor.RED));
            return;
        }
        p.sendMessage(Component.text("技能列第 " + (slot + 1) + " 格：" + skill.get().name()
                + "（按 F 進入技能模式後按 " + (slot + 1) + " 施放）", NamedTextColor.GREEN));
    }

    private void advance(Player p, String[] args) {
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty()) {
            p.sendMessage(Component.text("資料載入中，請稍後再試", NamedTextColor.YELLOW));
            return;
        }
        if (args.length < 2) {
            List<RpgClass> options = profiles.classes().advancementsOf(opt.get().classId());
            if (options.isEmpty()) {
                p.sendMessage(Component.text("目前職業沒有可轉的進階職業", NamedTextColor.YELLOW));
                return;
            }
            for (RpgClass c : options) {
                String cost = advanceService == null ? "" : "　費用：" + advanceService.describe(advanceService.costOf(c.id()));
                p.sendMessage(Component.text(c.id() + "　" + c.name() + "（" + c.advanceLevel() + " 級）" + cost + "　"
                        + c.description(), NamedTextColor.AQUA));
            }
            p.sendMessage(Component.text("用法：/foila advance <職業>（二選一，選了不能換）", NamedTextColor.YELLOW));
            return;
        }
        String target = args[1].toLowerCase(Locale.ROOT);
        if (advanceService != null) {
            dev.foila.rpg.menu.ClassAdvanceService.Outcome o = advanceService.advance(p, target);
            p.sendMessage(Component.text(o.message(), o.ok() ? NamedTextColor.GREEN : NamedTextColor.RED));
            return;
        }
        String msg = switch (profiles.advance(p, target)) {
            case OK -> "已轉職為 " + profiles.classes().find(target).map(RpgClass::name).orElse(target)
                    + "，可以學新的技能了：/foila skills";
            case NOT_ADVANCED_CLASS -> "這不是進階職業";
            case WRONG_SOURCE_CLASS -> "目前職業不能轉成這個職業";
            case LEVEL_TOO_LOW -> "等級不夠，需要 " + profiles.classes().find(target).map(RpgClass::advanceLevel)
                    .orElse(30) + " 級";
        };
        p.sendMessage(Component.text(msg, msg.startsWith("已轉職") ? NamedTextColor.GREEN : NamedTextColor.RED));
    }

    private void resetSkills(Player p, boolean confirm) {
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty() || skillService == null || economy == null) {
            p.sendMessage(Component.text("資料載入中，請稍後再試", NamedTextColor.YELLOW));
            return;
        }
        var cfg = skillService.settings();
        long cost = cfg.resetCostCents(opt.get().skillResets());
        String price = dev.foila.rpg.economy.Money.format(cost,
                economy.currencies().get(cfg.resetCurrency()).singular(),
                economy.currencies().get(cfg.resetCurrency()).plural());
        if (!confirm) {
            p.sendMessage(Component.text("重置技能樹會忘掉所有技能、退回技能點並清空技能列，費用 " + price
                    + "（每次重置都會變貴）。確定請輸入 /foila skills reset confirm", NamedTextColor.YELLOW));
            return;
        }
        if (cost > 0) {
            dev.foila.rpg.economy.TxResult tx = economy.withdraw(p.getUniqueId(), cfg.resetCurrency(), cost,
                    "skill-reset", "FoilaRPG");
            if (!tx.ok()) {
                p.sendMessage(Component.text(tx.status() == dev.foila.rpg.economy.TxResult.Status.INSUFFICIENT_FUNDS
                        ? "金額不足，需要 " + price : "扣款失敗：" + tx.status(), NamedTextColor.RED));
                return;
            }
        }
        int refund = opt.get().resetSkills(profiles.skills());
        profiles.refreshStats(p);
        p.sendMessage(Component.text("技能樹已重置，退回 " + refund + " 點技能點（花費 " + price + "）",
                NamedTextColor.GREEN));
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
            case LEVEL_TOO_LOW -> "等級不夠";
            case TIER_LOCKED -> "這一層還沒開：同一分支要先投入更多技能點";
            case ULTIMATE_LIMIT -> "已經學了終極技能（只能選一個，可以重置技能樹再選）";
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
                case "class" -> {
                    List<String> o = new ArrayList<>(profiles.classes().all().stream().filter(RpgClass::defaultClass)
                            .map(RpgClass::id).toList());
                    o.add("reset");
                    yield filter(o, args[1]);
                }
                case "unlock" -> filter(sender instanceof Player p
                        ? profiles.skills().forLineage(profiles.lineage(p.getUniqueId())).stream().map(SkillTree.Skill::id).toList()
                        : profiles.skills().all().stream().map(SkillTree.Skill::id).toList(), args[1]);
                case "advance" -> filter(sender instanceof Player p ? profiles.get(p.getUniqueId())
                        .map(pp -> profiles.classes().advancementsOf(pp.classId()).stream().map(RpgClass::id).toList())
                        .orElse(List.of()) : List.of(), args[1]);
                case "bind" -> filter(List.of("1", "2", "3", "4", "5", "6", "7", "8"), args[1]);
                case "skills" -> filter(List.of("reset"), args[1]);
                case "boss" -> filter(List.of("spawn", "status"), args[1]);
                case "notify" -> filter(dev.foila.rpg.notify.NotifyCommands.completions(0, false), args[1]);
                default -> List.of();
            };
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("bind") && sender instanceof Player p) {
            List<String> ids = new ArrayList<>(profiles.get(p.getUniqueId()).map(pp -> pp.unlocked().stream()
                    .filter(id -> profiles.skills().find(id).map(sk -> sk.type().castable()).orElse(false)).toList())
                    .orElse(List.of()));
            ids.add("clear");
            return filter(ids, args[2]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("notify")) {
            return filter(dev.foila.rpg.notify.NotifyCommands.completions(1, false), args[2]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("class") && args[1].equalsIgnoreCase("reset")) {
            return filter(List.of("confirm"), args[2]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("skills") && args[1].equalsIgnoreCase("reset")) {
            return filter(List.of("confirm"), args[2]);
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
