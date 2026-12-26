package dev.foila.rpg.admin;

import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.service.ProfileService;
import dev.foila.rpg.skill.SkillService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 管理員調整玩家資料：決定在哪裡、怎麼套用 {@link ProfileAdmin} 的操作。
 * <ul>
 *   <li>線上玩家：排到玩家自己的區域執行緒上改記憶體裡那一份（和升級、加點同一份資料），
 *       是目前生效的進度群組就立即重算屬性；職業或技能列變了就重畫技能模式圖示。下次自動存檔寫進資料庫。</li>
 *   <li>離線玩家：照這位玩家的讀寫順序讀資料庫、改、寫回（資料版本 +1）；剛好上線就改用線上方式重試一次。</li>
 *   <li>每次成功的調整都寫進 {@link PlayerAuditLog}（改之前、改之後的摘要）。</li>
 * </ul>
 */
public final class AdminPlayerService {

    /** 這次操作要對哪一份資料做什麼（回傳結果）。 */
    public interface Op extends BiFunction<ProfileAdmin, PlayerProfile, ProfileAdmin.Result> {
    }

    /** 改完之後通知線上玩家（在玩家的執行緒上呼叫）。 */
    public interface Notice {
        void send(Player p, String group, String message, PlayerProfile.Snapshot before, PlayerProfile.Snapshot after);
    }

    private volatile Notice defaultNotice = (p, g, msg, before, after) ->
            p.sendMessage(Component.text("管理員調整了你的資料（" + g + "）：" + msg, NamedTextColor.GOLD));

    /** 預設的玩家通知（管理員調整、升級、點數）。 */
    public void setDefaultNotice(Notice notice) {
        if (notice != null) {
            this.defaultNotice = notice;
        }
    }

    private final Plugin plugin;
    private final ProfileService profiles;
    private final SkillService skills;
    private final ProfileAdmin admin;
    private final PlayerAuditLog audit;
    private final Logger log;
    private final Supplier<Set<String>> knownGroups;
    private final Predicate<String> classesInGroup;

    public AdminPlayerService(Plugin plugin, ProfileService profiles, SkillService skills, ProfileAdmin admin,
                              PlayerAuditLog audit, Logger log, Supplier<Set<String>> knownGroups,
                              Predicate<String> classesInGroup) {
        this.plugin = plugin;
        this.profiles = profiles;
        this.skills = skills;
        this.admin = admin;
        this.audit = audit;
        this.log = log;
        this.knownGroups = knownGroups;
        this.classesInGroup = classesInGroup;
    }

    public ProfileAdmin admin() {
        return admin;
    }

    public Set<String> groups() {
        return knownGroups.get();
    }

    /** 找玩家：線上的名字、曾經上線過的名字或 UUID。 */
    public Optional<OfflinePlayer> resolve(String nameOrUuid) {
        Player online = Bukkit.getPlayerExact(nameOrUuid);
        if (online != null) {
            return Optional.of(online);
        }
        OfflinePlayer off = null;
        try {
            off = Bukkit.getOfflinePlayer(UUID.fromString(nameOrUuid));
        } catch (IllegalArgumentException ignored) {
            off = Bukkit.getOfflinePlayerIfCached(nameOrUuid);
        }
        if (off == null || (!off.hasPlayedBefore() && !off.isOnline())) {
            return Optional.empty();
        }
        return Optional.of(off);
    }

    /** 檢查進度群組；回傳錯誤訊息，沒問題時 null。 */
    public String checkGroup(String group, boolean needsClasses) {
        if (!knownGroups.get().contains(group)) {
            return "沒有這個進度群組：" + group + "（可用：" + String.join("、", knownGroups.get()) + "）";
        }
        if (needsClasses && !classesInGroup.test(group)) {
            return "進度群組 " + group + " 的世界不用職業與技能（例如末日城市），不能改職業或技能";
        }
        return null;
    }

    /**
     * 執行一次調整。{@code action} 是寫進稽核日誌的描述。結果訊息回給 {@code sender}。
     */
    public void execute(CommandSender sender, OfflinePlayer target, String group, String action, boolean needsClasses,
                        Op op) {
        execute(sender, target, group, action, needsClasses, op, null);
    }

    /** 同上，{@code notice} 取代預設的玩家通知（null = 預設）。 */
    public void execute(CommandSender sender, OfflinePlayer target, String group, String action, boolean needsClasses,
                        Op op, Notice notice) {
        String bad = checkGroup(group, needsClasses);
        if (bad != null) {
            reply(sender, bad, false);
            return;
        }
        run(sender, target, group, action, op, notice, true);
    }

    private void run(CommandSender sender, OfflinePlayer target, String group, String action, Op op, Notice notice,
                     boolean retry) {
        String name = target.getName() == null ? target.getUniqueId().toString() : target.getName();
        Player online = Bukkit.getPlayer(target.getUniqueId());
        if (online != null) {
            online.getScheduler().run(plugin, t -> applyOnline(sender, online, name, group, action, op, notice),
                    () -> runOffline(sender, target.getUniqueId(), name, group, action, op, notice, retry));
            return;
        }
        runOffline(sender, target.getUniqueId(), name, group, action, op, notice, retry);
    }

