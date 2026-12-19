package cn.xuexizhitu.recipes.xhs;

import java.util.List;

/**
 * 小红书笔记的结构化内容：视频流与评论区（随详情一起缓存，供前端展示）。
 */
public final class XhsContent {
    private XhsContent() {}

    /** 可播放的视频流（已选取 H.264 / mp4 且 URL 转为 https）。 */
    public record Video(String url, int durationSeconds, int width, int height) {}

    /** 评论下的子回复（页面首屏自带的若干条）。 */
    public record CommentReply(
            String id,
            String authorName,
            String authorAvatar,
            String content,
            long likesCount,
            long createTime,
            String ipLocation,
            boolean isAuthor) {}

    /** 一条顶层评论。createTime 为毫秒时间戳；replyCount 为子回复总数（replies 只包含取到的若干条）。 */
    public record Comment(
            String id,
            String authorName,
            String authorAvatar,
            String content,
            long likesCount,
            long createTime,
            String ipLocation,
            int replyCount,
            List<CommentReply> replies) {}
}
