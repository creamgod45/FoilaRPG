package dev.foila.rpg.resourcepack;

import org.bukkit.configuration.ConfigurationSection;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * resourcepack.yml 的設定。
 *
 * @param enabled             是否由插件推送材質包（關閉時完全不動玩家的材質包）
 * @param primaryManifest     主站（Cloudflare）清單網址，可留空
 * @param backupManifest      備援（AWS）清單網址，可留空；兩個至少要有一個
 * @param timeoutSeconds      讀清單的逾時秒數
 * @param refreshMinutes      每隔幾分鐘重新讀清單；0 = 只在啟動與 /foilapack reload 時讀
 * @param autoPushNewBuild    重新讀到新 build 時，是否自動推給線上玩家
 * @param source              玩家從哪個站下載（auto、auto-backup、primary、backup）
 * @param required            遊戲端顯示為「必要」材質包
 * @param prompt              遊戲端提示文字（空字串 = 不顯示）
 * @param onDecline           玩家拒絕時：kick、warn、none
 * @param onFail              所有站都下載失敗時：kick、warn、none
 * @param joinDelayTicks      登入後幾 tick 送出
 * @param primaryLabel        主站名稱（顯示用）
 * @param backupLabel         備援名稱（顯示用）
 * @param messages            給玩家看的訊息
 * @param safety              線上推送前先送到安全點（safe-teleport）
 */
public record PackSettings(boolean enabled, String primaryManifest, String backupManifest, int timeoutSeconds,
                           int refreshMinutes, boolean autoPushNewBuild, PackSource source, boolean required,
                           String prompt, PackPolicy.Reaction onDecline, PackPolicy.Reaction onFail,
                           int joinDelayTicks, String primaryLabel, String backupLabel, Messages messages,
                           SafeTeleport safety) {

    /**
     * @param kickDeclined 拒絕時踢出的原因
     * @param kickFailed   下載失敗時踢出的原因
     * @param warnDeclined 拒絕時的提示
     * @param warnFailed   下載失敗時的提示
     */
    public record Messages(String kickDeclined, String kickFailed, String warnDeclined, String warnFailed) {
        static final Messages DEFAULTS = new Messages(
                "這個伺服器需要材質包才能遊玩。請在伺服器清單把「伺服器資源包」設為「啟用」後重新連線。",
                "材質包下載失敗，請稍後再連線。",
                "你拒絕了伺服器材質包，部分物品和介面會顯示不正常。輸入 /foilapack get 可以重新下載。",
                "材質包下載失敗，部分物品和介面會顯示不正常。輸入 /foilapack get 可以重試。");
    }

    public PackSettings {
        List<String> problems = new ArrayList<>();
        primaryManifest = checkUrl("manifest.primary", primaryManifest, problems);
        backupManifest = checkUrl("manifest.backup", backupManifest, problems);
        if (enabled && primaryManifest.isEmpty() && backupManifest.isEmpty()) {
            problems.add("enabled 為 true，但 manifest.primary 和 manifest.backup 都是空的");
        }
        if (timeoutSeconds < 1 || timeoutSeconds > 120) {
            problems.add("manifest.timeout-seconds 必須在 1 到 120 之間：" + timeoutSeconds);
        }
        if (refreshMinutes < 0 || refreshMinutes > 1440) {
            problems.add("manifest.refresh-minutes 必須在 0 到 1440 之間：" + refreshMinutes);
        }
        if (joinDelayTicks < 1 || joinDelayTicks > 1200) {
            problems.add("join-delay-ticks 必須在 1 到 1200 之間：" + joinDelayTicks);
        }
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("resourcepack.yml 設定錯誤：" + String.join("；", problems));
        }
        prompt = prompt == null ? "" : prompt;
        safety = safety == null ? SafeTeleport.DISABLED : safety;
        primaryLabel = primaryLabel == null || primaryLabel.isBlank() ? "主站" : primaryLabel;
        backupLabel = backupLabel == null || backupLabel.isBlank() ? "備援" : backupLabel;
    }

    public String label(PackSource.Site site) {
        return site == PackSource.Site.PRIMARY ? primaryLabel : backupLabel;
    }

    public PackSettings withSource(PackSource newSource) {
        return new PackSettings(enabled, primaryManifest, backupManifest, timeoutSeconds, refreshMinutes,
                autoPushNewBuild, newSource, required, prompt, onDecline, onFail, joinDelayTicks, primaryLabel,
                backupLabel, messages, safety);
    }

    /** 讀 resourcepack.yml。數值不合法時丟出 IllegalArgumentException。 */
    public static PackSettings load(ConfigurationSection c) {
        String sourceText = c.getString("source", "auto");
        PackSource source = PackSource.parse(sourceText).orElseThrow(() -> new IllegalArgumentException(
                "resourcepack.yml 的 source 只能是 " + String.join("、", PackSource.keys()) + "：" + sourceText));
        Messages d = Messages.DEFAULTS;
        List<String> safetyProblems = new ArrayList<>();
        SafeTeleport safety = SafeTeleport.load(c, safetyProblems);
        if (!safetyProblems.isEmpty()) {
            throw new IllegalArgumentException("resourcepack.yml 設定錯誤：" + String.join("；", safetyProblems));
        }
        return new PackSettings(
                c.getBoolean("enabled", false),
                c.getString("manifest.primary", ""),
                c.getString("manifest.backup", ""),
                c.getInt("manifest.timeout-seconds", 10),
                c.getInt("manifest.refresh-minutes", 0),
                c.getBoolean("manifest.auto-push-new-build", false),
                source,
                c.getBoolean("required", true),
                c.getString("prompt", "荒野冒險的材質包：槍械、載具、營地等模型需要它。"),
                reaction(c, "on-decline", "kick"),
                reaction(c, "on-fail", "warn"),
                c.getInt("join-delay-ticks", 20),
                c.getString("labels.primary", "Cloudflare"),
                c.getString("labels.backup", "AWS"),
                new Messages(
                        c.getString("messages.kick-declined", d.kickDeclined()),
                        c.getString("messages.kick-failed", d.kickFailed()),
                        c.getString("messages.warn-declined", d.warnDeclined()),
                        c.getString("messages.warn-failed", d.warnFailed())),
                safety);
    }

    private static PackPolicy.Reaction reaction(ConfigurationSection c, String key, String def) {
        String v = c.getString(key, def).trim().toLowerCase(Locale.ROOT);
        return switch (v) {
            case "kick" -> PackPolicy.Reaction.KICK;
            case "warn" -> PackPolicy.Reaction.WARN;
            case "none" -> PackPolicy.Reaction.NONE;
            default -> throw new IllegalArgumentException("resourcepack.yml 的 " + key + " 只能是 kick、warn、none：" + v);
        };
    }

    private static String checkUrl(String key, String url, List<String> problems) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String u = url.trim();
        try {
            URI uri = URI.create(u);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                problems.add(key + " 必須是 https 網址：" + u);
            }
        } catch (IllegalArgumentException ex) {
            problems.add(key + " 不是有效網址：" + u);
        }
        return u;
    }
}
