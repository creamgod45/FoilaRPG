package dev.foila.rpg.resourcepack;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 非同步讀版本清單：先主站，失敗改備援。不會在任何伺服器執行緒上等待。
 *
 * <p>連線用插件自己的 SSLContext，明確開啟 TLS 1.3（1.2 備用），不用 JVM 的預設 SSLContext：
 * 其他插件可能把預設改成只有 TLS 1.2，這樣連只接受 TLS 1.3 的 Cloudflare 網域會握手失敗（protocol_version）。
 */
final class ManifestFetcher {

    /** 依序開啟的 TLS 版本。 */
    static final String[] PROTOCOLS = {"TLSv1.3", "TLSv1.2"};

    /**
     * @param manifest 讀到的清單；兩個都失敗時為 null
     * @param from     從哪個站讀到的；失敗時為 null
     * @param errors   每個失敗的站的原因
     */
    record Result(PackManifest manifest, PackSource.Site from, List<String> errors) {
    }

    private final HttpClient http = newClient();

    /** 建立不依賴 JVM 預設 SSLContext 的 HttpClient（信任 JDK 內建的憑證庫）。 */
    static HttpClient newClient() {
        SSLContext tls;
        try {
            tls = SSLContext.getInstance("TLS");
            tls.init(null, null, null);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("無法建立 TLS 連線設定", ex);
        }
        SSLParameters params = tls.getDefaultSSLParameters();
        params.setProtocols(PROTOCOLS.clone());
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .sslContext(tls)
                .sslParameters(params)
                .build();
    }

    HttpClient client() {
        return http;
    }

    CompletableFuture<Result> fetch(PackSettings s) {
        List<String> errors = new ArrayList<>();
        return fetchOne(s, s.primaryManifest(), PackSource.Site.PRIMARY, errors)
                .thenCompose(r -> r != null ? CompletableFuture.completedFuture(r)
                        : fetchOne(s, s.backupManifest(), PackSource.Site.BACKUP, errors))
                .thenApply(r -> r != null ? r : new Result(null, null, List.copyOf(errors)));
    }

    private CompletableFuture<Result> fetchOne(PackSettings s, String url, PackSource.Site site, List<String> errors) {
        if (url.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        HttpRequest req;
        try {
            // 加上時間參數，避開 CDN 快取到舊的清單
            String sep = url.contains("?") ? "&" : "?";
            req = HttpRequest.newBuilder(URI.create(url + sep + "t=" + System.currentTimeMillis()))
                    .timeout(Duration.ofSeconds(s.timeoutSeconds()))
                    .header("Cache-Control", "no-cache")
                    .header("User-Agent", "FoilaRPG-ResourcePack")
                    .GET().build();
        } catch (IllegalArgumentException ex) {
            errors.add(s.label(site) + "：網址錯誤 " + ex.getMessage());
            return CompletableFuture.completedFuture(null);
        }
        return http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .handle((resp, ex) -> {
                    if (ex != null) {
                        Throwable c = ex.getCause() != null ? ex.getCause() : ex;
                        errors.add(s.label(site) + "：" + c.getClass().getSimpleName()
                                + (c.getMessage() != null ? " " + c.getMessage() : ""));
                        return null;
                    }
                    if (resp.statusCode() != 200) {
                        errors.add(s.label(site) + "：HTTP " + resp.statusCode());
                        return null;
                    }
                    try {
                        return new Result(PackManifest.parse(resp.body()), site, List.copyOf(errors));
                    } catch (IllegalArgumentException bad) {
                        errors.add(s.label(site) + "：" + bad.getMessage());
                        return null;
                    }
                });
    }
}
