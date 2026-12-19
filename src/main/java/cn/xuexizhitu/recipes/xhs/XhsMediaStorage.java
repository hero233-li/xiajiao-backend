package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.identity.infrastructure.JwtProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 小红书图片转存（下载到本地 private 目录）与 HMAC-SHA256 签名 URL。
 * <p>目录结构：{@code ${app.files.root}/xhs-recipe-media/{noteId}/{fileName}}。
 * 签名 URL 形如 {@code /api/v1/recipes/xhs/media/{noteId}/{fileName}?exp=...&sig=...}。
 */
@Slf4j
@Component
public class XhsMediaStorage {
    private static final Pattern NOTE_ID = Pattern.compile("^[a-zA-Z0-9_-]{8,64}$");
    private static final Pattern FILE_NAME = Pattern.compile("^[a-zA-Z0-9_.-]{3,64}$");
    private static final Set<String> ALLOWED_EXT = Set.of("webp", "jpg", "jpeg", "png", "gif", "avif", "bmp");
    private static final String XHS_REFERER = "https://www.xiaohongshu.com/";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String MEDIA_URL_PREFIX = "/api/v1/recipes/xhs/media/";
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(15);
    private static final int MAX_FILE_NAME_BYTES = 255;

    private final XhsRecipeProperties properties;
    private final Path mediaRoot;
    private final byte[] signingKey;
    private final HttpClient http;

