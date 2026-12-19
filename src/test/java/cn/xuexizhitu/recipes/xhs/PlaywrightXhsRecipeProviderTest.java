package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.BridgeLoginQr;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.BridgeStatus;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsNoteDetail;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsSearchItem;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PlaywrightXhsRecipeProviderTest {
    private HttpServer server;
    private final AtomicReference<String> lastToken = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String response = "{}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", (HttpExchange ex) -> {
            lastToken.set(ex.getRequestHeaders().getFirst("X-Bridge-Token"));
            lastPath.set(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private PlaywrightXhsRecipeProvider provider(boolean enabled, String token) {
        XhsRecipeProperties props = new XhsRecipeProperties(enabled,
                "http://127.0.0.1:" + server.getAddress().getPort(), token, "sec", 7200, 24, 9, 2097152, 24, 7, 24);
        return new PlaywrightXhsRecipeProvider(props, new ObjectMapper());
    }

    @Test
    void searchSendsTokenAndParsesItems() {
        status = 200;
        response = """
                {"ok":true,"data":{"items":[
                  {"noteId":"6a0c1b78000000000702fe3a","xsecToken":"abc","type":"normal","title":"番茄炒蛋","author":"一口小福气","likesCount":41002,"coverUrl":"https://sns-webpic-qc.xhscdn.com/c.webp","sourceUrl":"https://www.xiaohongshu.com/explore/6a0c1b78000000000702fe3a"},
                  {"noteId":"6ae1b5010000000034029f52","xsecToken":"def","type":"video","title":"视频版","author":"作者二","likesCount":3670,"coverUrl":null,"sourceUrl":null},
                  {"noteId":"","title":"无效"}
                ]}}""";
        List<XhsSearchItem> items = provider(true, "bridge-token-1").search("番茄炒蛋 做法", 3);

        assertThat(lastToken.get()).isEqualTo("bridge-token-1");
        assertThat(lastPath.get()).isEqualTo("POST /search");
        assertThat(lastBody.get()).contains("\"keyword\"").contains("番茄炒蛋 做法").contains("\"limit\":3");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).noteId()).isEqualTo("6a0c1b78000000000702fe3a");
        assertThat(items.get(0).xsecToken()).isEqualTo("abc");
        assertThat(items.get(0).likesCount()).isEqualTo(41002);
        assertThat(items.get(0).coverUrl()).endsWith("c.webp");
        assertThat(items.get(1).type()).isEqualTo("video");
        assertThat(items.get(1).coverUrl()).isNull();
    }

    @Test
    void detailParsesTagsImagesAndDesc() {
        status = 200;
        response = """
                {"ok":true,"data":{"noteId":"6a0c1b78000000000702fe3a","title":"番茄炒蛋","author":"作者",
                  "likesCount":41000,"desc":"1. 番茄切块\\n2. 炒蛋","tags":["家常菜","番茄",3,""],
                  "images":["https://sns-webpic-qc.xhscdn.com/1.webp","https://sns-webpic-qc.xhscdn.com/2.webp",null],
                  "sourceUrl":"https://www.xiaohongshu.com/explore/6a0c1b78000000000702fe3a?xsec_token=abc&xsec_source=pc_search"}}""";
        XhsNoteDetail d = provider(true, "tok").fetchDetail("6a0c1b78000000000702fe3a", "abc");

        assertThat(lastPath.get()).isEqualTo("POST /detail");
        assertThat(lastBody.get()).contains("\"noteId\":\"6a0c1b78000000000702fe3a\"").contains("\"xsecToken\":\"abc\"");
        assertThat(d.title()).isEqualTo("番茄炒蛋");
        assertThat(d.desc()).isEqualTo("1. 番茄切块\n2. 炒蛋");
        assertThat(d.tags()).containsExactly("家常菜", "番茄");
        assertThat(d.images()).hasSize(2);
        assertThat(d.likesCount()).isEqualTo(41000);
        assertThat(d.type()).isEmpty();
        assertThat(d.video()).isNull();
        assertThat(d.comments()).isEmpty();
    }

    @Test
    void detailParsesVideoAndComments() {
        status = 200;
        response = """
                {"ok":true,"data":{"noteId":"6b0107820000000026024faa","title":"番茄炒蛋视频","author":"作者",
                  "likesCount":2148,"desc":"视频版做法","tags":["家常菜"],
                  "images":["https://sns-webpic-qc.xhscdn.com/poster.webp"],
                  "sourceUrl":"https://www.xiaohongshu.com/explore/6b0107820000000026024faa","type":"video",
                  "video":{"url":"https://sns-video-v4.xhscdn.com/x.mp4","durationSeconds":101,"width":720,"height":960},
                  "comments":[
                    {"id":"c1","authorName":"小红薯615F9B","authorAvatar":"https://sns-avatar-qc.xhscdn.com/a.jpg",
                     "content":"先炒蛋再炒番茄","likesCount":6,"createTime":1795444290000,"ipLocation":"上海","replyCount":2,
                     "replies":[
                       {"id":"r1","authorName":"作者","authorAvatar":"javascript:alert(1)","content":"对","likesCount":2,"createTime":1795444300000,"ipLocation":"北京","isAuthor":true},
                       {"id":"r2","authorName":"路人","content":"","likesCount":0,"createTime":0,"ipLocation":"","isAuthor":false}
                     ]},
                    {"id":"","content":"缺 id"},
                    {"id":"c2","content":"   "}
                  ]}}""";
        XhsNoteDetail d = provider(true, "tok").fetchDetail("6b0107820000000026024faa", "abc");

        assertThat(d.type()).isEqualTo("video");
        assertThat(d.video()).isNotNull();
        assertThat(d.video().url()).isEqualTo("https://sns-video-v4.xhscdn.com/x.mp4");
        assertThat(d.video().durationSeconds()).isEqualTo(101);
        assertThat(d.video().width()).isEqualTo(720);
        assertThat(d.video().height()).isEqualTo(960);
        assertThat(d.comments()).hasSize(1);
        assertThat(d.comments().get(0).id()).isEqualTo("c1");
        assertThat(d.comments().get(0).authorName()).isEqualTo("小红薯615F9B");
        assertThat(d.comments().get(0).likesCount()).isEqualTo(6);
        assertThat(d.comments().get(0).createTime()).isEqualTo(1795444290000L);
        assertThat(d.comments().get(0).replyCount()).isEqualTo(2);
        assertThat(d.comments().get(0).replies()).hasSize(1);
        assertThat(d.comments().get(0).replies().get(0).isAuthor()).isTrue();
        assertThat(d.comments().get(0).replies().get(0).authorAvatar()).isNull();
    }

    @Test
    void detailDropsNonHttpVideoUrl() {
        status = 200;
        response = """
                {"ok":true,"data":{"noteId":"6b0107820000000026024faa","title":"视频","type":"video",
                  "video":{"url":"javascript:alert(1)","durationSeconds":10}}}""";
        XhsNoteDetail d = provider(true, "tok").fetchDetail("6b0107820000000026024faa", "abc");
        assertThat(d.video()).isNull();
        assertThat(d.type()).isEqualTo("video");
    }

    @Test
    void bridgeErrorStatusIsMappedToXhsBridgeException() {
        status = 401;
        response = "{\"ok\":false,\"code\":\"BRIDGE_UNAUTHORIZED\",\"message\":\"unauthorized\"}";
        assertThatThrownBy(() -> provider(true, "wrong").search("x", 3))
                .isInstanceOfSatisfying(XhsBridgeException.class, e -> {
                    assertThat(e.code()).isEqualTo("BRIDGE_UNAUTHORIZED");
                    assertThat(e.httpStatus()).isEqualTo(401);
                });

        status = 503;
        response = "{\"ok\":false,\"code\":\"XHS_LOGIN_REQUIRED\",\"message\":\"请重新登录\"}";
        assertThatThrownBy(() -> provider(true, "tok").fetchDetail("6a0c1b78000000000702fe3a", "t"))
                .isInstanceOfSatisfying(XhsBridgeException.class, e -> {
                    assertThat(e.code()).isEqualTo("XHS_LOGIN_REQUIRED");
                    assertThat(e.httpStatus()).isEqualTo(503);
                });

        status = 500;
        response = "not json";
        assertThatThrownBy(() -> provider(true, "tok").status())
                .isInstanceOfSatisfying(XhsBridgeException.class, e -> assertThat(e.code()).isEqualTo("BRIDGE_UNAVAILABLE"));
    }

    @Test
    void disabledOrMissingTokenRejectedWithoutTouchingBridge() {
        assertThatThrownBy(() -> provider(false, "tok").search("x", 3))
                .isInstanceOfSatisfying(XhsBridgeException.class, e -> assertThat(e.code()).isEqualTo("DISABLED"));
        assertThatThrownBy(() -> provider(true, "  ").search("x", 3))
                .isInstanceOfSatisfying(XhsBridgeException.class, e -> assertThat(e.code()).isEqualTo("BRIDGE_UNAUTHORIZED"));
        assertThat(lastPath.get()).isNull();
    }

    @Test
    void statusAndLoginQrPaged() {
        status = 200;
        response = """
                {"ok":true,"data":{"loggedIn":true,"nickname":"小号","browserOpen":false,"rssMb":0,"dailyUsed":4,"dailyLimit":0,"dailyUnlimited":true}}""";
        BridgeStatus s = provider(true, "tok").status();
        assertThat(lastPath.get()).isEqualTo("GET /status");
        assertThat(s.loggedIn()).isTrue();
        assertThat(s.dailyUsed()).isEqualTo(4);
        assertThat(s.dailyLimit()).isZero();

        response = "{\"ok\":true,\"data\":{\"alreadyLoggedIn\":false,\"qrPngBase64\":\"iVBORw0KGgo=\",\"expiresHintSec\":120}}";
        BridgeLoginQr qr = provider(true, "tok").loginQr();
        assertThat(lastPath.get()).isEqualTo("GET /login/qr");
        assertThat(qr.alreadyLoggedIn()).isFalse();
        assertThat(qr.qrPngBase64()).isEqualTo("iVBORw0KGgo=");
        assertThat(qr.expiresHintSec()).isEqualTo(120);
    }
}
