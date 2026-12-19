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
    static final int MAX_SEARCH_RESULTS = 60;
    static final int INITIAL_CANDIDATE_COUNT = 20;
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
    private static final Pattern XHS_TOPIC_TAG = Pattern.compile("#[^#\\s\\[\\]]{1,60}\\[话题\\]#");
    private static final Pattern XHS_LEGACY_TAG = Pattern.compile("#[^#\\s]{1,50}#");
    private static final Pattern BRACKET_EXPR = Pattern.compile("\\[[^\\[\\]\\n]{1,20}\\]");
    private static final Pattern DECORATIVE = Pattern.compile("[\\p{So}\\p{Sk}\\p{Sm}\\p{Cs}\\p{Cn}\\uFE0F\\u200D]");
    private static final Pattern DATE_PREFIX = Pattern.compile("^(20\\d{2}[-/.年]?\\d{1,2}[-/.月]?\\d{1,2}日?[\\s:：-]*)");
    private static final Pattern TITLE_NOISE = Pattern.compile("[\\s\\p{Punct}，。！？!?～~、：:；;｜|（）()【】\\[\\]…]+");
    private static final Pattern MEAL_TITLE = Pattern.compile("(?:今天|今日|今晚|我们|我)*(?:吃|早餐|午餐|晚餐|夜宵|便当|低卡餐|减脂餐|轻食|[：:，,\\s])+");
    private static final Pattern TODAY_EAT = Pattern.compile("(?:今天|今日|今晚)(?:我们|我)?吃(?:什么|啥)?[：:，,\\s]*([^\\n，,。；;!?！？]{2,24})");
    private static final Pattern TODAY_MEAL = Pattern.compile("(?:今天|今日|今晚)(?:低卡餐|减脂餐|早餐|午餐|晚餐|便当|一人食|轻食)[：:，,\\s]*([^\\n，,。；;!?！？]{2,30})");
    private static final Pattern SUPER_GOOD = Pattern.compile("(?:巨|超|很|太|特别)好吃的([^，,。；;!?！？\\n]{2,24})");
    private static final Pattern DINNER_LIST = Pattern.compile("(?:今天|今日|今晚)(?:的)?(?:早餐|午餐|晚餐|便当|食谱|菜谱)?[：:][\\s\\S]{0,40}?(?:[\\u4e00-\\u9fa5]{2,24})");
    private static final Pattern FOOD_HINT = Pattern.compile("(?:饭|面|粉|粥|汤|煲|锅|饼|包|饺|卷|糕|酥|碗|沙拉|三明治|吐司|意面|披萨|咖喱|寿司|鸡|鸭|鱼|虾|肉|蛋|豆腐|豆|菜|瓜|茄|菇|笋|藕|牛|羊|猪|排骨|里脊|翅|燕麦|牛奶|蓝莓|土豆|番茄|西兰花|萝卜)");
    private static final Pattern NOT_DISH = Pattern.compile("(?:什么|怎么|今天|今日|好吃|教程|配方|做法|分享|喜欢|真的|一定|食谱|安排|日记|日常|记录|vlog|Tips|早餐|午餐|晚餐|减脂|低卡|掉秤|吃播|合集|挑战|备选|步骤|打卡|更新|收藏|码住|姐妹|家人)");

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
        List<String> linkedIds = repository.findFullNoteIdsByTerms(dishSearchTerms(dish), MAX_SEARCH_RESULTS);
        SearchRow cachedRow = existing.orElse(null);
        if (!forceRefresh) {
            List<String> current = cachedRow != null && cachedRow.ready() ? cachedRow.noteIds() : List.of();
            List<String> merged = mergeIds(linkedIds, current, MAX_SEARCH_RESULTS);
            if (!merged.isEmpty()
                    && (cachedRow == null || !cachedRow.ready() || !merged.equals(current))) {
                repository.upsertSearchReady(queryKey, keyword, merged);
                existing = repository.findSearch(queryKey);
                cachedRow = existing.orElse(cachedRow);
            }
        }
        boolean hasReady = cachedRow != null && cachedRow.ready() && !cachedRow.noteIds().isEmpty();
        int pageOffset = offset;
        if (hasReady) {
            SearchRow row = cachedRow;
            if (!forceRefresh) {
                if (pageOffset < row.noteIds().size()) {
                    repository.recordSearchHit(queryKey);
                    return toSearchDto(dish, keyword, row, true, false, pageOffset, limit);
                }
                // 默认候选池刷完后继续刷，回源抓取新一批小红书搜索结果；抓取桥自身仍有限频与风控冷却。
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

        List<String> cleanIds = clean.stream().map(XhsSearchItem::noteId).toList();
        List<String> ids = mergeIds(linkedIds, cleanIds, MAX_SEARCH_RESULTS);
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
            String title = preferredTitle(note.title(), note.full() ? note.content() : null, note.full());
            if (isVagueTitle(title)) continue;
            String coverUrl = signedMediaUrl(note.coverMediaKey());
            cards.add(new SearchCardDto(
                    note.noteId(), title,
                    note.authorName(), note.likesCount(), note.noteType(),
                    coverUrl, note.sourceUrl(), note.full()));
        }
        cards = orderDefaultCandidates(cards);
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
            attachFullNoteToDish(noteId, dish, existing.get().title());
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
        title = preferredTitle(title, content, true);

        repository.upsertNoteFull(new NoteFull(
                noteId, cleanText(title, 255), cleanText(author, 100), Math.max(0, likes), noteType,
                coverKey, sourceUrl, usedToken, content, tags, mediaRefs, video, List.copyOf(comments)));
        attachFullNoteToDish(noteId, dish, title);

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
        String content = note.content() == null ? "" : cleanContent(note.content());
        return new DetailDto(
                note.noteId(), preferredTitle(note.title(), content, note.full()), note.authorName(),
                note.likesCount(), note.noteType(),
                content, note.tags() == null ? List.of() : note.tags(),
                images, note.sourceUrl(), fromCache, stale, iso(note.detailFetchedAt()), fallback,
                note.video(), note.comments() == null ? List.of() : note.comments());
    }

    /** 把用户实际打开过的 FULL 笔记挂到对应菜名的候选池，之后直接打开即可看到缓存内容。 */
    private void attachFullNoteToDish(String noteId, String dish, String title) {
        String candidate = repository.findCatalogNameContainedIn(title == null ? "" : title);
        if (isBlank(candidate)) candidate = normalizeDishName(dish);
        if (isBlank(candidate)) return;
        String keyword = keywordOf(candidate);
        repository.prependToSearchReady(queryKeyOf(keyword), keyword, noteId);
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

    /** 列表首屏 20 个候选：已看过的（detailCached）优先保留，其余图文/视频尽量各 10 个（按热度）。 */
    private static List<SearchCardDto> orderDefaultCandidates(List<SearchCardDto> cards) {
        List<SearchCardDto> byHeat = new ArrayList<>(cards);
        byHeat.sort((a, b) -> Long.compare(b.likesCount(), a.likesCount()));
        List<SearchCardDto> ordered = new ArrayList<>(cards.size());
        Set<String> placed = new LinkedHashSet<>();
        int placedNormal = 0;
        int placedVideo = 0;
        for (SearchCardDto card : byHeat) {
            if (card.detailCached() && placed.add(card.noteId()) && ordered.size() < INITIAL_CANDIDATE_COUNT) {
                ordered.add(card);
                if ("normal".equals(card.noteType())) placedNormal++;
                else placedVideo++;
            }
        }
        List<SearchCardDto> normals = byHeat.stream()
                .filter(c -> "normal".equals(c.noteType())).toList();
        List<SearchCardDto> videos = byHeat.stream()
                .filter(c -> !"normal".equals(c.noteType())).toList();
        int half = INITIAL_CANDIDATE_COUNT / 2;
        int normalIndex = 0;
        int videoIndex = 0;
        while (ordered.size() < INITIAL_CANDIDATE_COUNT
                && (placedNormal < half || placedVideo < half)) {
            boolean added = false;
            while (placedNormal < half && normalIndex < normals.size()) {
                SearchCardDto card = normals.get(normalIndex++);
                if (placed.add(card.noteId())) {
                    ordered.add(card);
                    placedNormal++;
                    added = true;
                    break;
                }
            }
            while (placedVideo < half && videoIndex < videos.size()
                    && ordered.size() < INITIAL_CANDIDATE_COUNT) {
                SearchCardDto card = videos.get(videoIndex++);
                if (placed.add(card.noteId())) {
                    ordered.add(card);
                    placedVideo++;
                    added = true;
                    break;
                }
            }
            if (!added) break;
        }
        for (SearchCardDto card : byHeat) {
            if (ordered.size() >= INITIAL_CANDIDATE_COUNT) break;
            if (placed.add(card.noteId())) ordered.add(card);
        }
        for (SearchCardDto card : cards) {
            if (placed.add(card.noteId())) ordered.add(card);
        }
        return ordered;
    }

    /** noteId 去重合并，保留 first 顺序，再把 second 中没出现过的补到后面。 */
    static List<String> mergeIds(List<String> first, List<String> second, int max) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (first != null) {
            for (String id : first) {
                if (!isBlank(id)) merged.add(id);
                if (merged.size() >= max) break;
            }
        }
        if (second != null && merged.size() < max) {
            for (String id : second) {
                if (!isBlank(id)) merged.add(id);
                if (merged.size() >= max) break;
            }
        }
        return new ArrayList<>(merged);
    }

    /** 菜名与「主菜+配菜」拆分出的检索词（如 皮蛋瘦肉粥配水煮蛋）。 */
    static List<String> dishSearchTerms(String dish) {
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        String normalized = normalizeDishName(dish);
        if (normalized.isEmpty()) return List.of();
        terms.add(normalized);
        for (String part : normalized.split("(?:配|和|与|、|＋|\\+|\\s+)")) {
            String p = part.trim();
            if (p.length() >= 2 && p.length() <= 40) terms.add(p);
        }
        return new ArrayList<>(terms);
    }

    /**
     * 卡片/详情展示用名称：泛化标题先从正文取菜名；正文里能匹配到菜谱目录的菜名时优先用目录里的规范名。
     * 这是只读的展示规范化，不回写数据库；真正的历史回填由启动任务显式执行。
     */
    String preferredTitle(String rawTitle, String rawContent, boolean full) {
        String base = displayTitle(rawTitle, rawContent);
        if (!full) return base;
        String fromBase = repository.findCatalogNameContainedIn(base);
        if (fromBase != null) return fromBase;
        String content = rawContent == null ? "" : cleanContent(rawContent);
        String fromContent = repository.findCatalogNameContainedIn(content);
        if (fromContent != null && fromContent.length() >= 3
                && (isVagueTitle(rawTitle) || !looksLikeDish(base) || base.length() > 12)) {
            return fromContent;
        }
        return base;
    }

    /** 去除小红书正文里的 [话题]# 标签与孤立话题标签，保留换行结构。 */
    static String cleanContent(String raw) {
        if (raw == null) return "";
        String s = CONTROL.matcher(raw).replaceAll("");
        s = s.replace("\r\n", "\n").replace('\r', '\n');
        s = XHS_TOPIC_TAG.matcher(s).replaceAll(" ");
        s = XHS_LEGACY_TAG.matcher(s).replaceAll(" ");
        s = s.replace('\u00A0', ' ').replace('\u3000', ' ');
        List<String> lines = new ArrayList<>();
        for (String line : s.split("\n", -1)) {
            String cleaned = line.replace('\t', ' ').replaceAll(" {2,}", " ").trim();
            if (!cleaned.isEmpty()) lines.add(cleaned);
        }
        s = String.join("\n", lines).trim();
        if (s.length() > MAX_CONTENT_CHARS) s = s.substring(0, MAX_CONTENT_CHARS);
        return s;
    }

    /** 泛化标题（无标题/今天吃什么/快去做…）从正文里取真实菜名；识别不了就保留原标题。 */
    static String displayTitle(String rawTitle, String rawContent) {
        String title = cleanText(rawTitle, 255);
        if (!isVagueTitle(title)) return title;
        String content = rawContent == null ? "" : cleanContent(rawContent);
        String dish = deriveDishName(title, content);
        return dish.isEmpty() ? title : cleanText(dish, 40);
    }

    private static boolean isVagueTitle(String title) {
        if (title == null || title.isBlank()) return true;
        String compact = TITLE_NOISE.matcher(title).replaceAll("");
        if (compact.isEmpty() || compact.equals("无标题") || compact.equals("无题")) return true;
        if (compact.contains("无标题")) return true;
        if (compact.matches("^.*(吃什么|吃啥|吃了什么|吃了啥|吃什么呢|吃啥呢).*$")) return true;
        if (compact.matches("^.*(快去做|巨好吃|真的会瘦|配方是真的|附教程|吃不腻).*$")) return true;
        if (compact.matches("^(20\\d{2}\\d{0,4})?(今天|今日|今晚).*(美食|早餐|午餐|晚餐|一天)?(记录|日常|vlog|日记|安排).*$")) {
            return true;
        }
        return false;
    }

    private static String deriveDishName(String title, String content) {
        String plain = DECORATIVE.matcher(BRACKET_EXPR.matcher(content).replaceAll(" ")).replaceAll(" ");
        plain = plain.replace('\t', ' ').replaceAll(" {2,}", " ").trim();
        for (Pattern pattern : List.of(TODAY_EAT, TODAY_MEAL, SUPER_GOOD)) {
            var matcher = pattern.matcher(plain);
            if (matcher.find()) {
                String candidate = tidyDishCandidate(matcher.group(1));
                if (looksLikeDish(candidate)) return candidate;
            }
        }
        var dinner = DINNER_LIST.matcher(plain);
        if (dinner.find()) {
            String line = dinner.group();
            int colon = Math.max(line.indexOf('：'), line.indexOf(':'));
            if (colon >= 0) {
                String candidate = tidyDishCandidate(line.substring(colon + 1).split("[\\n，,。；;]")[0]);
                if (looksLikeDish(candidate)) return candidate;
            }
        }
        if (plain.contains("燕麦") && plain.contains("蓝莓")) return "燕麦牛奶蓝莓碗";
        if (plain.contains("燕麦") && plain.contains("牛奶")) return "牛奶燕麦粥";
        for (String line : plain.split("\\n")) {
            String candidate = tidyDishCandidate(line);
            if (looksLikeDish(candidate)) return candidate;
        }
        String fromTitle = title == null ? "" : DATE_PREFIX.matcher(title).replaceFirst("");
        fromTitle = MEAL_TITLE.matcher(fromTitle).replaceFirst("");
        fromTitle = tidyDishCandidate(fromTitle);
        return looksLikeDish(fromTitle) ? fromTitle : "";
    }

    private static String tidyDishCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("^[\\s\\p{So}\\p{Sk}\\p{Sm}\\uFE0F\\u200D]+|[\\s\\p{So}\\p{Sk}\\p{Sm}\\p{Cn}\\uFE0F\\u200D]+$", "");
        s = s.replaceAll("^(今天|今日|今晚|我们|我)?(吃|早餐|午餐|晚餐|便当|低卡餐|减脂餐|轻食)?[：:，,\\s]*", "");
        s = TITLE_NOISE.matcher(s).replaceAll("");
        return s.trim();
    }

    private static boolean looksLikeDish(String candidate) {
        if (candidate == null) return false;
        String s = candidate.trim();
        if (s.length() < 2 || s.length() > 24) return false;
        if (NOT_DISH.matcher(s).find()) return false;
        if (!s.matches("^[\\u4e00-\\u9fa5A-Za-z0-9·]+$")) return false;
        return FOOD_HINT.matcher(s).find();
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
