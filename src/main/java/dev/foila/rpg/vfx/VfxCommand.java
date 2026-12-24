package dev.foila.rpg.vfx;

import dev.foila.rpg.core.SkillTree;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * /foilavfx：玩家切換「看全部／只看自己」的技能特效；管理員重新載入、改品質、開關、預覽、看預算。
 * 同時處理上線讀取設定與技能箭命中的特效。
 */
public final class VfxCommand implements TabExecutor, Listener {

    private static final String ADMIN = "foila.admin.vfx";

    private final VfxService vfx;
    private final Function<String, Optional<SkillTree.Skill>> skills;
    private final Supplier<List<String>> castableIds;

    public VfxCommand(VfxService vfx, Function<String, Optional<SkillTree.Skill>> skills,
                      Supplier<List<String>> castableIds) {
        this.vfx = vfx;
        this.skills = skills;
        this.castableIds = castableIds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> {
                VfxConfig c = vfx.config();
                String mine = sender instanceof Player p && vfx.ownOnly(p.getUniqueId()) ? "只看自己的技能" : "看全部玩家的技能";
                tell(sender, "技能特效：" + (c.enabled() ? "開啟" : "關閉") + "，品質 " + name(c.quality())
                        + "；你目前" + mine + "。", NamedTextColor.GOLD);
                tell(sender, "/foilavfx all（看全部）、/foilavfx own（只看自己，畫面比較清爽）", NamedTextColor.GRAY);
                if (sender.hasPermission(ADMIN)) {
                    tell(sender, "管理：/foilavfx reload | quality <low|medium|high> | on | off | test <技能> | stats",
                            NamedTextColor.GRAY);
                }
            }
            case "all", "own" -> {
                if (!(sender instanceof Player p)) {
                    tell(sender, "只有玩家可以設定。", NamedTextColor.RED);
                    return true;
                }
                vfx.setOwnOnly(p, sub.equals("own"));
                tell(sender, sub.equals("own") ? "之後只會看到自己技能的特效（別人的不顯示）。"
                        : "之後會看到所有玩家技能的特效。", NamedTextColor.GREEN);
            }
            case "reload" -> {
                if (!admin(sender)) {
                    return true;
                }
                List<String> problems = vfx.reload();
                if (problems.isEmpty()) {
                    tell(sender, "已重新載入 " + VfxService.FILE + "，沒有問題。", NamedTextColor.GREEN);
                } else {
                    tell(sender, "已重新載入，有 " + problems.size() + " 個問題（有問題的圖層會略過）：", NamedTextColor.YELLOW);
                    problems.stream().limit(10).forEach(p -> tell(sender, "- " + p, NamedTextColor.YELLOW));
                }
            }
            case "quality" -> {
                if (!admin(sender)) {
                    return true;
                }
                if (args.length < 2) {
                    tell(sender, "用法：/foilavfx quality <low|medium|high>", NamedTextColor.RED);
                    return true;
                }
                VfxConfig.Quality q;
                try {
                    q = VfxConfig.Quality.valueOf(args[1].toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    tell(sender, "品質只能是 low、medium、high。", NamedTextColor.RED);
                    return true;
                }
                try {
                    vfx.setQuality(q);
                    tell(sender, "品質改為 " + name(q) + "，已寫入 " + VfxService.FILE + "。", NamedTextColor.GREEN);
                } catch (java.io.IOException ex) {
                    tell(sender, "寫入失敗：" + ex.getMessage(), NamedTextColor.RED);
                }
            }
            case "on", "off" -> {
                if (!admin(sender)) {
                    return true;
                }
                try {
                    vfx.setEnabled(sub.equals("on"));
                    tell(sender, "技能特效已" + (sub.equals("on") ? "開啟" : "關閉") + "，已寫入 " + VfxService.FILE + "。",
                            NamedTextColor.GREEN);
                } catch (java.io.IOException ex) {
                    tell(sender, "寫入失敗：" + ex.getMessage(), NamedTextColor.RED);
                }
            }
            case "test" -> {
                if (!admin(sender)) {
                    return true;
                }
                if (!(sender instanceof Player p) || args.length < 2) {
                    tell(sender, "用法（遊戲內）：/foilavfx test <技能 id>，只播特效、不造成效果。", NamedTextColor.RED);
                    return true;
                }
                Optional<SkillTree.Skill> s = skills.apply(args[1].toLowerCase(Locale.ROOT));
                if (s.isEmpty() || s.get().active() == null) {
                    tell(sender, "找不到主動技能 " + args[1], NamedTextColor.RED);
                    return true;
                }
                if (!vfx.enabled()) {
                    tell(sender, "技能特效目前關閉（/foilavfx on）。", NamedTextColor.RED);
                    return true;
                }
                vfx.preview(p, s.get());
                tell(sender, "預覽 " + s.get().name() + "（施放、範圍、光束、命中、暴擊、隊友、區域）。", NamedTextColor.GREEN);
            }
            case "stats" -> {
                if (!admin(sender)) {
                    return true;
                }
                ParticleBudget b = vfx.budget();
                tell(sender, "這一刻用了 " + b.usedNow() + "/" + b.soft() + "（重要 " + b.hard() + "），因超過預算略過 "
                        + b.dropped() + " 個圖層；動畫 " + vfx.activeAnimations() + " 個、方塊柱 " + vfx.activeDisplays()
                        + " 個。", NamedTextColor.GOLD);
            }
            default -> tell(sender, "用法：/foilavfx [all|own]", NamedTextColor.RED);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        boolean admin = sender.hasPermission(ADMIN);
        if (args.length == 1) {
            out.addAll(List.of("all", "own"));
            if (admin) {
                out.addAll(List.of("reload", "quality", "on", "off", "test", "stats"));
            }
        } else if (args.length == 2 && admin && args[0].equalsIgnoreCase("quality")) {
            out.addAll(List.of("low", "medium", "high"));
        } else if (args.length == 2 && admin && args[0].equalsIgnoreCase("test")) {
            out.addAll(castableIds.get());
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(s -> !s.startsWith(prefix));
        return out;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        vfx.onJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        vfx.onQuit(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onProjectileHit(ProjectileHitEvent event) {
        Projectile p = event.getEntity();
        vfx.onProjectileHit(p, event.getHitEntity(), id -> skills.apply(id).orElse(null));
    }

    private boolean admin(CommandSender sender) {
        if (sender.hasPermission(ADMIN)) {
            return true;
        }
        tell(sender, "你沒有權限。", NamedTextColor.RED);
        return false;
    }

    private static String name(VfxConfig.Quality q) {
        return switch (q) {
            case LOW -> "低";
            case MEDIUM -> "中";
            case HIGH -> "高";
        };
    }

    private static void tell(CommandSender s, String msg, NamedTextColor color) {
        s.sendMessage(Component.text(msg, color));
    }
}
