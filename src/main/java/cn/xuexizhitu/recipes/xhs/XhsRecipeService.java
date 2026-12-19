package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.BridgeLoginQr;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.BridgeStatus;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsCommentsResult;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsNoteDetail;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsSearchItem;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.CommentMeta;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.MediaRef;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.NoteFull;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.NoteRow;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.NoteSummary;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.SearchRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 今日食谱 · 小红书做法：全站共享缓存 + 单飞回源 + 图片转存签名。
 *
 * <ul>
 *   <li>搜索缓存（xhs_recipe_search_cache）与笔记详情缓存（xhs_recipe_note_cache）全站共享，不按用户隔离。</li>
 *   <li>普通读取命中缓存不再回源；管理员 forceRefresh=true 受 refreshCooldownHours 冷却约束。</li>
 *   <li>forceRefresh 回源失败时，若已有旧 READY/FULL 缓存则降级返回旧缓存并标记 stale=true。</li>
 *   <li>详情抓取遇 XHS_TOKEN_EXPIRED 且带 dishName 时，静默重新搜索刷新 xsec_token 后重试一次。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class XhsRecipeService {
    static final int MAX_SEARCH_RESULTS = 20;
    static final int SEARCH_PAGE_SIZE = 10;
    private static final int MAX_COMMENTS = 60;
    private static final int MAX_DISH_CHARS = 80;
    private static final int MAX_CONTENT_CHARS = 30_000;
    private static final int MAX_TAGS = 20;
    private static final int MAX_TAG_CHARS = 60;
    private static final String KEYWORD_SUFFIX = " 做法";
    private static final Pattern TRAILING_PAREN = Pattern.compile("\\s*[（(][^（()）]*[)）]\\s*$");
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u00A0\\u3000]+");
    private static final Pattern CONTROL = Pattern.compile("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]");
    private static final Pattern IMG_INDEX = Pattern.compile("^img_(\\d+)\\.[a-z0-9]+$");

    private final XhsRecipeProperties properties;
    private final XhsRecipeProvider provider;
    private final XhsRecipeRepository repository;
    private final XhsMediaStorage media;

    private final ConcurrentHashMap<String, CompletableFuture<?>> flights = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ DTOs

    public record SearchCardDto(
            String noteId, String title, String authorName, long likesCount, String noteType,
            String coverUrl, String sourceUrl, boolean detailCached) {}

    public record SearchResultDto(
            String queryKey, String dishName, String keyword, boolean fromCache, boolean stale,
            String fetchedAt, String fallbackSearchUrl, List<SearchCardDto> cards,
            int offset, int limit, int total, boolean hasMore) {}

    public record ImageDto(String url, String sourceUrl, String mediaKey) {}

    public record DetailDto(
            String noteId, String title, String authorName, long likesCount, String noteType,
            String content, List<String> tags, List<ImageDto> images, String sourceUrl,
            boolean fromCache, boolean stale, String detailFetchedAt, String fallbackSearchUrl,
            XhsContent.Video video, List<XhsContent.Comment> comments) {}

    /** 独立评论接口的返回：items 为当前缓存的全部评论（最多 60 条），total 为平台总数（未知时等于已加载数）。 */
    public record CommentsDto(List<XhsContent.Comment> items, int total, boolean hasMore, boolean fromCache) {}

    // ------------------------------------------------------------------ public API

    public SearchResultDto searchCards(String dishName, boolean forceRefresh) {
        return searchCards(dishName, forceRefresh, 0, SEARCH_PAGE_SIZE);
    }

    /** 分页读取候选：offset/limit 在「当前这组候选」内切片；缓存耗尽且冷却已过时回源换一组（最多 20 个）。 */
    public SearchResultDto searchCards(String dishName, boolean forceRefresh, int offset, int limit) {
        String dish = normalizeDishName(dishName);
        if (dish.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请输入想查询的菜名");
        }
        String keyword = keywordOf(dish);
        String queryKey = queryKeyOf(keyword);
        int safeOffset = Math.max(0, offset);
        int safeLimit = Math.max(1, Math.min(SEARCH_PAGE_SIZE, limit));
        return singleFlight("search:" + queryKey, () -> doSearch(dish, keyword, queryKey, forceRefresh, safeOffset, safeLimit));
    }

    public DetailDto getNoteDetail(String noteId, String dishName, boolean forceRefresh) {
        if (!XhsMediaStorage.validNoteId(noteId)) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "笔记编号不合法");
        }
        String dish = dishName == null ? "" : normalizeDishName(dishName);
        return singleFlight("detail:" + noteId, () -> doDetail(noteId, dish, forceRefresh));
    }

    /** 评论与详情解耦：more=false 优先读缓存（没有才回源首批）；more=true 才向抓取桥要后续评论。 */
    public CommentsDto getNoteComments(String noteId, String dishName, boolean more) {
        if (!XhsMediaStorage.validNoteId(noteId)) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "笔记编号不合法");
        }
        String dish = dishName == null ? "" : normalizeDishName(dishName);
        return singleFlight("comments:" + noteId, () -> doComments(noteId, dish, more));
    }

    /** 打开小红书面板时预热 Chrome；失败静默忽略，不影响正式搜索。 */
    public void warmBridge() {
        try {
            provider.warm();
        } catch (RuntimeException e) {
            log.debug("XHS warm skipped: {}", e.getMessage());
        }
    }

    public BridgeStatus bridgeStatus() {
        try {
            return provider.status();
        } catch (XhsBridgeException e) {
            throw XhsRecipeErrors.toBusiness(e);
        }
    }

    public BridgeLoginQr bridgeLoginQr() {
        try {
            return provider.loginQr();
        } catch (XhsBridgeException e) {
            throw XhsRecipeErrors.toBusiness(e);
        }
    }

    // ------------------------------------------------------------------ normalization

    /** 菜名归一：去首尾空白、全角空格折算、去尾部（备注）括号、合并空格、截断到 80 字。 */
    public static String normalizeDishName(String raw) {
        if (raw == null) return "";
        String s = CONTROL.matcher(raw).replaceAll("");
        s = WHITESPACE.matcher(s).replaceAll(" ").trim();
        while (true) {
            String next = TRAILING_PAREN.matcher(s).replaceAll("").trim();
            if (next.equals(s)) break;
            s = next;
        }
        s = WHITESPACE.matcher(s).replaceAll(" ").trim();
        if (s.length() > MAX_DISH_CHARS) {
            s = s.substring(0, MAX_DISH_CHARS);
            int lastSpace = s.lastIndexOf(' ');
            if (lastSpace > MAX_DISH_CHARS / 2) s = s.substring(0, lastSpace);
            s = s.trim();
        }
        return s;
    }

    static String keywordOf(String normalizedDish) {
        return normalizedDish + KEYWORD_SUFFIX;
    }

    static String queryKeyOf(String keyword) {
        return "k1:" + keyword;
    }

    public static String fallbackSearchUrl(String keyword) {
        return "https://www.xiaohongshu.com/search_result?keyword="
                + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                + "&source=web_search_result_notes";
    }

    // ------------------------------------------------------------------ search

    private SearchResultDto doSearch(String dish, String keyword, String queryKey, boolean forceRefresh,
                                     int offset, int limit) {
        Optional<SearchRow> existing = repository.findSearch(queryKey);
        boolean hasReady = existing.isPresent() && existing.get().ready() && !existing.get().noteIds().isEmpty();
        int pageOffset = offset;
        if (hasReady) {
            SearchRow row = existing.get();
            if (!forceRefresh) {
                if (pageOffset < row.noteIds().size()) {
                    repository.recordSearchHit(queryKey);
                    return toSearchDto(dish, keyword, row, true, false, pageOffset, limit);
                }
                // 这一组已经全部展示完：冷却允许时回源换一批，冷却中则友好提示
                enforcePoolCooldown(row.lastRefreshAt(), row.noteIds().size());
                pageOffset = 0;
            } else {
                enforceCooldown(row.lastRefreshAt(), keyword, "搜索");
                pageOffset = 0;
            }
        } else if (forceRefresh && existing.isPresent()) {
            enforceCooldown(existing.get().lastRefreshAt(), keyword, "搜索");
            pageOffset = 0;
        } else {
            pageOffset = 0;
        }

        List<XhsSearchItem> items;
        try {
            items = provider.search(keyword, MAX_SEARCH_RESULTS);
        } catch (RuntimeException e) {
            return handleSearchFailure(e, existing, dish, keyword, queryKey, forceRefresh, limit);
        }
        List<XhsSearchItem> clean = dedupeValidItems(items);
        if (clean.isEmpty()) {
            log.info("XHS search returned no usable notes: queryKey={}", queryKey);
            if (hasReady && forceRefresh) {
                return toSearchDto(dish, keyword, existing.get(), true, true, 0, limit);
            }
            repository.upsertSearchFailed(queryKey, keyword, "XHS_NOT_FOUND", "没有找到该菜的小红书做法");
            throw new BusinessException(ErrorCode.XHS_RECIPE_NOT_FOUND, XhsRecipeErrors.friendlyMessage("XHS_NOT_FOUND"));
        }

        List<String> ids = clean.stream().map(XhsSearchItem::noteId).toList();
        Map<String, NoteRow> oldNotes = repository.findNotes(ids);
        for (XhsSearchItem item : clean) {
            NoteRow old = oldNotes.get(item.noteId());
            String coverKey = null;
            boolean needCover = item.coverUrl() != null && !item.coverUrl().isBlank()
                    && (old == null || old.coverMediaKey() == null || old.coverMediaKey().isBlank());
            if (needCover) {
                coverKey = media.downloadCover(item.noteId(), item.coverUrl());
            }
            repository.upsertNoteSummary(new NoteSummary(
                    item.noteId(),
                    cleanText(item.title(), 255),
                    cleanText(item.author(), 100),
                    Math.max(0, item.likesCount()),
                    normalizeNoteType(item.type()),
                    coverKey,
                    sourceUrlFor(item.noteId(), item.sourceUrl(), item.xsecToken()),
                    item.xsecToken()));
        }
        repository.upsertSearchReady(queryKey, keyword, ids);
        SearchRow saved = repository.findSearch(queryKey).orElse(null);
        if (saved == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "做法缓存写入失败");
        }
        return toSearchDto(dish, keyword, saved, false, false, pageOffset, limit);
    }

    private SearchResultDto handleSearchFailure(
            RuntimeException e, Optional<SearchRow> existing, String dish, String keyword,
            String queryKey, boolean forceRefresh, int limit) {
        if (!(e instanceof XhsBridgeException be)) throw e;
        boolean hasReady = existing.isPresent() && existing.get().ready() && !existing.get().noteIds().isEmpty();
        if (hasReady && forceRefresh) {
            log.warn("XHS search refresh failed, serving stale cache: queryKey={} code={}", queryKey, be.code());
            return toSearchDto(dish, keyword, existing.get(), true, true, 0, limit);
        }
        XhsBridgeException mapped = be;
        ErrorCode errorCode = XhsRecipeErrors.errorCode(be.code());
        log.warn("XHS search failed: queryKey={} code={} httpStatus={}", queryKey, be.code(), be.httpStatus());
        if (!hasReady) {
            repository.upsertSearchFailed(queryKey, keyword, mapped.code(), XhsRecipeErrors.friendlyMessage(mapped));
        }
        throw new BusinessException(errorCode, XhsRecipeErrors.friendlyMessage(mapped));
    }

    private List<XhsSearchItem> dedupeValidItems(List<XhsSearchItem> items) {
        if (items == null) return List.of();
        Set<String> seen = new LinkedHashSet<>();
        List<XhsSearchItem> result = new ArrayList<>();
        for (XhsSearchItem item : items) {
            if (item == null || !XhsMediaStorage.validNoteId(item.noteId())) continue;
            if (!seen.add(item.noteId())) continue;
            result.add(item);
            if (result.size() >= MAX_SEARCH_RESULTS) break;
        }
        return result;
    }

    private SearchResultDto toSearchDto(String dish, String keyword, SearchRow row, boolean fromCache, boolean stale,
                                        int offset, int limit) {
        Map<String, NoteRow> notes = repository.findNotes(row.noteIds());
        List<SearchCardDto> cards = new ArrayList<>();
        for (String id : row.noteIds()) {
            NoteRow note = notes.get(id);
            if (note == null) continue;
            String coverUrl = signedMediaUrl(note.coverMediaKey());
            cards.add(new SearchCardDto(
                    note.noteId(), note.title(), note.authorName(), note.likesCount(), note.noteType(),
                    coverUrl, note.sourceUrl(), note.full()));
        }
        int total = cards.size();
        int from = Math.max(0, Math.min(offset, total));
        int to = Math.min(from + limit, total);
        List<SearchCardDto> page = new ArrayList<>(cards.subList(from, to));
        return new SearchResultDto(
                row.queryKey(), dish, keyword, fromCache, stale,
                iso(row.fetchedAt()), fallbackSearchUrl(keyword), page, from, limit, total, to < total);
    }

    // ------------------------------------------------------------------ detail

    private DetailDto doDetail(String noteId, String dish, boolean forceRefresh) {
        Optional<NoteRow> existing = repository.findNote(noteId);
        boolean hasFull = existing.isPresent() && existing.get().full();
        if (hasFull && !forceRefresh) {
            return toDetailDto(existing.get(), dish, true, false);
        }
        if (forceRefresh && existing.isPresent() && existing.get().detailFetchedAt() != null) {
            enforceCooldown(existing.get().detailFetchedAt(), noteId, "详情");
        }

        NoteRow base = existing.orElse(null);
        String token = base == null ? null : base.xsecToken();
        if (isBlank(token) && !dish.isEmpty()) {
            // 没有令牌时先借助搜索刷新一次（命中 READY 缓存则不会回源，此时仍拿不到就按失效处理）
            String keyword = keywordOf(dish);
            try {
                SearchResultDto sr = searchCards(dish, false);
                NoteRow refreshed = repository.findNote(noteId).orElse(null);
                if (refreshed != null) {
                    base = refreshed;
                    token = refreshed.xsecToken();
                }
                if (isBlank(token) && sr.cards().stream().noneMatch(c -> c.noteId().equals(noteId))) {
                    log.info("XHS detail: note not in cached search results: noteId={}", noteId);
                }
            } catch (RuntimeException ignored) {
                // 搜索失败不覆盖后续的错误语义；没有令牌则按链接失效处理
            }
        }
        if (isBlank(token)) {
            throw new BusinessException(ErrorCode.XHS_RECIPE_TOKEN_EXPIRED,
                    XhsRecipeErrors.friendlyMessage("XHS_TOKEN_EXPIRED"));
        }

        XhsNoteDetail detail;
        String usedToken = token;
        try {
            detail = provider.fetchDetail(noteId, token);
        } catch (XhsBridgeException first) {
            if (XhsRecipeErrors.is(first, "XHS_TOKEN_EXPIRED") && !dish.isEmpty()) {
                String newToken = refreshTokenBySearch(dish, noteId, token);
                if (!isBlank(newToken)) {
                    usedToken = newToken;
                    try {
                        detail = provider.fetchDetail(noteId, newToken);
                    } catch (XhsBridgeException second) {
                        return handleDetailFailure(second, existing, noteId, dish, forceRefresh);
                    }
                } else {
                    return handleDetailFailure(first, existing, noteId, dish, forceRefresh);
                }
            } else {
                return handleDetailFailure(first, existing, noteId, dish, forceRefresh);
            }
        }
        if (detail == null) {
            throw new BusinessException(ErrorCode.XHS_RECIPE_NOT_FOUND, XhsRecipeErrors.friendlyMessage("XHS_NOT_FOUND"));
        }
        return saveDetail(noteId, dish, base, detail, usedToken, forceRefresh);
    }

    private DetailDto handleDetailFailure(
            XhsBridgeException e, Optional<NoteRow> existing, String noteId, String dish, boolean forceRefresh) {
        boolean hasFull = existing.isPresent() && existing.get().full();
        if (hasFull && forceRefresh) {
            log.warn("XHS detail refresh failed, serving stale cache: noteId={} code={}", noteId, e.code());
            return toDetailDto(existing.get(), dish, true, true);
        }
        log.warn("XHS detail failed: noteId={} code={} httpStatus={}", noteId, e.code(), e.httpStatus());
        throw new BusinessException(XhsRecipeErrors.errorCode(e.code()), XhsRecipeErrors.friendlyMessage(e));
    }

    /** 令牌过期时静默重新搜索该菜，取出同一 noteId 的新 xsec_token（不覆盖已有搜索缓存）。 */
    private String refreshTokenBySearch(String dish, String noteId, String staleToken) {
        String keyword = keywordOf(dish);
        try {
            List<XhsSearchItem> results = provider.search(keyword, MAX_SEARCH_RESULTS);
            if (results == null) return null;
            for (XhsSearchItem item : results) {
                if (item != null && noteId.equals(item.noteId()) && !isBlank(item.xsecToken())
                        && !item.xsecToken().equals(staleToken)) {
                    return item.xsecToken();
                }
            }
        } catch (XhsBridgeException e) {
            log.warn("XHS token refresh search failed: noteId={} code={}", noteId, e.code());
        }
        return null;
    }

    private DetailDto saveDetail(String noteId, String dish, NoteRow base, XhsNoteDetail detail,
                                 String usedToken, boolean forceRefresh) {
        String title = !isBlank(detail.title()) ? detail.title() : (base != null ? base.title() : "");
        String author = !isBlank(detail.author()) ? detail.author() : (base != null ? base.authorName() : "");
        long likes = detail.likesCount() > 0 ? detail.likesCount() : (base != null ? base.likesCount() : 0);
        String noteType = base != null && base.noteType() != null ? base.noteType() : "normal";
        if (!isBlank(detail.type())) noteType = normalizeNoteType(detail.type());
        else if (detail.video() != null) noteType = "video";
        XhsContent.Video video = detail.video();
        if (video == null && base != null) video = base.video();
        List<XhsContent.Comment> comments = detail.comments() == null ? List.of() : detail.comments();
        if (comments.size() > MAX_COMMENTS) comments = new ArrayList<>(comments.subList(0, MAX_COMMENTS));
        if (comments.isEmpty() && base != null && base.comments() != null) comments = base.comments();
        String sourceUrl = !isBlank(detail.sourceUrl())
                ? detail.sourceUrl()
                : (base != null && !isBlank(base.sourceUrl()) ? base.sourceUrl()
                : sourceUrlFor(noteId, null, usedToken));

        List<String> imageUrls = new ArrayList<>();
        if (detail.images() != null) {
            for (String u : detail.images()) {
                if (u == null || u.isBlank()) continue;
                imageUrls.add(u.trim());
                if (imageUrls.size() >= properties.maxImagesPerNote()) break;
            }
        }
        String coverKey = base == null ? null : base.coverMediaKey();
        if (isBlank(coverKey) && !imageUrls.isEmpty()) {
            coverKey = media.downloadCover(noteId, imageUrls.get(0));
        }
        List<MediaRef> mediaRefs = new ArrayList<>();
        List<String> keys = media.downloadImages(noteId, imageUrls);
        for (String key : keys) {
            int slash = key == null ? -1 : key.indexOf('/');
            if (slash <= 0) continue;
            String fileName = key.substring(slash + 1);
            String source = null;
            var m = IMG_INDEX.matcher(fileName);
            if (m.matches()) {
                try {
                    int idx = Integer.parseInt(m.group(1));
                    if (idx >= 0 && idx < imageUrls.size()) source = imageUrls.get(idx);
                } catch (NumberFormatException ignored) {
                    // keep null
                }
            }
            mediaRefs.add(new MediaRef(key, source));
        }
        List<String> tags = normalizeTags(detail.tags());
        String content = cleanContent(detail.desc());

        repository.upsertNoteFull(new NoteFull(
                noteId, cleanText(title, 255), cleanText(author, 100), Math.max(0, likes), noteType,
                coverKey, sourceUrl, usedToken, content, tags, mediaRefs, video, List.copyOf(comments)));

        NoteRow saved = repository.findNote(noteId).orElse(null);
        if (saved == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "做法缓存写入失败");
        }
        if (!forceRefresh) {
            log.debug("XHS detail fetched: noteId={} images={}", noteId, mediaRefs.size());
        }
        return toDetailDto(saved, dish, false, false);
    }

    private DetailDto toDetailDto(NoteRow note, String dish, boolean fromCache, boolean stale) {
        List<ImageDto> images = new ArrayList<>();
        if (note.images() != null) {
            for (MediaRef ref : note.images()) {
                if (ref == null) continue;
                String url = signedMediaUrl(ref.mediaKey());
                if (url == null) continue;
                images.add(new ImageDto(url, ref.sourceUrl(), ref.mediaKey()));
            }
        }
        String fallback = dish.isEmpty() ? null : fallbackSearchUrl(keywordOf(dish));
        return new DetailDto(
                note.noteId(), note.title(), note.authorName(), note.likesCount(), note.noteType(),
                note.content() == null ? "" : note.content(), note.tags() == null ? List.of() : note.tags(),
                images, note.sourceUrl(), fromCache, stale, iso(note.detailFetchedAt()), fallback,
                note.video(), note.comments() == null ? List.of() : note.comments());
    }

    // ------------------------------------------------------------------ comments

    private CommentsDto doComments(String noteId, String dish, boolean more) {
        Optional<NoteRow> existing = repository.findNote(noteId);
        if (existing.isEmpty()) {
            throw new BusinessException(ErrorCode.XHS_RECIPE_NOT_FOUND, "笔记详情还没加载，请稍后再试");
        }
        NoteRow note = existing.get();
        List<XhsContent.Comment> cached = note.comments() == null ? List.of() : note.comments();
        Optional<CommentMeta> metaOpt = repository.findCommentMeta(noteId);
        CommentMeta meta = metaOpt.orElse(null);
        if (!more && !cached.isEmpty()) {
            int total = meta != null && meta.total() > 0 ? Math.max(meta.total(), cached.size()) : cached.size();
            boolean hasMore = meta != null
                    ? (meta.hasMore() && cached.size() < MAX_COMMENTS)
                    : cached.size() < MAX_COMMENTS;
            return new CommentsDto(cached, total, hasMore, true);
        }
        if (more && ((meta != null && !meta.hasMore()) || cached.size() >= MAX_COMMENTS)) {
            int total = meta != null && meta.total() > 0 ? Math.max(meta.total(), cached.size()) : cached.size();
            return new CommentsDto(cached, total, false, true);
        }

        String token = note.xsecToken();
        if (isBlank(token) && !dish.isEmpty()) {
            try {
                searchCards(dish, false);
                NoteRow refreshed = repository.findNote(noteId).orElse(null);
                if (refreshed != null) {
                    note = refreshed;
                    token = refreshed.xsecToken();
                    if (refreshed.comments() != null && !refreshed.comments().isEmpty()) cached = refreshed.comments();
                }
            } catch (RuntimeException ignored) {
                // 搜索刷新失败不覆盖后面的错误语义
            }
        }
        if (isBlank(token)) {
            throw new BusinessException(ErrorCode.XHS_RECIPE_TOKEN_EXPIRED,
                    XhsRecipeErrors.friendlyMessage("XHS_TOKEN_EXPIRED"));
        }

        List<String> knownIds = new ArrayList<>();
        for (XhsContent.Comment c : cached) {
            if (c != null && c.id() != null && !c.id().isBlank()) knownIds.add(c.id());
        }
        XhsCommentsResult result;
        String usedToken = token;
        try {
            result = provider.fetchComments(noteId, token, knownIds, 2);
        } catch (XhsBridgeException first) {
            if (XhsRecipeErrors.is(first, "XHS_TOKEN_EXPIRED") && !dish.isEmpty()) {
                String newToken = refreshTokenBySearch(dish, noteId, token);
                if (isBlank(newToken)) throw XhsRecipeErrors.toBusiness(first);
                usedToken = newToken;
                try {
                    result = provider.fetchComments(noteId, newToken, knownIds, 2);
                } catch (XhsBridgeException second) {
                    log.warn("XHS comments failed: noteId={} code={} httpStatus={}", noteId, second.code(), second.httpStatus());
                    throw XhsRecipeErrors.toBusiness(second);
                }
            } else {
                log.warn("XHS comments failed: noteId={} code={} httpStatus={}", noteId, first.code(), first.httpStatus());
                throw XhsRecipeErrors.toBusiness(first);
            }
        }
        if (result == null) {
            result = new XhsCommentsResult(List.of(), 0, false);
        }
        LinkedHashMap<String, XhsContent.Comment> merged = new LinkedHashMap<>();
        for (XhsContent.Comment c : cached) {
            if (c != null && c.id() != null && !c.id().isBlank()) merged.putIfAbsent(c.id(), c);
        }
        int before = merged.size();
        if (result.items() != null) {
            for (XhsContent.Comment c : result.items()) {
                if (c == null || isBlank(c.id()) || isBlank(c.content())) continue;
                if (merged.size() >= MAX_COMMENTS) break;
                merged.putIfAbsent(c.id(), c);
            }
        }
        List<XhsContent.Comment> list = List.copyOf(merged.values());
        int baseTotal = meta != null ? meta.total() : 0;
        int total = result.total() > 0 ? Math.max(result.total(), list.size())
                : Math.max(baseTotal, list.size());
        int added = list.size() - before;
        boolean hasMore = result.hasMore() && list.size() < MAX_COMMENTS && (!more || added > 0);
        repository.updateNoteComments(noteId, list);
        repository.upsertCommentMeta(noteId, total, hasMore);
        if (!more) {
            log.debug("XHS comments fetched: noteId={} added={} total={} token={}", noteId, added, total,
                    usedToken.equals(token) ? "same" : "refreshed");
        }
        return new CommentsDto(list, total, hasMore, false);
    }

    // ------------------------------------------------------------------ helpers

    private void enforceCooldown(LocalDateTime lastRefreshAtUtc, String target, String scope) {
        if (lastRefreshAtUtc == null) return;
        int cooldownHours = "详情".equals(scope) ? detailCooldownHours() : searchCooldownHours();
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime nextAllowed = lastRefreshAtUtc.plusHours(cooldownHours);
        if (nextAllowed.isAfter(nowUtc)) {
            long minutes = Math.max(1, Math.min(Duration.between(nowUtc, nextAllowed).toMinutes(), cooldownHours * 60L));
            long hours = (minutes + 59) / 60;
            throw new BusinessException(ErrorCode.INVALID_PARAMETER,
                    "该菜谱 " + cooldownHours + " 小时内只能刷新一次，请约 " + hours + " 小时后再试");
        }
    }

    private void enforcePoolCooldown(LocalDateTime lastRefreshAtUtc, int total) {
        if (lastRefreshAtUtc == null) return;
        int cooldownHours = searchCooldownHours();
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        LocalDateTime nextAllowed = lastRefreshAtUtc.plusHours(cooldownHours);
        if (nextAllowed.isAfter(nowUtc)) {
            long minutes = Math.max(1, Duration.between(nowUtc, nextAllowed).toMinutes());
            long hours = (minutes + 59) / 60;
            throw new BusinessException(ErrorCode.INVALID_PARAMETER,
                    "已看完缓存中的 " + total + " 个备选，该菜谱 " + cooldownHours
                            + " 小时内只能刷新一次，请约 " + hours + " 小时后再试");
        }
    }

    /** 搜索/备选池缓存至少 1 天（可配置），不低于既有刷新冷却。 */
    private int searchCooldownHours() {
        return Math.max(properties.refreshCooldownHours(), properties.searchCacheHours());
    }

    /** 详情缓存至少 7 天（可配置）。 */
    private int detailCooldownHours() {
        return Math.max(properties.refreshCooldownHours(), properties.detailCacheDays() * 24);
    }

    String signedMediaUrl(String mediaKey) {
        if (mediaKey == null || mediaKey.isBlank()) return null;
        int slash = mediaKey.indexOf('/');
        if (slash <= 0) return null;
        String noteId = mediaKey.substring(0, slash);
        String fileName = mediaKey.substring(slash + 1);
        if (!XhsMediaStorage.validNoteId(noteId) || !XhsMediaStorage.validFileName(fileName)) return null;
        return media.signUrl(noteId, fileName);
    }

    static String sourceUrlFor(String noteId, String sourceUrl, String token) {
        if (!isBlank(sourceUrl)) return sourceUrl;
        String base = "https://www.xiaohongshu.com/explore/" + noteId;
        return isBlank(token) ? base : base + "?xsec_token=" + token + "&xsec_source=pc_search";
    }

    private static String normalizeNoteType(String type) {
        if (type == null) return "normal";
        String t = type.trim().toLowerCase(Locale.ROOT);
        return switch (t) {
            case "video", "normal" -> t;
            default -> "normal";
        };
    }

    private static List<String> normalizeTags(List<String> raw) {
        if (raw == null) return List.of();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String tag : raw) {
            if (tag == null) continue;
            String t = cleanText(tag, MAX_TAG_CHARS);
            if (t.isEmpty()) continue;
            seen.add(t);
            if (seen.size() >= MAX_TAGS) break;
        }
        return new ArrayList<>(seen);
    }

    private static String cleanText(String raw, int maxChars) {
        if (raw == null) return "";
        String s = CONTROL.matcher(raw).replaceAll("");
        s = WHITESPACE.matcher(s).replaceAll(" ").trim();
        if (s.length() > maxChars) s = s.substring(0, maxChars).trim();
        return s;
    }

    private static String cleanContent(String raw) {
        if (raw == null) return "";
        String s = CONTROL.matcher(raw).replaceAll("");
        s = s.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (s.length() > MAX_CONTENT_CHARS) s = s.substring(0, MAX_CONTENT_CHARS);
        return s;
    }

    private static String iso(LocalDateTime utc) {
        return utc == null ? null : utc.atOffset(ZoneOffset.UTC).toInstant().toString();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    @SuppressWarnings("unchecked")
    private <T> T singleFlight(String key, java.util.function.Supplier<T> supplier) {
        CompletableFuture<T> mine = new CompletableFuture<>();
        CompletableFuture<?> existing = flights.putIfAbsent(key, mine);
        if (existing != null) {
            try {
                return (T) existing.join();
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof RuntimeException re) throw re;
                throw new IllegalStateException("XHS single-flight failed", cause);
            }
        }
        try {
            T result = supplier.get();
            mine.complete(result);
            return result;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            flights.remove(key, mine);
        }
    }
}
