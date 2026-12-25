package dev.foila.rpg.admin;

import dev.foila.rpg.config.ClassResetSettings;
import dev.foila.rpg.core.PlayerProfile;
import dev.foila.rpg.economy.EconomyService;
import dev.foila.rpg.economy.Money;
import dev.foila.rpg.economy.TxResult;
import dev.foila.rpg.service.ProfileService;
import dev.foila.rpg.skill.SkillService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 玩家自己重設職業（/foila class reset、職業選單的「重設職業」）：
 * 第一次只說明會發生什麼與費用，{@code confirm-seconds} 內再輸入 /foila class reset confirm 才執行。
 * 等級與經驗保留，職業清空可以重選，技能退回點數，屬性點依設定退回。只在玩家所在世界的進度群組做，呼叫端要先確認這裡職業生效。
 * 在玩家自己的執行緒上呼叫。
 */
public final class ClassResetService {

    private final ClassResetSettings settings;
    private final ProfileService profiles;
    private final EconomyService economy;
    private final SkillService skills;
    private final ProfileAdmin admin;
    private final ClassResetCooldowns cooldowns;
    private final PlayerAuditLog audit;
    private final Function<UUID, String> activeGroup;
    private final Map<UUID, Long> pending = new ConcurrentHashMap<>();

    public ClassResetService(ClassResetSettings settings, ProfileService profiles, EconomyService economy,
                             SkillService skills, ProfileAdmin admin, ClassResetCooldowns cooldowns,
                             PlayerAuditLog audit, Function<UUID, String> activeGroup) {
        this.settings = settings;
        this.profiles = profiles;
        this.economy = economy;
        this.skills = skills;
        this.admin = admin;
        this.cooldowns = cooldowns;
        this.audit = audit;
        this.activeGroup = activeGroup;
    }

    public ClassResetSettings settings() {
        return settings;
    }

    public ClassResetCooldowns cooldowns() {
        return cooldowns;
    }

    private String price() {
        if (settings.costCents() <= 0) {
            return "免費";
        }
        var c = economy == null ? null : economy.currencies().get(settings.currency());
        return c == null ? Money.toDecimal(settings.costCents()) + " " + settings.currency()
                : Money.format(settings.costCents(), c.singular(), c.plural());
    }

    /** 玩家輸入 /foila class reset [confirm]。 */
    public void request(Player p, boolean confirm) {
        if (!settings.enabled()) {
            say(p, "伺服器沒有開放重設職業", false);
            return;
        }
        Optional<PlayerProfile> opt = profiles.get(p.getUniqueId());
        if (opt.isEmpty()) {
            say(p, "資料載入中，請稍後再試", false);
            return;
        }
        PlayerProfile pp = opt.get();
        if (pp.classId() == null) {
            say(p, "你還沒有職業，直接用 /foila class 選就好", false);
            return;
        }
        long now = System.currentTimeMillis();
        long wait = cooldowns.remainingMillis(p.getUniqueId(), settings.cooldownSeconds(), now);
        if (wait > 0) {
            say(p, "重設職業冷卻中，還要 " + duration(wait), false);
            return;
        }
        Long until = pending.get(p.getUniqueId());
        if (!confirm || until == null || until < now) {
            pending.put(p.getUniqueId(), now + settings.confirmSeconds() * 1000L);
            p.sendMessage(Component.text("重設職業：等級 " + pp.level() + " 與經驗保留，職業清空（可以重新選），已學的技能全部忘掉並退回技能點、"
                    + "技能列清空" + (settings.refundAttributes() ? "，已分配的屬性點也全部退回" : "")
                    + "。費用 " + price() + (settings.cooldownSeconds() > 0
                    ? "，之後 " + duration(settings.cooldownSeconds() * 1000L) + "內不能再重設" : "") + "。",
                    NamedTextColor.YELLOW));
            p.sendMessage(Component.text("確定請在 " + settings.confirmSeconds() + " 秒內輸入 /foila class reset confirm",
                    NamedTextColor.GOLD));
            return;
        }
        pending.remove(p.getUniqueId());
        if (settings.costCents() > 0) {
            if (economy == null) {
                say(p, "經濟系統還沒啟用，不能重設", false);
                return;
            }
            TxResult tx = economy.withdraw(p.getUniqueId(), settings.currency(), settings.costCents(), "class-reset",
                    "FoilaRPG");
            if (!tx.ok()) {
                say(p, tx.status() == TxResult.Status.INSUFFICIENT_FUNDS ? "金額不足，需要 " + price()
                        : "扣款失敗：" + tx.status(), false);
                return;
            }
        }
        if (skills != null) {
            skills.exitMode(p);
        }
        String before = ProfileAdmin.summary(pp.snapshot());
        ProfileAdmin.Result r = admin.resetClass(pp, settings.refundAttributes());
        if (!r.ok()) {
            say(p, r.message(), false);
            return;
        }
        cooldowns.mark(p.getUniqueId(), now);
        audit.record("self", p.getName() + "(" + p.getUniqueId() + ")", activeGroup.apply(p.getUniqueId()),
                "class reset（費用 " + price() + "）", r.message(), before, ProfileAdmin.summary(pp.snapshot()));
        profiles.refreshStats(p);
        say(p, r.message() + "。用 /foila class 選新的職業", true);
    }

    static String duration(long millis) {
        long minutes = (millis + 59_999) / 60_000;
        if (minutes < 60) {
            return minutes + " 分鐘";
        }
        long h = minutes / 60;
        long m = minutes % 60;
        return h + " 小時" + (m > 0 ? " " + m + " 分鐘" : "");
    }

    private static void say(Player p, String msg, boolean ok) {
        p.sendMessage(Component.text(msg, ok ? NamedTextColor.GREEN : NamedTextColor.RED));
    }
}
