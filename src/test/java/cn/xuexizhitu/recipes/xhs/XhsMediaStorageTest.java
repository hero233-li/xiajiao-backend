package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.identity.infrastructure.JwtProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XhsMediaStorageTest {
    private static final String NOTE_ID = "6a0c1b78000000000702fe3a";
    private static final String FILE = "img_0.webp";

    private final XhsRecipeProperties props = new XhsRecipeProperties(
            true, "http://127.0.0.1:1", "tok", "unit-test-media-secret", 7200, 24, 9, 2097152, 24, 7, 24);

    @Test
    void signedUrlVerifiesAndMatchesEndpointShape(@TempDir Path dir) {
        XhsMediaStorage storage = new XhsMediaStorage(props, null, dir.toString());
        String url = storage.signUrl(NOTE_ID, FILE);
        assertThat(url).startsWith("/api/v1/recipes/xhs/media/" + NOTE_ID + "/" + FILE + "?exp=");
        Matcher m = Pattern.compile("\\?exp=(\\d+)&sig=([0-9a-f]{64})$").matcher(url);
        assertThat(m.find()).isTrue();
        long exp = Long.parseLong(m.group(1));
        assertThat(storage.verifySignature(NOTE_ID, FILE, exp, m.group(2))).isTrue();
        assertThat(exp).isGreaterThan(Instant.now().getEpochSecond() + 7000);
        // signUrl(mediaKey) 与双参版本一致
        assertThat(storage.signUrl(NOTE_ID + "/" + FILE)).startsWith("/api/v1/recipes/xhs/media/");
    }

    @Test
    void signatureRejectsTamperingAndExpiry(@TempDir Path dir) {
        XhsMediaStorage storage = new XhsMediaStorage(props, null, dir.toString());
        long future = Instant.now().getEpochSecond() + 600;
        String sig = storage.sign(NOTE_ID, FILE, future);
        assertThat(storage.verifySignature(NOTE_ID, FILE, future, sig)).isTrue();
        assertThat(storage.verifySignature(NOTE_ID, FILE, future, sig.toUpperCase())).isTrue();
        // 换文件名 / 换 note / 改签名 / 过期 / 空参数 全部拒绝
        assertThat(storage.verifySignature(NOTE_ID, "img_1.webp", future, sig)).isFalse();
        assertThat(storage.verifySignature("6a0c1b78000000000702fe3b", FILE, future, sig)).isFalse();
        assertThat(storage.verifySignature(NOTE_ID, FILE, future + 1, sig)).isFalse();
        String tampered = (sig.charAt(0) == '0' ? "1" : "0") + sig.substring(1);
        assertThat(storage.verifySignature(NOTE_ID, FILE, future, tampered)).isFalse();
        assertThat(storage.verifySignature(NOTE_ID, FILE, future, "short")).isFalse();
        long past = Instant.now().getEpochSecond() - 5;
        String expiredSig = storage.sign(NOTE_ID, FILE, past);
        assertThat(storage.verifySignature(NOTE_ID, FILE, past, expiredSig)).isFalse();
        assertThat(storage.verifySignature(NOTE_ID, FILE, null, sig)).isFalse();
        assertThat(storage.verifySignature(NOTE_ID, FILE, future, null)).isFalse();
    }

    @Test
    void mediaSecretFallsBackToJwtDerivedKey(@TempDir Path dir) {
        XhsRecipeProperties noSecret = new XhsRecipeProperties(
                true, "http://127.0.0.1:1", "tok", "", 7200, 24, 9, 2097152, 24, 7, 24);
        JwtProperties jwt = new JwtProperties("MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=", "x", "y",
                Duration.ofMinutes(15), Duration.ofDays(7));
        XhsMediaStorage a = new XhsMediaStorage(noSecret, jwt, dir.toString());
        XhsMediaStorage b = new XhsMediaStorage(noSecret, jwt, dir.toString());
        long exp = Instant.now().getEpochSecond() + 300;
        String sig = a.sign(NOTE_ID, FILE, exp);
        assertThat(sig).hasSize(64);
        assertThat(b.verifySignature(NOTE_ID, FILE, exp, sig)).isTrue();
        // 与显式密钥的结果不同（确实是派生密钥）
        XhsMediaStorage c = new XhsMediaStorage(props, jwt, dir.toString());
        assertThat(c.sign(NOTE_ID, FILE, exp)).isNotEqualTo(sig);
    }

    @Test
    void resolveRejectsTraversalAndInvalidNames(@TempDir Path dir) {
        XhsMediaStorage storage = new XhsMediaStorage(props, null, dir.toString());
        Path ok = storage.resolve(NOTE_ID, FILE);
        assertThat(ok.startsWith(dir.resolve("xhs-recipe-media").toAbsolutePath().normalize())).isTrue();
        assertThat(ok.getFileName().toString()).isEqualTo(FILE);
        assertThatThrownBy(() -> storage.resolve("../etc", FILE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.resolve(NOTE_ID, "../secret.png")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.resolve(NOTE_ID, "a/b.png")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.resolve(NOTE_ID, "cover.txt")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.resolve(NOTE_ID, "..png")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.signUrl("bad/id", FILE)).isInstanceOf(IllegalArgumentException.class);
        assertThat(XhsMediaStorage.validFileName("img_12.jpg")).isTrue();
        assertThat(XhsMediaStorage.validFileName("cover.WEBP")).isTrue();
        assertThat(XhsMediaStorage.validFileName("img_1.svg")).isFalse();
        assertThat(XhsMediaStorage.validNoteId("short")).isFalse();
        assertThat(XhsMediaStorage.validNoteId(NOTE_ID)).isTrue();
    }

    @Test
    void extensionMappingPrefersContentTypeThenUrl() {
        assertThat(XhsMediaStorage.extensionFor("image/webp", "https://x/a.jpg")).isEqualTo("webp");
        assertThat(XhsMediaStorage.extensionFor("image/jpeg; charset=binary", "https://x/a")).isEqualTo("jpg");
        assertThat(XhsMediaStorage.extensionFor("image/png", null)).isEqualTo("png");
        assertThat(XhsMediaStorage.extensionFor("application/octet-stream", "https://sns.xhscdn.com/abc?imageView2/2/w/1080")).isEqualTo("jpg");
        assertThat(XhsMediaStorage.extensionFor("image/avif", "https://sns.xhscdn.com/abc.avif")).isEqualTo("avif");
        assertThat(XhsMediaStorage.extensionFor("", "https://sns.xhscdn.com/abc.jpeg?x=1")).isEqualTo("jpg");
    }
}
