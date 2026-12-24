package dev.foila.rpg.resourcepack;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 上傳腳本寫的版本清單（packs/manifest.json），兩個下載站各放一份、內容相同。
 *
 * <pre>{"build": 3, "sha1": "…40 個十六進位…", "file": "foila-resourcepack-build-3-20261224-1200.zip",
 *  "size": 11000000, "primary_url": "https://…", "backup_url": "https://…", "created_at": "2026-12-24T12:00:00+08:00"}</pre>
 *
 * @param build      遞增的 build 編號
 * @param sha1       材質包 zip 的 SHA1（小寫十六進位）；遊戲端用它驗證下載
 * @param file       檔名
 * @param primaryUrl 主站（Cloudflare）下載網址，可以是空字串
 * @param backupUrl  備援（AWS）下載網址，可以是空字串；兩個至少要有一個
 * @param createdAt  上傳時間（只用來顯示）
 */
public record PackManifest(int build, String sha1, String file, String primaryUrl, String backupUrl, String createdAt) {

    private static final Pattern SHA1 = Pattern.compile("[0-9a-f]{40}");

    public PackManifest {
        if (build < 1) {
            throw new IllegalArgumentException("清單的 build 必須是正整數：" + build);
        }
        sha1 = sha1 == null ? "" : sha1.trim().toLowerCase(Locale.ROOT);
        if (!SHA1.matcher(sha1).matches()) {
            throw new IllegalArgumentException("清單的 sha1 不是 40 個十六進位字元：" + sha1);
        }
        file = file == null ? "" : file;
        createdAt = createdAt == null ? "" : createdAt;
        primaryUrl = checkUrl("primary_url", primaryUrl);
        backupUrl = checkUrl("backup_url", backupUrl);
        if (primaryUrl.isEmpty() && backupUrl.isEmpty()) {
            throw new IllegalArgumentException("清單沒有任何下載網址（primary_url、backup_url 都是空的）");
        }
    }

    /** 這個 build 的材質包在遊戲端的固定 ID：同一個檔案（同一個 SHA1）主站、備援都用同一個 ID。 */
    public UUID packId() {
        return UUID.nameUUIDFromBytes(("foila-resourcepack:" + sha1).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public String url(PackSource.Site site) {
        return site == PackSource.Site.PRIMARY ? primaryUrl : backupUrl;
    }

    public boolean has(PackSource.Site site) {
        return !url(site).isEmpty();
    }

    private static String checkUrl(String field, String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String u = url.trim();
        URI uri;
        try {
            uri = URI.create(u);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("清單的 " + field + " 不是有效網址：" + u);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
            throw new IllegalArgumentException("清單的 " + field + " 必須是 https 網址：" + u);
        }
        return u;
    }

    /** 解析清單 JSON。格式錯誤或欄位不合法時丟出 IllegalArgumentException。 */
    public static PackManifest parse(String json) {
        Map<String, Object> m = FlatJson.parse(json);
        Object build = m.get("build");
        if (!(build instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())) {
            throw new IllegalArgumentException("清單缺少整數欄位 build");
        }
        return new PackManifest(n.intValue(), str(m, "sha1"), str(m, "file"), str(m, "primary_url"),
                str(m, "backup_url"), str(m, "created_at"));
    }

    /** 轉成 JSON（寫本機快取用，格式和上傳腳本相同）。 */
    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("build", build);
        m.put("sha1", sha1);
        m.put("file", file);
        m.put("primary_url", primaryUrl);
        m.put("backup_url", backupUrl);
        m.put("created_at", createdAt);
        return FlatJson.write(m);
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v == null) {
            return "";
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("清單欄位 " + key + " 必須是字串");
        }
        return s;
    }
}
