package cn.xuexizhitu.recipes.xhs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 通过 HTTP 调用 learning 上的 Playwright 抓取桥（X-Bridge-Token 鉴权），把桥错误码映射为 {@link XhsBridgeException}。
 */
@Slf4j
@Component
public class PlaywrightXhsRecipeProvider implements XhsRecipeProvider {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(50);
    private static final Duration DETAIL_TIMEOUT = Duration.ofSeconds(50);
    private static final Duration COMMENTS_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration WARM_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration STATUS_TIMEOUT = Duration.ofSeconds(25);
    private static final Duration LOGIN_QR_TIMEOUT = Duration.ofSeconds(50);
    private static final int MAX_KEYWORD_CHARS = 120;

    private final XhsRecipeProperties properties;
    private final ObjectMapper json;
    private final HttpClient http;

    public PlaywrightXhsRecipeProvider(XhsRecipeProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public List<XhsSearchItem> search(String keyword, int limit) {
        ObjectNode body = json.createObjectNode();
        body.put("keyword", keyword);
        body.put("limit", limit);
        JsonNode data = call("POST", "/search", body, SEARCH_TIMEOUT);
        List<XhsSearchItem> items = new ArrayList<>();
        JsonNode arr = data.path("items");
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                String noteId = text(n, "noteId");
                if (noteId == null || noteId.isBlank()) continue;
                items.add(new XhsSearchItem(
                        noteId,
                        nullableText(n, "xsecToken"),
                        textOrDefault(n, "type", "normal"),
                        textOrDefault(n, "title", ""),
                        textOrDefault(n, "author", ""),
                        Math.max(0L, n.path("likesCount").asLong(0L)),
                        nullableText(n, "coverUrl"),
                        nullableText(n, "sourceUrl")));
            }
        }
        return items;
    }

    @Override
    public XhsNoteDetail fetchDetail(String noteId, String xsecToken) {
        ObjectNode body = json.createObjectNode();
        body.put("noteId", noteId);
        if (xsecToken != null && !xsecToken.isBlank()) body.put("xsecToken", xsecToken);
        JsonNode data = call("POST", "/detail", body, DETAIL_TIMEOUT);
        List<String> tags = new ArrayList<>();
        JsonNode tagArr = data.path("tags");
        if (tagArr.isArray()) {
            for (JsonNode t : tagArr) {
                if (t.isTextual() && !t.asText().isBlank()) tags.add(t.asText());
            }
        }
        List<String> images = new ArrayList<>();
        JsonNode imgArr = data.path("images");
        if (imgArr.isArray()) {
            for (JsonNode i : imgArr) {
                if (i.isTextual() && !i.asText().isBlank()) images.add(i.asText());
            }
        }
        XhsContent.Video video = parseVideo(data.path("video"));
        return new XhsNoteDetail(
                textOrDefault(data, "noteId", noteId),
                textOrDefault(data, "title", ""),
                textOrDefault(data, "author", ""),
                Math.max(0L, data.path("likesCount").asLong(0L)),
                textOrDefault(data, "desc", ""),
                List.copyOf(tags),
                List.copyOf(images),
                nullableText(data, "sourceUrl"),
                textOrDefault(data, "type", ""),
                video,
                parseComments(data.path("comments")));
    }

    @Override
    public List<XhsBoardItem> searchBoard(String keyword, int limit) {
        ObjectNode body = json.createObjectNode();
        body.put("keyword", keyword);
        body.put("limit", limit);
        JsonNode data = call("POST", "/search", body, SEARCH_TIMEOUT);
        List<XhsBoardItem> items = new ArrayList<>();
        JsonNode arr = data.path("items");
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                String noteId = text(n, "noteId");
                if (noteId == null || noteId.isBlank()) continue;
                long publishedAt = Math.max(0L, n.path("publishedAt").asLong(0L));
                if (publishedAt <= 0) publishedAt = publishedAtFromNoteId(noteId);
                items.add(new XhsBoardItem(
                        noteId,
                        nullableText(n, "xsecToken"),
                        textOrDefault(n, "type", "normal"),
                        textOrDefault(n, "title", ""),
                        textOrDefault(n, "author", ""),
                        Math.max(0L, n.path("likesCount").asLong(0L)),
                        Math.max(0L, n.path("collectedCount").asLong(0L)),
                        Math.max(0L, n.path("commentCount").asLong(0L)),
                        Math.max(0L, n.path("shareCount").asLong(0L)),
                        publishedAt,
                        nullableText(n, "coverUrl"),
                        nullableText(n, "sourceUrl")));
            }
        }
        return items;
    }

    /** 小红书 noteId 前 8 位十六进制是创建时间的 Unix 秒（与抓取桥同一推导，防止旧桥不返回 publishedAt）。 */
    static long publishedAtFromNoteId(String noteId) {
        if (noteId == null || noteId.length() < 8) return 0L;
        String hex = noteId.substring(0, 8);
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) return 0L;
        }
        long seconds = Long.parseLong(hex, 16);
        if (seconds < 1_400_000_000L || seconds > 2_500_000_000L) return 0L;
        return seconds * 1000L;
    }

    private static XhsContent.Video parseVideo(JsonNode v) {
        if (v == null || !v.isObject()) return null;
        String url = safeHttpUrl(text(v, "url"));
        if (url == null) return null;
        return new XhsContent.Video(
                truncate(url, 1000),
                Math.max(0, v.path("durationSeconds").asInt(0)),
                Math.max(0, v.path("width").asInt(0)),
                Math.max(0, v.path("height").asInt(0)));
    }

    @Override
    public XhsCommentsResult fetchComments(String noteId, String xsecToken, List<String> knownIds, int rounds) {
        ObjectNode body = json.createObjectNode();
        body.put("noteId", noteId);
        if (xsecToken != null && !xsecToken.isBlank()) body.put("xsecToken", xsecToken);
        body.put("rounds", Math.max(1, Math.min(4, rounds)));
        var ids = body.putArray("knownIds");
        if (knownIds != null) {
            for (String id : knownIds) {
                if (id != null && !id.isBlank() && ids.size() < 80) ids.add(id);
            }
        }
        JsonNode data = call("POST", "/comments", body, COMMENTS_TIMEOUT);
        return new XhsCommentsResult(
                parseComments(data.path("items")),
                Math.max(0, data.path("total").asInt(0)),
                data.path("hasMore").asBoolean(false));
    }

    @Override
    public void warm() {
        ObjectNode body = json.createObjectNode();
        call("POST", "/warm", body, WARM_TIMEOUT);
    }

    private static List<XhsContent.Comment> parseComments(JsonNode arr) {
        if (arr == null || !arr.isArray()) return List.of();
        List<XhsContent.Comment> out = new ArrayList<>();
        for (JsonNode c : arr) {
            if (out.size() >= 80) break;
            if (c == null || !c.isObject()) continue;
            String id = truncate(textOrDefault(c, "id", "").trim(), 64);
            String content = truncate(textOrDefault(c, "content", "").trim(), 2000);
            if (id.isEmpty() || content.isEmpty()) continue;
            out.add(new XhsContent.Comment(
                    id,
                    truncate(textOrDefault(c, "authorName", "").trim(), 100),
                    safeHttpUrl(text(c, "authorAvatar")),
                    content,
                    Math.max(0L, c.path("likesCount").asLong(0L)),
                    Math.max(0L, c.path("createTime").asLong(0L)),
                    truncate(textOrDefault(c, "ipLocation", "").trim(), 60),
                    Math.max(0, c.path("replyCount").asInt(0)),
                    parseReplies(c.path("replies"))));
        }
        return List.copyOf(out);
    }

    private static List<XhsContent.CommentReply> parseReplies(JsonNode arr) {
        if (arr == null || !arr.isArray()) return List.of();
        List<XhsContent.CommentReply> out = new ArrayList<>();
        for (JsonNode r : arr) {
            if (out.size() >= 10) break;
            if (r == null || !r.isObject()) continue;
            String content = truncate(textOrDefault(r, "content", "").trim(), 2000);
            if (content.isEmpty()) continue;
            out.add(new XhsContent.CommentReply(
                    truncate(textOrDefault(r, "id", "").trim(), 64),
                    truncate(textOrDefault(r, "authorName", "").trim(), 100),
                    safeHttpUrl(text(r, "authorAvatar")),
                    content,
                    Math.max(0L, r.path("likesCount").asLong(0L)),
                    Math.max(0L, r.path("createTime").asLong(0L)),
                    truncate(textOrDefault(r, "ipLocation", "").trim(), 60),
                    r.path("isAuthor").asBoolean(false)));
        }
        return List.copyOf(out);
    }

    private static String safeHttpUrl(String raw) {
        if (raw == null) return null;
        String v = raw.trim();
        return v.startsWith("https://") || v.startsWith("http://") ? v : null;
    }

    @Override
    public BridgeStatus status() {
        JsonNode data = call("GET", "/status", null, STATUS_TIMEOUT);
        return new BridgeStatus(
                data.path("loggedIn").asBoolean(false),
                textOrDefault(data, "nickname", ""),
                data.path("browserOpen").asBoolean(false),
                data.path("rssMb").asLong(0L),
                data.path("dailyUsed").asInt(0),
                data.path("dailyLimit").asInt(0));
    }

    @Override
    public BridgeLoginQr loginQr() {
        JsonNode data = call("GET", "/login/qr", null, LOGIN_QR_TIMEOUT);
        return new BridgeLoginQr(
                data.path("alreadyLoggedIn").asBoolean(false),
                nullableText(data, "qrPngBase64"),
                data.path("expiresHintSec").asInt(0));
    }

    private JsonNode call(String method, String path, JsonNode body, Duration timeout) {
        if (!properties.enabled()) {
            throw new XhsBridgeException("DISABLED", 503, "xhs recipe bridge usage is disabled");
        }
        if (properties.bridgeToken().isBlank()) {
            throw new XhsBridgeException("BRIDGE_UNAUTHORIZED", 503, "bridge token is not configured");
        }
        HttpRequest request;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(properties.bridgeBaseUrl() + path))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .header("X-Bridge-Token", properties.bridgeToken());
            if (body == null) {
                builder.GET();
            } else {
                builder.header("Content-Type", "application/json");
                builder.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8));
            }
            request = builder.build();
        } catch (IllegalArgumentException | IOException e) {
            log.warn("XHS bridge request could not be prepared: {}", e.getClass().getSimpleName());
            throw new XhsBridgeException("BRIDGE_UNAVAILABLE", 503, "抓取桥地址或令牌配置不可用");
        }

        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new XhsBridgeException("BRIDGE_TIMEOUT", 504, "抓取桥请求被中断");
        } catch (HttpTimeoutException e) {
            throw new XhsBridgeException("BRIDGE_TIMEOUT", 504, "抓取桥响应超时");
        } catch (IOException e) {
            log.warn("XHS bridge request failed: {}", e.getClass().getSimpleName());
            throw new XhsBridgeException("BRIDGE_UNAVAILABLE", 503, "抓取桥暂时不可用");
        }

        JsonNode root = null;
        String raw = response.body();
        if (raw != null && !raw.isBlank()) {
            try {
                root = json.readTree(raw);
            } catch (IOException e) {
                root = null;
            }
        }
        int status = response.statusCode();
        if (status >= 200 && status < 300 && root != null && root.path("ok").asBoolean(false)) {
            return root.path("data");
        }
        String code = root != null && root.hasNonNull("code") ? root.get("code").asText() : "BRIDGE_UNAVAILABLE";
        String message = root != null && root.hasNonNull("message") ? root.get("message").asText() : "抓取桥返回 HTTP " + status;
        if (status == 401 && "BRIDGE_UNAUTHORIZED".equals(code)) {
            log.warn("XHS bridge rejected the configured token (HTTP 401)");
        } else if (status >= 500) {
            log.warn("XHS bridge error: HTTP {} code={}", status, code);
        }
        throw new XhsBridgeException(truncate(code, 64), status, truncate(message, 300));
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static String nullableText(JsonNode node, String field) {
        String v = text(node, field);
        return v == null || v.isBlank() ? null : v;
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        String v = text(node, field);
        return v == null ? fallback : v;
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
