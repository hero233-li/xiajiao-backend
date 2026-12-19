package cn.xuexizhitu.recipes.xhs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 小红书做法缓存的全站共享存取（xhs_recipe_search_cache / xhs_recipe_note_cache）。
 * 所有时间列均以 UTC 墙钟写入（UTC_TIMESTAMP(6)），读取为 LocalDateTime（不做时区换算）。
 */
@Repository
public class XhsRecipeRepository {
    public static final String STATUS_READY = "READY";
    public static final String STATUS_FAILED = "FAILED";
    public static final String DETAIL_SUMMARY_ONLY = "SUMMARY_ONLY";
    public static final String DETAIL_FULL = "FULL";

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final TypeReference<List<MediaRef>> MEDIA_LIST = new TypeReference<>() {};
    private static final TypeReference<XhsContent.Video> VIDEO = new TypeReference<>() {};
    private static final TypeReference<List<XhsContent.Comment>> COMMENTS = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public XhsRecipeRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** 详情图引用：mediaKey 指向已转存到本机的文件，sourceUrl 为小红书原图地址。 */
    public record MediaRef(String mediaKey, String sourceUrl) {}

    public record SearchRow(
            String queryKey,
            String keyword,
            String status,
            List<String> noteIds,
            String errorCode,
            String errorMessage,
            long hitCount,
            LocalDateTime lastRefreshAt,
            LocalDateTime fetchedAt) {
        public boolean ready() {
            return STATUS_READY.equals(status);
        }
    }

    public record NoteRow(
            String noteId,
            String title,
            String authorName,
            long likesCount,
            String noteType,
            String coverMediaKey,
            String sourceUrl,
            String xsecToken,
            String detailStatus,
            String content,
            List<String> tags,
            List<MediaRef> images,
            XhsContent.Video video,
            List<XhsContent.Comment> comments,
            LocalDateTime detailFetchedAt) {
        public boolean full() {
            return DETAIL_FULL.equals(detailStatus);
        }
    }

    /** 搜索清单里的笔记摘要（用于摘要级 upsert，不清空已抓取的详情）。 */
    public record NoteSummary(
            String noteId,
            String title,
            String authorName,
            long likesCount,
            String noteType,
            String coverMediaKey,
            String sourceUrl,
            String xsecToken) {}

    /** 详情抓取后的完整笔记（FULL）。 */
    public record NoteFull(
            String noteId,
            String title,
            String authorName,
            long likesCount,
            String noteType,
            String coverMediaKey,
            String sourceUrl,
            String xsecToken,
            String content,
            List<String> tags,
            List<MediaRef> images,
            XhsContent.Video video,
            List<XhsContent.Comment> comments) {}

    /** 评论的独立缓存元数据（是否还有更多、平台总数、最近抓取时间）。 */
    public record CommentMeta(int total, boolean hasMore, LocalDateTime fetchedAt) {}

    /** 供启动回填历史标题使用的精简笔记行。 */
    public record NoteTitleRow(String noteId, String title, String content) {}

    // ---------------------------------------------------------------- search cache