    private void applyOnline(CommandSender sender, Player p, String name, String group, String action, Op op,
                             Notice notice) {
        Optional<PlayerProfile> profile = profiles.profileFor(p.getUniqueId(), group);
        if (profile.isEmpty()) {
            reply(sender, name + " 的資料還在載入，請稍後再試", false);
            return;
        }
        PlayerProfile pp = profile.get();
        long rev = pp.revision();
        PlayerProfile.Snapshot snapBefore = pp.snapshot();
        String before = ProfileAdmin.summary(snapBefore);
        ProfileAdmin.Result r;
        try {
            r = op.apply(admin, pp);
        } catch (RuntimeException ex) {
            log.log(Level.WARNING, "管理員調整 " + name + " 失敗", ex);
            reply(sender, "失敗：" + ex.getMessage(), false);
            return;
        }
        if (!r.ok()) {
            reply(sender, r.message(), false);
            return;
        }
        if (pp.revision() == rev) {
            // 查詢：沒有改資料，不記錄也不通知玩家
            reply(sender, name + "（線上，" + group + "）：" + r.message(), true);
            return;
        }
        PlayerProfile.Snapshot snapAfter = pp.snapshot();
        String after = ProfileAdmin.summary(snapAfter);
        audit.record(actor(sender), name + "(" + p.getUniqueId() + ")", group, action, r.message(), before, after);
        boolean active = profiles.refreshIfActive(p, group);
        if (active && r.classChanged() && skills != null && skills.modeInventory() != null) {
            skills.modeInventory().refresh(p);
        }
        try {
            (notice != null ? notice : defaultNotice).send(p, group, r.message(), snapBefore, snapAfter);
        } catch (RuntimeException ex) {
            log.log(Level.WARNING, "通知 " + name + " 失敗", ex);
        }
        reply(sender, name + "（線上，" + group + "）：" + r.message(), true);
    }

    private void runOffline(CommandSender sender, UUID uuid, String name, String group, String action, Op op,
                            Notice notice, boolean retry) {
        record Out(ProfileAdmin.Result r, String before, String after, boolean changed) {
        }
        profiles.editOffline(uuid, name, group, pp -> {
            long rev = pp.revision();
            String before = ProfileAdmin.summary(pp.snapshot());
            ProfileAdmin.Result r = op.apply(admin, pp);
            return new Out(r, before, ProfileAdmin.summary(pp.snapshot()), pp.revision() != rev);
        }).whenComplete((out, ex) -> {
            Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
            if (cause instanceof ProfileService.PlayerOnlineException) {
                Player now = Bukkit.getPlayer(uuid);
                if (retry && now != null) {
                    // 稍等讀檔完成再用線上方式改
                    now.getScheduler().runDelayed(plugin, t -> run(sender, now, group, action, op, notice, false), null, 40L);
                } else {
                    reply(sender, cause.getMessage(), false);
                }
                return;
            }
            if (cause != null) {
                log.log(Level.WARNING, "管理員調整離線玩家 " + name + " 失敗", cause);
                reply(sender, "失敗：" + cause.getMessage(), false);
                return;
            }
            if (!out.r().ok()) {
                reply(sender, out.r().message(), false);
                return;
            }
            if (!out.changed()) {
                reply(sender, name + "（離線，" + group + "）：" + out.r().message(), true);
                return;
            }
            audit.record(actor(sender), name + "(" + uuid + ")", group, action, out.r().message(), out.before(),
                    out.after());
            reply(sender, name + "（離線，" + group + "，已寫入資料庫）：" + out.r().message(), true);
        });
    }

    /** 查詢（不改資料）。 */
    public void info(CommandSender sender, OfflinePlayer target, String group) {
        String bad = checkGroup(group, false);
        if (bad != null) {
            reply(sender, bad, false);
            return;
        }
        run(sender, target, group, "info", (a, p) -> ProfileAdmin.Result.ok(describe(p.snapshot())), null, true);
    }

    private String describe(PlayerProfile.Snapshot s) {
        return ProfileAdmin.summary(s) + " loadout=" + String.join(",", s.loadout().stream()
                .map(id -> id.isEmpty() ? "-" : id).toList()) + " resets=" + s.skillResets();
    }

    private static String actor(CommandSender sender) {
        return sender instanceof Player p ? p.getName() + "(" + p.getUniqueId() + ")" : sender.getName();
    }

    /** 回訊息給下指令的人（玩家排到他自己的執行緒，主控台排到全域執行緒）。 */
    public void reply(CommandSender sender, String msg, boolean ok) {
        Component c = Component.text(msg, ok ? NamedTextColor.GREEN : NamedTextColor.RED);
        if (sender instanceof Player p) {
            p.getScheduler().run(plugin, t -> p.sendMessage(c), null);
        } else {
            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> sender.sendMessage(c));
        }
    }
}
