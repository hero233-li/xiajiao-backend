package cn.xuexizhitu.recipes.xhs;

import java.util.List;

/**
 * 小红书做法抓取桥（learning 上独立 Playwright + 小号）的访问接口。
 */
public interface XhsRecipeProvider {

    record XhsSearchItem(
            String noteId,
            String xsecToken,
            String type,
            String title,
            String author,
            long likesCount,
            String coverUrl,
            String sourceUrl) {}

    record XhsNoteDetail(
            String noteId,
            String title,
            String author,
            long likesCount,
            String desc,
            List<String> tags,
            List<String> images,
            String sourceUrl,
            String type,
            XhsContent.Video video,
            List<XhsContent.Comment> comments) {}

    record BridgeStatus(
            boolean loggedIn,
            String nickname,
            boolean browserOpen,
            long rssMb,
            int dailyUsed,
            int dailyLimit) {}

    record BridgeLoginQr(
            boolean alreadyLoggedIn,
            String qrPngBase64,
            int expiresHintSec) {}

    List<XhsSearchItem> search(String keyword, int limit);

    XhsNoteDetail fetchDetail(String noteId, String xsecToken);

    BridgeStatus status();

    BridgeLoginQr loginQr();
}