    public Optional<SearchRow> findSearch(String queryKey) {
        List<SearchRow> rows = jdbc.query(
                "SELECT query_key, keyword, status, note_ids_json, error_code, error_message, hit_count, "
                        + "last_refresh_at, fetched_at FROM xhs_recipe_search_cache WHERE query_key = ?",
                (rs, i) -> mapSearch(rs), queryKey);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void upsertSearchReady(String queryKey, String keyword, List<String> noteIds) {
        String idsJson = writeJson(noteIds);
        jdbc.update(
                "INSERT INTO xhs_recipe_search_cache "
                        + "(query_key, keyword, status, note_ids_json, error_code, error_message, hit_count, "
                        + "last_refresh_at, fetched_at, updated_at) "
                        + "VALUES (?, ?, 'READY', ?, NULL, NULL, 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE keyword = VALUES(keyword), status = 'READY', "
                        + "note_ids_json = VALUES(note_ids_json), error_code = NULL, error_message = NULL, "
                        + "last_refresh_at = UTC_TIMESTAMP(6), fetched_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)",
                queryKey, keyword, idsJson);
    }

    /** 回源失败且没有可用旧缓存时，把失败记录到搜索缓存（同一 query 的旧 READY 缓存由服务层保留）。 */
    public void upsertSearchFailed(String queryKey, String keyword, String errorCode, String errorMessage) {
        jdbc.update(
                "INSERT INTO xhs_recipe_search_cache "
                        + "(query_key, keyword, status, note_ids_json, error_code, error_message, hit_count, "
                        + "last_refresh_at, fetched_at, updated_at) "
                        + "VALUES (?, ?, 'FAILED', '[]', ?, ?, 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE keyword = VALUES(keyword), status = 'FAILED', "
                        + "note_ids_json = '[]', error_code = VALUES(error_code), error_message = VALUES(error_message), "
                        + "last_refresh_at = UTC_TIMESTAMP(6), fetched_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)",
                queryKey, keyword, truncate(errorCode, 64), truncate(errorMessage, 255));
    }

    public void recordSearchHit(String queryKey) {
        jdbc.update("UPDATE xhs_recipe_search_cache SET hit_count = hit_count + 1 WHERE query_key = ?", queryKey);
    }

    /**
     * 把一条已看过的 FULL 笔记加入对应菜名的候选池（放最前，最多 60 条）。
     * 已有 READY 池只改 note_ids_json，不刷新 last_refresh_at，避免影响回源冷却。
     */
    public void prependToSearchReady(String queryKey, String keyword, String noteId) {
        Optional<SearchRow> existing = findSearch(queryKey);
        if (existing.isPresent() && existing.get().ready()) {
            List<String> ids = new ArrayList<>();
            ids.add(noteId);
            for (String id : existing.get().noteIds()) {
                if (!ids.contains(id)) ids.add(id);
                if (ids.size() >= XhsRecipeService.MAX_SEARCH_RESULTS) break;
            }
            if (!ids.equals(existing.get().noteIds())) {
                jdbc.update(
                        "UPDATE xhs_recipe_search_cache SET note_ids_json = ?, status = 'READY', "
                                + "error_code = NULL, error_message = NULL, updated_at = UTC_TIMESTAMP(6) "
                                + "WHERE query_key = ?",
                        writeJson(ids), queryKey);
            }
            return;
        }
        upsertSearchReady(queryKey, keyword, List.of(noteId));
    }

    // ---------------------------------------------------------------- note cache

    public Optional<NoteRow> findNote(String noteId) {
        List<NoteRow> rows = jdbc.query(
                "SELECT note_id, title, author_name, likes_count, note_type, cover_media_key, source_url, xsec_token, "
                        + "detail_status, content, tags_json, images_json, video_json, comments_json, detail_fetched_at "
                        + "FROM xhs_recipe_note_cache WHERE note_id = ?",
                (rs, i) -> mapNote(rs), noteId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /** 按给定 id 顺序返回存在的笔记行（缺失的跳过）。 */
    public Map<String, NoteRow> findNotes(List<String> noteIds) {
        if (noteIds == null || noteIds.isEmpty()) return Collections.emptyMap();
        String placeholders = String.join(",", Collections.nCopies(noteIds.size(), "?"));
        List<NoteRow> rows = jdbc.query(
                "SELECT note_id, title, author_name, likes_count, note_type, cover_media_key, source_url, xsec_token, "
                        + "detail_status, content, tags_json, images_json, video_json, comments_json, detail_fetched_at "
                        + "FROM xhs_recipe_note_cache WHERE note_id IN (" + placeholders + ")",
                (rs, i) -> mapNote(rs), noteIds.toArray());
        Map<String, NoteRow> byId = new LinkedHashMap<>();
        for (NoteRow row : rows) byId.put(row.noteId(), row);
        Map<String, NoteRow> ordered = new LinkedHashMap<>();
        for (String id : noteIds) {
            NoteRow row = byId.get(id);
            if (row != null) ordered.put(id, row);
        }
        return ordered;
    }

    /** 摘要级 upsert：只更新标题/作者/点赞/类型/封面/来源/令牌，不动 detail_status/content/tags/images。 */
    public void upsertNoteSummary(NoteSummary n) {
        jdbc.update(
                "INSERT INTO xhs_recipe_note_cache "
                        + "(note_id, title, author_name, likes_count, note_type, cover_media_key, source_url, xsec_token, "
                        + "detail_status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'SUMMARY_ONLY', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE title = IF(detail_status = 'FULL', title, VALUES(title)), author_name = VALUES(author_name), "
                        + "likes_count = VALUES(likes_count), note_type = VALUES(note_type), "
                        + "cover_media_key = IF(VALUES(cover_media_key) IS NULL OR VALUES(cover_media_key) = '', cover_media_key, VALUES(cover_media_key)), "
                        + "source_url = VALUES(source_url), "
                        + "xsec_token = IF(VALUES(xsec_token) IS NULL OR VALUES(xsec_token) = '', xsec_token, VALUES(xsec_token)), "
                        + "updated_at = UTC_TIMESTAMP(6)",
                n.noteId(), truncate(n.title(), 255), truncate(n.authorName(), 100), Math.max(0, n.likesCount()),
                truncate(n.noteType() == null ? "normal" : n.noteType(), 20), n.coverMediaKey(),
                truncate(n.sourceUrl(), 500), truncateNullable(n.xsecToken(), 512));
    }

    /** 详情抓取完成后写入 FULL 状态（若之前没有摘要行则一并写入摘要字段）。 */
    public void upsertNoteFull(NoteFull n) {
        jdbc.update(
                "INSERT INTO xhs_recipe_note_cache "
                        + "(note_id, title, author_name, likes_count, note_type, cover_media_key, source_url, xsec_token, "
                        + "detail_status, content, tags_json, images_json, video_json, comments_json, detail_fetched_at, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'FULL', ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE title = VALUES(title), author_name = VALUES(author_name), "
                        + "likes_count = VALUES(likes_count), note_type = VALUES(note_type), "
                        + "cover_media_key = IF(cover_media_key IS NULL OR cover_media_key = '', VALUES(cover_media_key), cover_media_key), "
                        + "source_url = VALUES(source_url), "
                        + "xsec_token = IF(VALUES(xsec_token) IS NULL OR VALUES(xsec_token) = '', xsec_token, VALUES(xsec_token)), "
                        + "detail_status = 'FULL', content = VALUES(content), tags_json = VALUES(tags_json), "
                        + "images_json = VALUES(images_json), video_json = VALUES(video_json), comments_json = VALUES(comments_json), "
                        + "detail_fetched_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)",
                n.noteId(), truncate(n.title() == null ? "" : n.title(), 255),
                truncate(n.authorName() == null ? "" : n.authorName(), 100), Math.max(0, n.likesCount()),
                truncate(n.noteType() == null ? "normal" : n.noteType(), 20), n.coverMediaKey(),
                truncate(n.sourceUrl() == null ? "" : n.sourceUrl(), 500), truncateNullable(n.xsecToken(), 512),
                n.content() == null ? "" : n.content(), writeJson(n.tags() == null ? List.of() : n.tags()),
                writeJson(n.images() == null ? List.of() : n.images()),
                n.video() == null ? null : writeJson(n.video()),
                writeJson(n.comments() == null ? List.of() : n.comments()));
    }

    public void saveCover(String noteId, String coverMediaKey) {
        jdbc.update("UPDATE xhs_recipe_note_cache SET cover_media_key = ?, updated_at = UTC_TIMESTAMP(6) WHERE note_id = ?",
                coverMediaKey, noteId);
    }

    public void updateNoteComments(String noteId, List<XhsContent.Comment> comments) {
        jdbc.update("UPDATE xhs_recipe_note_cache SET comments_json = ?, updated_at = UTC_TIMESTAMP(6) WHERE note_id = ?",
                writeJson(comments == null ? List.of() : comments), noteId);
    }

    /** 从正文提取到真正菜名后，回填历史 FULL 行的标题。 */
    public int updateNoteTitle(String noteId, String title) {
        return jdbc.update("UPDATE xhs_recipe_note_cache SET title = ?, updated_at = UTC_TIMESTAMP(6) WHERE note_id = ?",
                truncate(title == null ? "" : title, 255), noteId);
    }

    /** 所有 FULL 笔记的标题与正文，供启动时全量重算泛化标题。 */
    public List<NoteTitleRow> listFullNoteTitles() {
        return jdbc.query(
                "SELECT note_id, title, content FROM xhs_recipe_note_cache WHERE detail_status = 'FULL'",
                (rs, i) -> new NoteTitleRow(rs.getString("note_id"), rs.getString("title"), rs.getString("content")));
    }

    /** 找出目录中最长的、被给定文本包含的菜名。 */
    public String findCatalogNameContainedIn(String text) {
        if (text == null || text.isBlank()) return null;
        String found = queryCatalogNameContainedIn(text);
        if (found != null) return found;
        String simplified = text.replaceAll("[拌配和与的之\\s]", "");
        if (!simplified.equals(text)) return queryCatalogNameContainedIn(simplified);
        return null;
    }

    private String queryCatalogNameContainedIn(String text) {
        List<String> names = jdbc.query(
                "SELECT name FROM recipe_catalog WHERE name IS NOT NULL AND name <> '' "
                        + "AND ? LIKE CONCAT('%', name, '%') ORDER BY CHAR_LENGTH(name) DESC, heat DESC LIMIT 1",
                (rs, i) -> rs.getString(1), text);
        return names.isEmpty() ? null : names.get(0);
    }

    /** 按菜名（或其拆分出的主要食材词）找已缓存的 FULL 笔记。 */
    public List<String> findFullNoteIdsByTerms(List<String> terms, int limit) {
        if (terms == null || terms.isEmpty() || limit <= 0) return List.of();
        List<String> effective = new ArrayList<>();
        for (String t : terms) {
            if (t != null && !t.isBlank() && !effective.contains(t)) effective.add(t);
            if (effective.size() >= 6) break;
        }
        if (effective.isEmpty()) return List.of();
        String where = String.join(" OR ", Collections.nCopies(effective.size(), "title LIKE ?"));
        List<Object> args = new ArrayList<>();
        for (String t : effective) args.add("%" + t + "%");
        args.add(limit);
        return jdbc.query(
                "SELECT note_id FROM xhs_recipe_note_cache WHERE detail_status = 'FULL' AND (" + where + ") "
                        + "ORDER BY likes_count DESC, detail_fetched_at DESC LIMIT ?",
                (rs, i) -> rs.getString(1), args.toArray());
    }

    /** READY 候选池（供批量补齐旧 20 条池时读取）。 */
    public List<SearchRow> listReadySearches() {
        return jdbc.query(
                "SELECT query_key, keyword, status, note_ids_json, error_code, error_message, hit_count, "
                        + "last_refresh_at, fetched_at FROM xhs_recipe_search_cache WHERE status = 'READY' "
                        + "ORDER BY updated_at ASC",
                (rs, i) -> mapSearch(rs));
    }

    public Optional<CommentMeta> findCommentMeta(String noteId) {
        List<CommentMeta> rows = jdbc.query(
                "SELECT total, has_more, fetched_at FROM xhs_recipe_comment_meta WHERE note_id = ?",
                (rs, i) -> new CommentMeta(
                        rs.getInt("total"),
                        rs.getBoolean("has_more"),
                        rs.getObject("fetched_at", LocalDateTime.class)),
                noteId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public void upsertCommentMeta(String noteId, int total, boolean hasMore) {
        jdbc.update(
                "INSERT INTO xhs_recipe_comment_meta (note_id, total, has_more, fetched_at, updated_at) "
                        + "VALUES (?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE total = VALUES(total), has_more = VALUES(has_more), "
                        + "fetched_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)",
                noteId, Math.max(0, total), hasMore);
    }

    // ---------------------------------------------------------------- mapping / json

    private SearchRow mapSearch(ResultSet rs) throws SQLException {
        LocalDateTime last = rs.getObject("last_refresh_at", LocalDateTime.class);
        LocalDateTime fetched = rs.getObject("fetched_at", LocalDateTime.class);
        return new SearchRow(
                rs.getString("query_key"),
                rs.getString("keyword"),
                rs.getString("status"),
                readJson(rs.getString("note_ids_json"), STRING_LIST, List.of()),
                rs.getString("error_code"),
                rs.getString("error_message"),
                rs.getLong("hit_count"),
                last,
                fetched);
    }

    private NoteRow mapNote(ResultSet rs) throws SQLException {
        LocalDateTime detailFetched = rs.getObject("detail_fetched_at", LocalDateTime.class);
        return new NoteRow(
                rs.getString("note_id"),
                rs.getString("title"),
                rs.getString("author_name"),
                rs.getLong("likes_count"),
                rs.getString("note_type"),
                rs.getString("cover_media_key"),
                rs.getString("source_url"),
                rs.getString("xsec_token"),
                rs.getString("detail_status"),
                rs.getString("content"),
                readJson(rs.getString("tags_json"), STRING_LIST, List.of()),
                readJson(rs.getString("images_json"), MEDIA_LIST, List.of()),
                readJson(rs.getString("video_json"), VIDEO, null),
                readJson(rs.getString("comments_json"), COMMENTS, List.of()),
                detailFetched);
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize XHS cache JSON", e);
        }
    }

    private <T> T readJson(String raw, TypeReference<T> type, T fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return json.readValue(raw, type);
        } catch (JsonProcessingException e) {
            return fallback;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String truncateNullable(String s, int max) {
        if (s == null || s.isBlank()) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
