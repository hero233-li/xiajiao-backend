package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import cn.xuexizhitu.recipes.RecipeCatalogService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 菜谱池 · 小红书公共榜单：
 * <ul>
 *   <li>五个维度：最新、最热、每日、每周、每月；每个维度缓存 Top30，接口每页最多 10 条（offset 翻页/换一批）。</li>
 *   <li>最新=发布时间倒序；最热=综合互动量倒序；每日/每周/每月=最近 24h/7d/30d 时间窗内按综合互动量排序。</li>
 *   <li>全部为「按发布时间与互动量估算的榜单」，不是小红书官方榜单。</li>
 *   <li>全站共享缓存；最新/最热/每日每天刷新一次，每周榜每周一次，每月榜每月一次；刷新异步执行不阻塞接口，失败回退旧缓存。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class XhsBoardService {
    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    static final int MAX_LIMIT = 10;
    static final int MAX_ROWS = 30;
    static final int CANDIDATE_LIMIT = 20;
    static final int BOARD_QUERY_COUNT = 6;
    // 榜单刷新失败（含抓取桥安全验证/低频休息）后至少等待 30 分钟再回源，期间继续返回最近缓存。
    static final Duration FAILURE_BACKOFF = Duration.ofMinutes(30);

    /** 每次刷新最多发 6 次桥搜索，按菜系/场景覆盖，合并后去重排序。 */
    static final List<String> BOARD_QUERIES = List.of(
            "家常菜做法",
            "快手菜做法",
            "下饭菜做法",
            "减脂餐做法",
            "早餐做法",
            "今天吃什么");

    public record CategoryDef(
            String key, String label, String periodType, int windowHours, String rankingNote) {}

    static final List<CategoryDef> CATEGORY_LIST = List.of(
            new CategoryDef("latest", "最新", "DAY", 0,
                    "按发布时间倒序；基于小红书搜索结果估算，非官方榜单"),
            new CategoryDef("hot", "最热", "DAY", 0,
                    "按综合互动量（点赞、收藏、评论、分享）倒序；基于小红书搜索结果估算，非官方榜单"),
            new CategoryDef("daily", "每日", "DAY", 24,
                    "最近 24 小时内按综合互动量排序的估算榜单，非官方榜单"),
            new CategoryDef("weekly", "每周", "WEEK", 24 * 7,
                    "最近 7 天内按综合互动量排序的估算榜单，非官方榜单"),
            new CategoryDef("monthly", "每月", "MONTH", 24 * 30,
                    "最近 30 天内按综合互动量排序的估算榜单，非官方榜单"));

    private static final Map<String, CategoryDef> CATEGORIES = new LinkedHashMap<>();
    static {
        for (CategoryDef def : CATEGORY_LIST) CATEGORIES.put(def.key(), def);
    }

    /** 持久化在 xhs_recipe_board_cache 里的单条榜单条目（只存 coverKey，响应时再签名）。 */
    record BoardEntry(
            String noteId, String title, String authorName, String noteType, String coverKey,
            String sourceUrl, boolean detailCached, long likesCount, long collectedCount,
            long commentCount, long shareCount, long heatScore, long publishedAt) {}

    public record BoardCardDto(
            String noteId, String title, String authorName, String noteType, String coverUrl,
            String sourceUrl, boolean detailCached, long likesCount, long collectedCount,
            long commentCount, long shareCount, long heatScore, long publishedAt,
            String catalogId, boolean favorite) {}

    public record BoardPageDto(
            String category, String label, String periodKey, String rankingNote, boolean estimated,
            String refreshedAt, boolean stale, boolean refreshing, String message,
            List<BoardCardDto> items, int offset, int limit, int total, boolean hasMore) {}

    private static final TypeReference<List<BoardEntry>> ENTRY_LIST = new TypeReference<>() {};

    private final XhsRecipeProvider provider;
    private final XhsRecipeService xhsRecipeService;
    private final XhsRecipeRepository noteRepository;
    private final XhsRecipeBoardRepository boardRepository;
    private final XhsMediaStorage mediaStorage;
    private final RecipeCatalogService catalogService;
    private final ObjectMapper objectMapper;
    private final XhsRecipeProperties properties;

    private final ExecutorService refreshExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "xhs-board-refresh");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    private volatile Instant lastFailureAt;
    private volatile List<XhsRecipeProvider.XhsBoardItem> seedCandidates;

    @PreDestroy
    void shutdown() {
        refreshExecutor.shutdownNow();
    }

    // ------------------------------------------------------------------ public API

    public BoardPageDto getPool(String rawCategory, int rawOffset, int rawLimit) {
        CategoryDef def = resolveCategory(rawCategory);
        int offset = Math.max(0, rawOffset);
        int limit = Math.max(1, Math.min(MAX_LIMIT, rawLimit <= 0 ? MAX_LIMIT : rawLimit));
        String currentPeriod = periodKey(def, Instant.now());
        Optional<XhsRecipeBoardRepository.Row> rowOpt = boardRepository.find(def.key());
        boolean due = rowOpt.isEmpty() || !currentPeriod.equals(rowOpt.get().periodKey());
        if (!due && "DAY".equals(def.periodType()) && rowOpt.get().refreshedAt() != null) {
            LocalDateTime ageCutoff = LocalDateTime.now(ZoneOffset.UTC).minusHours(properties.boardCacheHours());
            if (rowOpt.get().refreshedAt().isBefore(ageCutoff)) due = true;
        }
        if (due) ensureRefresh();

        List<BoardEntry> entries = rowOpt.map(row -> readEntries(row.itemsJson())).orElseGet(List::of);
        boolean stale = rowOpt.isPresent() && !currentPeriod.equals(rowOpt.get().periodKey());
        boolean running = refreshing.get();
        String message = null;
        if (entries.isEmpty()) {
            message = running ? "正在整理小红书榜单，请稍候" : "榜单暂时不可用，请稍后重试";
        }
        int total = entries.size();
        int from = Math.min(offset, total);
        int to = Math.min(total, from + limit);
        List<BoardCardDto> cards = new ArrayList<>();
        for (int i = from; i < to; i++) cards.add(toDto(entries.get(i)));
        String refreshedAt = rowOpt.map(XhsRecipeBoardRepository.Row::refreshedAt)
                .map(v -> v.toString() + "Z").orElse(null);
        return new BoardPageDto(def.key(), def.label(), rowOpt.map(XhsRecipeBoardRepository.Row::periodKey).orElse(currentPeriod),
                def.rankingNote(), true, refreshedAt, stale, running, message, cards, offset, limit, total, to < total);
    }

    static CategoryDef resolveCategory(String raw) {
        String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) key = "latest";
        String alias = switch (key) {
            case "最新" -> "latest";
            case "最热", "热门" -> "hot";
            case "每日", "日榜" -> "daily";
            case "每周", "周榜" -> "weekly";
            case "每月", "月榜" -> "monthly";
            default -> key;
        };
        CategoryDef def = CATEGORIES.get(alias);
        if (def == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "榜单维度不支持，可选：latest/hot/daily/weekly/monthly");
        }
        return def;
    }

    // ------------------------------------------------------------------ refresh

    private void ensureRefresh() {
        if (refreshing.get()) return;
        Instant failedAt = lastFailureAt;
        if (failedAt != null && Instant.now().isBefore(failedAt.plus(FAILURE_BACKOFF))) return;
        if (!refreshing.compareAndSet(false, true)) return;
        try {
            refreshExecutor.submit(this::runRefresh);
        } catch (RuntimeException e) {
            refreshing.set(false);
            log.warn("xhs board refresh could not be scheduled: {}", e.getClass().getSimpleName());
        }
    }

    private void runRefresh() {
        int updated = 0;
        try {
            updated = doRefresh();
            if (updated == CATEGORY_LIST.size()) {
                lastFailureAt = null;
                log.info("xhs board refresh completed: updated {} categories", updated);
            } else {
                lastFailureAt = Instant.now();
                log.warn("xhs board refresh partial: updated {}/{} categories", updated, CATEGORY_LIST.size());
            }
        } catch (Exception e) {
            lastFailureAt = Instant.now();
            log.warn("xhs board refresh failed: {}", e.getClass().getSimpleName());
        } finally {
            refreshing.set(false);
        }
    }

    /** 抓取候选并写入 5 个维度缓存；返回更新成功的维度数。 */
    int doRefresh() {
        Instant now = Instant.now();
        long nowMs = now.toEpochMilli();
        Map<String, XhsRecipeProvider.XhsBoardItem> candidates = collectCandidates();
        if (candidates.isEmpty()) {
            log.warn("xhs board refresh: no search candidates (login/captcha/empty)");
            return 0;
        }

        Map<String, List<XhsRecipeProvider.XhsBoardItem>> ranked = new LinkedHashMap<>();
        Set<String> unionIds = new LinkedHashSet<>();
        for (CategoryDef def : CATEGORY_LIST) {
            List<XhsRecipeProvider.XhsBoardItem> list = rank(def, candidates.values(), nowMs);
            ranked.put(def.key(), list);
            for (XhsRecipeProvider.XhsBoardItem item : list) unionIds.add(item.noteId());
        }
        if (unionIds.isEmpty()) {
            log.warn("xhs board refresh: no candidates inside ranking windows");
            return 0;
        }

        Map<String, XhsRecipeRepository.NoteRow> existing = noteRepository.findNotes(new ArrayList<>(unionIds));
        for (String id : unionIds) {
            XhsRecipeProvider.XhsBoardItem item = candidates.get(id);
            if (item == null) continue;
            try {
                XhsRecipeRepository.NoteRow row = existing.get(id);
                String coverKey = row == null ? null : row.coverMediaKey();
                if ((coverKey == null || coverKey.isBlank()) && item.coverUrl() != null && !item.coverUrl().isBlank()) {
                    try {
                        coverKey = mediaStorage.downloadCover(id, item.coverUrl());
                    } catch (RuntimeException e) {
                        log.warn("xhs board cover download failed for {}: {}", id, e.getClass().getSimpleName());
                    }
                }
                String sourceUrl = XhsRecipeService.sourceUrlFor(id, item.sourceUrl(), item.xsecToken());
                noteRepository.upsertNoteSummary(new XhsRecipeRepository.NoteSummary(
                        id, truncate(item.title(), 255), truncate(item.author(), 100),
                        Math.max(0L, item.likesCount()), normalizeType(item.type()), coverKey,
                        truncate(sourceUrl, 500), truncateNullable(item.xsecToken(), 512)));
            } catch (RuntimeException e) {
                log.warn("xhs board note upsert failed for {}: {}", id, e.getClass().getSimpleName());
            }
        }
        Map<String, XhsRecipeRepository.NoteRow> notes = noteRepository.findNotes(new ArrayList<>(unionIds));

        int updated = 0;
        for (CategoryDef def : CATEGORY_LIST) {
            List<XhsRecipeProvider.XhsBoardItem> list = ranked.getOrDefault(def.key(), List.of());
            if (list.isEmpty()) continue;
            List<BoardEntry> entries = new ArrayList<>();
            for (XhsRecipeProvider.XhsBoardItem item : list) {
                XhsRecipeRepository.NoteRow row = notes.get(item.noteId());
                long likes = Math.max(item.likesCount(), row == null ? 0L : row.likesCount());
                entries.add(new BoardEntry(
                        item.noteId(),
                        row != null && row.title() != null && !row.title().isBlank() ? row.title() : item.title(),
                        row != null && row.authorName() != null && !row.authorName().isBlank() ? row.authorName() : item.author(),
                        normalizeType(item.type()),
                        row == null ? null : row.coverMediaKey(),
                        row != null && row.sourceUrl() != null && !row.sourceUrl().isBlank()
                                ? row.sourceUrl() : XhsRecipeService.sourceUrlFor(item.noteId(), item.sourceUrl(), item.xsecToken()),
                        row != null && row.full(),
                        likes, Math.max(0L, item.collectedCount()), Math.max(0L, item.commentCount()),
                        Math.max(0L, item.shareCount()), heatOf(item), Math.max(0L, item.publishedAt())));
            }
            try {
                boardRepository.upsert(def.key(), periodKey(def, now), objectMapper.writeValueAsString(entries));
                updated++;
            } catch (Exception e) {
                log.warn("xhs board cache write failed for {}: {}", def.key(), e.getClass().getSimpleName());
            }
        }
        return updated;
    }

    Map<String, XhsRecipeProvider.XhsBoardItem> collectCandidates() {
        Map<String, XhsRecipeProvider.XhsBoardItem> byId = new LinkedHashMap<>();
        // 榜单候选池跨刷新累积：
        // 1) 冷启动/长期兜底：打包在资源里的历史搜索缓存（2026-12-19 采集，清洗掉无标题/非菜谱后 775 条笔记，其中 81 条视频），
        //    不依赖实时搜索，保证每周/每月时间窗有足够多的老笔记（避免各时间窗都是同几条视频）；
        // 2) 已经写入榜单缓存的历史条目（每天刷新时旧候选不丢，随着时间推移自然形成滚动候选池）；
        // 3) 本次实时搜索结果（合并、去重、覆盖旧值）。
        for (XhsRecipeProvider.XhsBoardItem item : loadSeedCandidates()) {
            if (item != null && item.noteId() != null && XhsMediaStorage.validNoteId(item.noteId())) {
                byId.putIfAbsent(item.noteId(), item);
            }
        }
        for (XhsRecipeBoardRepository.Row row : boardRepository.findAll()) {
            for (BoardEntry e : readEntries(row.itemsJson())) {
                if (e == null || e.noteId() == null || !XhsMediaStorage.validNoteId(e.noteId())) continue;
                byId.putIfAbsent(e.noteId(), new XhsRecipeProvider.XhsBoardItem(
                        e.noteId(), "", normalizeType(e.noteType()), e.title(), e.authorName(),
                        Math.max(0L, e.likesCount()), Math.max(0L, e.collectedCount()),
                        Math.max(0L, e.commentCount()), Math.max(0L, e.shareCount()),
                        Math.max(0L, e.publishedAt()), "", e.sourceUrl()));
            }
        }
        for (String keyword : BOARD_QUERIES) {
            try {
                List<XhsRecipeProvider.XhsBoardItem> found = provider.searchBoard(keyword, CANDIDATE_LIMIT);
                if (found != null) {
                    for (XhsRecipeProvider.XhsBoardItem item : found) {
                        if (item == null || item.noteId() == null || item.noteId().isBlank()) continue;
                        if (!XhsMediaStorage.validNoteId(item.noteId())) continue;
                        byId.putIfAbsent(item.noteId(), item);
                    }
                }
            } catch (XhsBridgeException e) {
                log.warn("xhs board search failed keyword={} code={}", keyword, e.code());
                if ("XHS_LOGIN_REQUIRED".equals(e.code()) || "XHS_CAPTCHA_BLOCKED".equals(e.code())) {
                    // 登录失效/风控时暂停本轮抓取，保留既有缓存回退。
                    break;
                }
            } catch (RuntimeException e) {
                log.warn("xhs board search failed keyword={}: {}", keyword, e.getClass().getSimpleName());
            }
        }
        return byId;
    }

    private List<XhsRecipeProvider.XhsBoardItem> loadSeedCandidates() {
        List<XhsRecipeProvider.XhsBoardItem> cached = seedCandidates;
        if (cached != null) return cached;
        synchronized (this) {
            if (seedCandidates != null) return seedCandidates;
            List<XhsRecipeProvider.XhsBoardItem> list = new ArrayList<>();
            try (InputStream in = new ClassPathResource("xhs/xhs-board-seed.json").getInputStream()) {
                JsonNode arr = objectMapper.readTree(in);
                if (arr != null && arr.isArray()) {
                    for (JsonNode n : arr) {
                        String noteId = n.path("noteId").asText("").trim();
                        if (!XhsMediaStorage.validNoteId(noteId)) continue;
                        long publishedAt = n.path("publishedAt").asLong(0L);
                        if (publishedAt <= 0L) continue;
                        list.add(new XhsRecipeProvider.XhsBoardItem(
                                noteId,
                                n.path("xsecToken").asText(""),
                                normalizeType(n.path("type").asText("normal")),
                                n.path("title").asText(""),
                                n.path("author").asText(""),
                                n.path("likesCount").asLong(0L),
                                n.path("collectedCount").asLong(0L),
                                n.path("commentCount").asLong(0L),
                                n.path("shareCount").asLong(0L),
                                publishedAt,
                                n.path("coverUrl").asText(""),
                                n.path("sourceUrl").asText("")));
                    }
                }
                log.info("xhs board seed candidates loaded: {}", list.size());
            } catch (Exception e) {
                log.warn("xhs board seed candidates unavailable: {}", e.getClass().getSimpleName());
            }
            seedCandidates = list;
            return list;
        }
    }

    static List<XhsRecipeProvider.XhsBoardItem> rank(CategoryDef def, Iterable<XhsRecipeProvider.XhsBoardItem> candidates, long nowMs) {
        List<XhsRecipeProvider.XhsBoardItem> list = new ArrayList<>();
        for (XhsRecipeProvider.XhsBoardItem item : candidates) {
            if (item == null || item.publishedAt() <= 0) continue;
            if (item.publishedAt() > nowMs + 86_400_000L) continue; // 异常未来时间丢弃
            if (def.windowHours() > 0) {
                long windowMs = def.windowHours() * 3_600_000L;
                if (item.publishedAt() < nowMs - windowMs) continue;
            }
            list.add(item);
        }
        Comparator<XhsRecipeProvider.XhsBoardItem> byHeat = Comparator
                .comparingLong(XhsBoardService::heatOf).reversed()
                .thenComparing(Comparator.comparingLong(XhsRecipeProvider.XhsBoardItem::likesCount).reversed())
                .thenComparing(Comparator.comparingLong(XhsRecipeProvider.XhsBoardItem::publishedAt).reversed());
        if ("latest".equals(def.key())) {
            list.sort(Comparator.comparingLong(XhsRecipeProvider.XhsBoardItem::publishedAt).reversed().thenComparing(byHeat));
        } else {
            list.sort(byHeat);
        }
        return list.size() > MAX_ROWS ? new ArrayList<>(list.subList(0, MAX_ROWS)) : list;
    }

    static long heatOf(XhsRecipeProvider.XhsBoardItem item) {
        long likes = Math.max(0L, item.likesCount());
        long collected = Math.max(0L, item.collectedCount());
        long comments = Math.max(0L, item.commentCount());
        long share = Math.max(0L, item.shareCount());
        return likes + 2L * collected + 2L * comments + share;
    }

    static String periodKey(CategoryDef def, Instant instant) {
        LocalDate date = instant.atZone(SHANGHAI).toLocalDate();
        return switch (def.periodType()) {
            case "WEEK" -> {
                LocalDate monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                yield String.format(Locale.ROOT, "%d-W%02d",
                        monday.get(IsoFields.WEEK_BASED_YEAR), monday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            }
            case "MONTH" -> String.format(Locale.ROOT, "%04d-%02d", date.getYear(), date.getMonthValue());
            default -> date.format(DateTimeFormatter.ISO_LOCAL_DATE);
        };
    }

    private BoardCardDto toDto(BoardEntry e) {
        RecipeCatalogService.CatalogItemDto catalogItem = catalogService.findExistingByName(e.title());
        return new BoardCardDto(
                e.noteId(), e.title(), e.authorName(), e.noteType(),
                xhsRecipeService.signedMediaUrl(e.coverKey()),
                e.sourceUrl(), e.detailCached(), e.likesCount(), e.collectedCount(),
                e.commentCount(), e.shareCount(), e.heatScore(), e.publishedAt(),
                catalogItem == null ? null : catalogItem.id(),
                catalogItem != null && catalogItem.favorite());
    }

    private List<BoardEntry> readEntries(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            List<BoardEntry> list = objectMapper.readValue(raw, ENTRY_LIST);
            return list == null ? List.of() : list;
        } catch (Exception e) {
            log.warn("xhs board cache could not be parsed: {}", e.getClass().getSimpleName());
            return List.of();
        }
    }

    private static String normalizeType(String type) {
        if (type == null) return "normal";
        String t = type.trim().toLowerCase(Locale.ROOT);
        return "video".equals(t) ? "video" : "normal";
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String truncateNullable(String s, int max) {
        if (s == null || s.isBlank()) return null;
        return truncate(s, max);
    }
}
