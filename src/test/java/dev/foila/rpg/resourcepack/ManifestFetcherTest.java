package dev.foila.rpg.resourcepack;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import java.net.http.HttpClient;
import java.util.List;

class ManifestFetcherTest {

    @Test
    void enablesTls13First() {
        HttpClient c = new ManifestFetcher().client();
        Assertions.assertEquals(List.of("TLSv1.3", "TLSv1.2"), List.of(c.sslParameters().getProtocols()));
    }

    /** 其他插件把 JVM 預設改成只有 TLS 1.2 時，讀清單仍然要能用 TLS 1.3（只接受 1.3 的 Cloudflare 網域）。 */
    @Test
    void ignoresJvmDefaultLimitedToTls12() throws Exception {
        SSLContext original = SSLContext.getDefault();
        SSLContext only12 = SSLContext.getInstance("TLSv1.2");
        only12.init(null, null, null);
        try {
            SSLContext.setDefault(only12);
            Assertions.assertFalse(List.of(SSLContext.getDefault().getDefaultSSLParameters().getProtocols())
                    .contains("TLSv1.3"), "測試前提：預設 SSLContext 沒有開 TLS 1.3");

            HttpClient c = ManifestFetcher.newClient();
            Assertions.assertNotSame(only12, c.sslContext(), "不能用 JVM 的預設 SSLContext");
            Assertions.assertTrue(List.of(c.sslContext().getSupportedSSLParameters().getProtocols()).contains("TLSv1.3"));
            Assertions.assertEquals("TLSv1.3", c.sslParameters().getProtocols()[0]);
            Assertions.assertTrue(c.sslContext().createSSLEngine().getSupportedProtocols().length > 0);
            var engine = c.sslContext().createSSLEngine("pack.example.com", 443);
            engine.setUseClientMode(true);
            engine.setSSLParameters(c.sslParameters());
            Assertions.assertTrue(List.of(engine.getEnabledProtocols()).contains("TLSv1.3"));
        } finally {
            SSLContext.setDefault(original);
        }
    }
}