    public XhsMediaStorage(
            XhsRecipeProperties properties,
            JwtProperties jwt,
            @Value("${app.files.root:./data/private}") String filesRoot) {
        this.properties = properties;
        this.mediaRoot = Path.of(filesRoot).toAbsolutePath().normalize().resolve("xhs-recipe-media");
        this.signingKey = resolveSigningKey(properties.mediaSecret(), jwt == null ? null : jwt.secretBase64());
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    private static byte[] resolveSigningKey(String mediaSecret, String jwtSecretBase64) {
        if (mediaSecret != null && !mediaSecret.isBlank()) {
            return mediaSecret.getBytes(StandardCharsets.UTF_8);
        }
        byte[] base;
        try {
            base = Base64.getDecoder().decode(jwtSecretBase64 == null ? "" : jwtSecretBase64);
        } catch (IllegalArgumentException e) {
            base = (jwtSecretBase64 == null ? "" : jwtSecretBase64).getBytes(StandardCharsets.UTF_8);
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(base, "HmacSHA256"));
            return mac.doFinal("xiajiao-xhs-recipe-media-v1".getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public static boolean validNoteId(String noteId) {
        return noteId != null && NOTE_ID.matcher(noteId).matches();
    }

    public static boolean validFileName(String fileName) {
        if (fileName == null || !FILE_NAME.matcher(fileName).matches()) return false;
        if (fileName.contains("..")) return false;
        int dot = fileName.indexOf('.');
        if (dot <= 0 || dot == fileName.length() - 1) return false;
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXT.contains(ext)) return false;
        return fileName.getBytes(StandardCharsets.UTF_8).length <= MAX_FILE_NAME_BYTES;
    }

    /**
     * 校验 noteId / fileName 并解析为媒体库根目录下的绝对路径（防路径穿越）。
     */
    public Path resolve(String noteId, String fileName) {
        if (!validNoteId(noteId)) throw new IllegalArgumentException("invalid noteId");
        if (!validFileName(fileName)) throw new IllegalArgumentException("invalid fileName");
        Path dir = mediaRoot.resolve(noteId).normalize();
        Path file = dir.resolve(fileName).normalize();
        if (!dir.startsWith(mediaRoot) || !file.startsWith(dir)) {
            throw new IllegalArgumentException("path escapes media root");
        }
        return file;
    }

    public String mediaKey(String noteId, String fileName) {
        return noteId + "/" + fileName;
    }

    /**
     * 为相对 mediaKey（{@code noteId/fileName}）生成带有效期的签名 URL。
     */
    public String signUrl(String mediaKey) {
        if (mediaKey == null) return null;
        int slash = mediaKey.indexOf('/');
        if (slash <= 0 || slash == mediaKey.length() - 1 || mediaKey.indexOf('/', slash + 1) >= 0) {
            throw new IllegalArgumentException("invalid mediaKey");
        }
        String noteId = mediaKey.substring(0, slash);
        String fileName = mediaKey.substring(slash + 1);
        return signUrl(noteId, fileName);
    }

    public String signUrl(String noteId, String fileName) {
        resolve(noteId, fileName);
        long exp = Instant.now().getEpochSecond() + properties.mediaTtlSeconds();
        String sig = sign(noteId, fileName, exp);
        return MEDIA_URL_PREFIX + noteId + "/" + fileName + "?exp=" + exp + "&sig=" + sig;
    }

    String sign(String noteId, String fileName, long exp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            byte[] digest = mac.doFinal((noteId + "/" + fileName + ":" + exp).getBytes(StandardCharsets.UTF_8));
            return hex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    /**
     * 常量时间校验签名：校验路径合法性、未过期、签名一致。
     */
    public boolean verifySignature(String noteId, String fileName, Long exp, String sig) {
        if (exp == null || sig == null || sig.isBlank()) return false;
        if (!validNoteId(noteId) || !validFileName(fileName)) return false;
        if (exp <= Instant.now().getEpochSecond()) return false;
        String normalized = sig.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() != 64) return false;
        String expected = sign(noteId, fileName, exp);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                normalized.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * 下载封面并转存为 {@code {noteId}/cover.<ext>}；失败返回 null（不阻断搜索流程）。
     */
    public String downloadCover(String noteId, String imageUrl) {
        if (!validNoteId(noteId)) return null;
        try {
            Downloaded file = download(imageUrl);
            if (file == null) return null;
            String fileName = "cover." + extensionFor(file.contentType(), imageUrl);
            return store(noteId, fileName, file.bytes());
        } catch (RuntimeException e) {
            log.warn("XHS cover download failed: noteId={} error={}", noteId, e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * 下载详情图（最多 maxImagesPerNote 张）并转存为 {@code {noteId}/img_<index>.<ext>}。
     * 单张失败跳过，不阻断其余图片。
     */
    public List<String> downloadImages(String noteId, List<String> imageUrls) {
        List<String> keys = new ArrayList<>();
        if (!validNoteId(noteId) || imageUrls == null || imageUrls.isEmpty()) return keys;
        int max = properties.maxImagesPerNote();
        for (int i = 0; i < imageUrls.size() && i < max; i++) {
            String url = imageUrls.get(i);
            try {
                Downloaded file = download(url);
                if (file == null) continue;
                String fileName = "img_" + i + "." + extensionFor(file.contentType(), url);
                String key = store(noteId, fileName, file.bytes());
                if (key != null) keys.add(key);
            } catch (RuntimeException e) {
                log.warn("XHS image download failed: noteId={} index={} error={}", noteId, i, e.getClass().getSimpleName());
            }
        }
        return keys;
    }

    private record Downloaded(byte[] bytes, String contentType) {}

    private Downloaded download(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) return null;
        URI uri;
        try {
            uri = URI.create(imageUrl.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!isAllowedImageUri(uri)) {
            log.warn("XHS image url rejected by allow-list: host={}", uri.getHost());
            return null;
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(DOWNLOAD_TIMEOUT)
                .header("Referer", XHS_REFERER)
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (HttpTimeoutException e) {
            log.warn("XHS image download timed out: host={}", uri.getHost());
            return null;
        } catch (IOException e) {
            log.warn("XHS image download failed: host={} error={}", uri.getHost(), e.getClass().getSimpleName());
            return null;
        }
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) {
                log.warn("XHS image HTTP {}: host={}", response.statusCode(), uri.getHost());
                return null;
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("").trim().toLowerCase(Locale.ROOT);
            if (!contentType.startsWith("image/")) {
                log.warn("XHS image content-type is not image/*: {}", contentType.isEmpty() ? "<empty>" : contentType);
                return null;
            }
            long max = properties.maxImageBytes();
            long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (contentLength > max) {
                log.warn("XHS image too large by Content-Length: {} > {}", contentLength, max);
                return null;
            }
            int limit = (int) Math.min(max + 1, Integer.MAX_VALUE);
            byte[] bytes = in.readNBytes(limit);
            if (bytes.length == 0 || bytes.length > max) {
                log.warn("XHS image rejected by size: {} bytes (max {})", bytes.length, max);
                return null;
            }
            return new Downloaded(bytes, contentType);
        } catch (IOException e) {
            log.warn("XHS image stream failed: host={} error={}", uri.getHost(), e.getClass().getSimpleName());
            return null;
        }
    }

    private static boolean isAllowedImageUri(URI uri) {
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) return false;
        if (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("xhscdn.com") || h.endsWith(".xhscdn.com")
                || h.equals("xiaohongshu.com") || h.endsWith(".xiaohongshu.com");
    }

    private String store(String noteId, String fileName, byte[] bytes) {
        Path target;
        try {
            target = resolve(noteId, fileName);
        } catch (IllegalArgumentException e) {
            return null;
        }
        Path dir = target.getParent();
        Path tmp = null;
        try {
            Files.createDirectories(dir);
            tmp = Files.createTempFile(dir, ".xhs-", ".tmp");
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
            return mediaKey(noteId, fileName);
        } catch (IOException e) {
            log.warn("XHS media store failed: noteId={} error={}", noteId, e.getClass().getSimpleName());
            return null;
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    static String extensionFor(String contentType, String url) {
        String ct = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
        int semicolon = ct.indexOf(';');
        if (semicolon >= 0) ct = ct.substring(0, semicolon).trim();
        switch (ct) {
            case "image/webp": return "webp";
            case "image/jpeg":
            case "image/jpg": return "jpg";
            case "image/png": return "png";
            case "image/gif": return "gif";
            case "image/avif": return "avif";
            case "image/bmp": return "bmp";
            default: break;
        }
        if (url != null) {
            String path = url;
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            int slash = path.lastIndexOf('/');
            String last = slash >= 0 ? path.substring(slash + 1) : path;
            int dot = last.lastIndexOf('.');
            if (dot >= 0 && dot < last.length() - 1) {
                String ext = last.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (ext.equals("jpeg")) return "jpg";
                if (ALLOWED_EXT.contains(ext)) return ext;
            }
        }
        return "jpg";
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }
}
