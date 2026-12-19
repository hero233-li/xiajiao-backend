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

    /** 公共榜单用搜索结果：额外带上发布时间与互动量（用于按维度排序）。 */
    record XhsBoardItem(
            String noteId,
            String xsecToken,
            String type,
            String title,
            String author,
            long likesCount,
            long collectedCount,
            long commentCount,
            long shareCount,
            long publishedAt,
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

    /** 独立评论接口的返回：items 为本次新抓到的评论（已按 id 去重），total 为平台评论总数（未知时为 0）。 */
    record XhsCommentsResult(List<XhsContent.Comment> items, int total, boolean hasMore) {}

    List<XhsSearchItem> search(String keyword, int limit);

    /** 榜单候选搜索：与 search 走同一个桥接口，但返回发布时间与互动量等字段。 */
    List<XhsBoardItem> searchBoard(String keyword, int limit);

    XhsNoteDetail fetchDetail(String noteId, String xsecToken);

    /** 只抓评论：knownIds 是后端已缓存的评论 id，桥会尽量滚到新评论；rounds 为最多滚动轮数（1~4）。 */
    XhsCommentsResult fetchComments(String noteId, String xsecToken, List<String> knownIds, int rounds);

    /** 轻量预热 Chrome（不消耗抓取次数），失败不影响主流程。 */
    void warm();

    BridgeStatus status();

    BridgeLoginQr loginQr();
}
