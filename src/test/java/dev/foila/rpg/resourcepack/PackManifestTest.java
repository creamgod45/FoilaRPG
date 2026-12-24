package dev.foila.rpg.resourcepack;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class PackManifestTest {

    static final String SHA = "0123456789abcdef0123456789abcdef01234567";

    static String json(String primary, String backup) {
        return "{\n  \"build\": 7,\n  \"sha1\": \"" + SHA.toUpperCase() + "\",\n"
                + "  \"file\": \"foila-resourcepack-build-7-20261224-1200.zip\",\n  \"size\": 11061234,\n"
                + "  \"primary_url\": \"" + primary + "\",\n  \"backup_url\": \"" + backup + "\",\n"
                + "  \"created_at\": \"2026-12-24T12:00:00+08:00\"\n}\n";
    }

    @Test
    void parsesScriptOutput() {
        PackManifest m = PackManifest.parse(json("https://pack.example.com/packs/a.zip",
                "https://b.s3.ap-east-2.amazonaws.com/packs/a.zip"));
        Assertions.assertEquals(7, m.build());
        Assertions.assertEquals(SHA, m.sha1(), "SHA1 統一成小寫");
        Assertions.assertTrue(m.has(PackSource.Site.PRIMARY));
        Assertions.assertEquals("https://b.s3.ap-east-2.amazonaws.com/packs/a.zip", m.url(PackSource.Site.BACKUP));
    }

    @Test
    void roundTripsThroughCache() {
        PackManifest m = PackManifest.parse(json("https://p.example.com/x.zip", ""));
        Assertions.assertEquals(m, PackManifest.parse(m.toJson()));
        Assertions.assertFalse(m.has(PackSource.Site.BACKUP));
    }

    @Test
    void packIdDependsOnlyOnContent() {
        PackManifest a = PackManifest.parse(json("https://p.example.com/x.zip", "https://q.example.com/x.zip"));
        PackManifest b = PackManifest.parse(json("https://other.example.com/y.zip", ""));
        Assertions.assertEquals(a.packId(), b.packId());
    }

    @Test
    void rejectsBadManifests() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackManifest.parse(json("", "")));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> PackManifest.parse(json("http://insecure.example.com/x.zip", "")));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> PackManifest.parse(json("https://p.example.com/x.zip", "").replace(SHA.toUpperCase(), "abc")));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> PackManifest.parse("{\"build\": \"7\", \"sha1\": \"" + SHA + "\", \"primary_url\": \"https://a.b/c\"}"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackManifest.parse("{\"build\": 1, "));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> PackManifest.parse("{\"build\": 1, \"x\": [1]}"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> PackManifest.parse("<html>403</html>"));
    }

    @Test
    void jsonEscapesSurvive() {
        java.util.Map<String, Object> m = FlatJson.parse("\uFEFF{\"a\": \"x\\\"y\\\\z\\u00e9\", \"b\": null, \"c\": true}");
        Assertions.assertEquals("x\"y\\zé", m.get("a"));
        Assertions.assertNull(m.get("b"));
        Assertions.assertEquals(m, FlatJson.parse(FlatJson.write(m)));
    }
}
