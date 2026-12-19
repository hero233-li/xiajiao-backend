package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsNoteDetail;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsCommentsResult;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.XhsSearchItem;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.CommentMeta;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.MediaRef;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.NoteFull;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.NoteRow;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.NoteSummary;
import cn.xuexizhitu.recipes.xhs.XhsRecipeRepository.SearchRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XhsRecipeServiceTest {
    private static final String ID1 = "6a0c1b78000000000702fe3a";
    private static final String ID2 = "6ae1b5010000000034029f52";
    private static final String ID3 = "6a5f45410000000014005d3a";
    private static final String COVER_URL = "https://sns-webpic-qc.xhscdn.com/cover.webp";
    private static final String IMG1 = "https://sns-webpic-qc.xhscdn.com/1.webp";
    private static final String IMG2 = "https://sns-webpic-qc.xhscdn.com/2.webp";

    private XhsRecipeProperties props;
    private XhsRecipeProvider provider;
    private XhsRecipeRepository repo;
    private XhsMediaStorage media;
    private XhsRecipeService service;

    @BeforeEach
    void setUp() {
        props = new XhsRecipeProperties(true, "http://127.0.0.1:1", "tok", "secret", 7200, 24, 9, 2097152, 24, 7, 24);
        provider = mock(XhsRecipeProvider.class);
        repo = mock(XhsRecipeRepository.class);
        media = mock(XhsMediaStorage.class);
        service = new XhsRecipeService(props, provider, repo, media);
    }

    private static LocalDateTime utcNow() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static NoteRow summaryRow(String id) {
        return new NoteRow(id, "标题-" + id, "作者", 41002, "normal", id + "/cover.webp",
                "https://www.xiaohongshu.com/explore/" + id + "?xsec_token=t&xsec_source=pc_search",
                "tok-" + id, "SUMMARY_ONLY", null, List.of(), List.of(), null, List.of(), null);
    }

    private static SearchRow readyRow(String queryKey, String keyword, List<String> ids, LocalDateTime at) {
        return new SearchRow(queryKey, keyword, "READY", ids, null, null, 3, at, at);
    }

    // ------------------------------------------------------------ normalization

    @Test
    void normalizeDishNameStripsNotesAndWhitespace() {
        assertThat(XhsRecipeService.normalizeDishName("  番茄炒蛋（少油版） ")).isEqualTo("番茄炒蛋");
        assertThat(XhsRecipeService.normalizeDishName("番茄炒蛋 (家常) （2人份）")).isEqualTo("番茄炒蛋");
        assertThat(XhsRecipeService.normalizeDishName("番茄　炒蛋")).isEqualTo("番茄 炒蛋");
        assertThat(XhsRecipeService.normalizeDishName("  红烧肉\t 做法\n")).isEqualTo("红烧肉 做法");
        assertThat(XhsRecipeService.normalizeDishName(null)).isEqualTo("");
        assertThat(XhsRecipeService.normalizeDishName("（只有括号）")).isEqualTo("");
        assertThat(XhsRecipeService.keywordOf("番茄炒蛋")).isEqualTo("番茄炒蛋 做法");
        String longName = "菜".repeat(120);
        assertThat(XhsRecipeService.normalizeDishName(longName)).hasSize(80);
    }

    // ------------------------------------------------------------ search

    @Test
    void searchHitReturnsSharedCacheWithoutCallingBridge() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow row = readyRow(queryKey, keyword, List.of(ID1, ID2), utcNow().minusHours(2));
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(row));
        Map<String, NoteRow> notes = new LinkedHashMap<>();
        notes.put(ID1, summaryRow(ID1));
        notes.put(ID2, summaryRow(ID2));
        when(repo.findNotes(List.of(ID1, ID2))).thenReturn(notes);
        when(media.signUrl(anyString(), anyString())).thenAnswer(inv -> "/signed/" + inv.getArgument(0) + "/" + inv.getArgument(1));

        XhsRecipeService.SearchResultDto result = service.searchCards(" 番茄炒蛋（家常） ", false);

        assertThat(result.fromCache()).isTrue();
        assertThat(result.stale()).isFalse();
        assertThat(result.dishName()).isEqualTo("番茄炒蛋");
        assertThat(result.keyword()).isEqualTo(keyword);
        assertThat(result.queryKey()).isEqualTo(queryKey);
        assertThat(result.cards()).hasSize(2);
        assertThat(result.cards().get(0).noteId()).isEqualTo(ID1);
        assertThat(result.cards().get(0).likesCount()).isEqualTo(41002);
        assertThat(result.cards().get(0).coverUrl()).isEqualTo("/signed/" + ID1 + "/cover.webp");
        assertThat(result.cards().get(0).detailCached()).isFalse();
        assertThat(result.fetchedAt()).endsWith("Z");
        assertThat(result.fallbackSearchUrl()).startsWith("https://www.xiaohongshu.com/search_result?keyword=");
        verify(repo).recordSearchHit(queryKey);
        verify(provider, never()).search(anyString(), anyInt());
    }

    @Test
    void searchMissFetchesBridgeDownloadsCoverAndCaches() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow saved = readyRow(queryKey, keyword, List.of(ID1, ID2, ID3), utcNow());
        when(repo.findSearch(queryKey)).thenReturn(Optional.empty(), Optional.of(saved));
        when(provider.search(keyword, 60)).thenReturn(List.of(
                new XhsSearchItem(ID1, "t1", "normal", "  番茄炒蛋\n超详细  ", " 一口小福气 ", 41002, COVER_URL, "https://www.xiaohongshu.com/explore/" + ID1 + "?xsec_token=t1&xsec_source=pc_search"),
                new XhsSearchItem(ID1, "t1dup", "normal", "重复", "重复", 1, COVER_URL, null),
                new XhsSearchItem(ID2, "t2", "video", "视频版", "作者二", 3670, "", null),
                new XhsSearchItem("bad id", "t3", "normal", "非法ID", "x", 1, null, null),
                new XhsSearchItem(ID3, "t3", "normal", "第三", "作者三", 3676, COVER_URL, null)));
        when(media.downloadCover(anyString(), eq(COVER_URL))).thenAnswer(inv -> inv.getArgument(0) + "/cover.webp");
        Map<String, NoteRow> after = new LinkedHashMap<>();
        after.put(ID1, summaryRow(ID1));
        after.put(ID2, summaryRow(ID2));
        after.put(ID3, summaryRow(ID3));
        when(repo.findNotes(List.of(ID1, ID2, ID3))).thenReturn(Map.of(), after);
        when(media.signUrl(anyString(), anyString())).thenAnswer(inv -> "/signed/" + inv.getArgument(0) + "/" + inv.getArgument(1));

        XhsRecipeService.SearchResultDto result = service.searchCards("番茄炒蛋", false);

        assertThat(result.fromCache()).isFalse();
        assertThat(result.stale()).isFalse();
        assertThat(result.cards()).extracting(XhsRecipeService.SearchCardDto::noteId).containsExactly(ID1, ID2, ID3);
        ArgumentCaptor<NoteSummary> summaries = ArgumentCaptor.forClass(NoteSummary.class);
        verify(repo, times(3)).upsertNoteSummary(summaries.capture());
        assertThat(summaries.getAllValues()).extracting(NoteSummary::noteId).containsExactly(ID1, ID2, ID3);
        assertThat(summaries.getAllValues().get(0).title()).isEqualTo("番茄炒蛋 超详细");
        assertThat(summaries.getAllValues().get(0).authorName()).isEqualTo("一口小福气");
        assertThat(summaries.getAllValues().get(0).coverMediaKey()).isEqualTo(ID1 + "/cover.webp");
        assertThat(summaries.getAllValues().get(1).coverMediaKey()).isNull();
        assertThat(summaries.getAllValues().get(1).noteType()).isEqualTo("video");
        assertThat(summaries.getAllValues().get(2).sourceUrl()).contains("?xsec_token=t3&xsec_source=pc_search");
        verify(repo).upsertSearchReady(queryKey, keyword, List.of(ID1, ID2, ID3));
        verify(repo, never()).upsertSearchFailed(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void searchFailureWithoutCacheIsRecordedAndMapped() {
        String keyword = "暗黑料理 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        when(repo.findSearch(queryKey)).thenReturn(Optional.empty());
        when(provider.search(keyword, 60)).thenThrow(new XhsBridgeException("XHS_CAPTCHA_BLOCKED", 503, "captcha"));

        assertThatThrownBy(() -> service.searchCards("暗黑料理", false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.error()).isEqualTo(ErrorCode.XHS_RECIPE_CAPTCHA_BLOCKED);
                    assertThat(be.getMessage()).doesNotContain("captcha");
                });
        verify(repo).upsertSearchFailed(queryKey, keyword, "XHS_CAPTCHA_BLOCKED", "小红书安全验证中，请稍后重试");
    }

    @Test
    void forceRefreshIsBlockedByCooldown() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow fresh = readyRow(queryKey, keyword, List.of(ID1), utcNow().minusHours(1));
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(fresh));

        assertThatThrownBy(() -> service.searchCards("番茄炒蛋", true))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).error()).isEqualTo(ErrorCode.INVALID_PARAMETER));
        verify(provider, never()).search(anyString(), anyInt());
    }

    @Test
    void forceRefreshFailureWithOldCacheServesStale() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow old = readyRow(queryKey, keyword, List.of(ID1), utcNow().minusHours(30));
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(old));
        when(provider.search(keyword, 60)).thenThrow(new XhsBridgeException("XHS_LOGIN_REQUIRED", 503, "login"));
        when(repo.findNotes(List.of(ID1))).thenReturn(Map.of(ID1, summaryRow(ID1)));
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed/x.webp");

        XhsRecipeService.SearchResultDto result = service.searchCards("番茄炒蛋", true);

        assertThat(result.fromCache()).isTrue();
        assertThat(result.stale()).isTrue();
        assertThat(result.cards()).hasSize(1);
        verify(repo, never()).upsertSearchFailed(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void forceRefreshOutsideCooldownRefetches() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow old = readyRow(queryKey, keyword, List.of(ID1), utcNow().minusHours(30));
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(old), Optional.of(old));
        when(repo.findNotes(anyList())).thenReturn(Map.of(ID1, summaryRow(ID1)));
        when(provider.search(keyword, 60)).thenReturn(List.of(
                new XhsSearchItem(ID1, "t1", "normal", "新标题", "作者", 99, "", "https://www.xiaohongshu.com/explore/" + ID1)));
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed/x.webp");

        XhsRecipeService.SearchResultDto result = service.searchCards("番茄炒蛋", true);

        assertThat(result.fromCache()).isFalse();
        assertThat(result.stale()).isFalse();
        verify(provider).search(keyword, 60);
        verify(repo).upsertSearchReady(queryKey, keyword, List.of(ID1));
    }

    @Test
    void searchPagesWithinCachedCandidatesWithoutRefetching() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 12; i++) ids.add(String.format("6a0c1b78000000000702%04x", i));
        SearchRow row = readyRow(queryKey, keyword, ids, utcNow().minusHours(2));
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(row));
        Map<String, NoteRow> notes = new LinkedHashMap<>();
        for (String id : ids) notes.put(id, summaryRow(id));
        when(repo.findNotes(ids)).thenReturn(notes);
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed");

        XhsRecipeService.SearchResultDto first = service.searchCards("番茄炒蛋", false, 0, 10);
        XhsRecipeService.SearchResultDto second = service.searchCards("番茄炒蛋", false, 10, 10);

        assertThat(first.cards()).extracting(XhsRecipeService.SearchCardDto::noteId).containsExactlyElementsOf(ids.subList(0, 10));
        assertThat(first.total()).isEqualTo(12);
        assertThat(first.offset()).isEqualTo(0);
        assertThat(first.limit()).isEqualTo(10);
        assertThat(first.hasMore()).isTrue();
        assertThat(second.cards()).extracting(XhsRecipeService.SearchCardDto::noteId).containsExactlyElementsOf(ids.subList(10, 12));
        assertThat(second.offset()).isEqualTo(10);
        assertThat(second.hasMore()).isFalse();
        verify(provider, never()).search(anyString(), anyInt());
    }

    @Test
    void firstTwentyCandidatesKeepsNormalAndVideoBalanced() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        List<String> ids = new ArrayList<>();
        Map<String, NoteRow> notes = new LinkedHashMap<>();
        for (int i = 0; i < 60; i++) {
            String id = String.format("6a0c1b78000000000703%04x", i);
            ids.add(id);
            notes.put(id, new NoteRow(id, "标题-" + i, "作者", 5000L - i,
                    i % 2 == 0 ? "normal" : "video", null,
                    "https://www.xiaohongshu.com/explore/" + id, "tok", "SUMMARY_ONLY",
                    null, List.of(), List.of(), null, List.of(), null));
        }
        SearchRow row = readyRow(queryKey, keyword, ids, utcNow().minusHours(2));
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(row));
        when(repo.findNotes(ids)).thenReturn(notes);
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed");

        XhsRecipeService.SearchResultDto first = service.searchCards("番茄炒蛋", false, 0, 10);
        XhsRecipeService.SearchResultDto second = service.searchCards("番茄炒蛋", false, 10, 10);

        assertThat(first.cards()).hasSize(10);
        assertThat(first.cards().stream().filter(c -> "normal".equals(c.noteType())).count()).isEqualTo(5);
        assertThat(first.cards().stream().filter(c -> !"normal".equals(c.noteType())).count()).isEqualTo(5);
        assertThat(second.cards()).hasSize(10);
        assertThat(second.cards().stream().filter(c -> "normal".equals(c.noteType())).count()).isEqualTo(5);
        assertThat(second.cards().stream().filter(c -> !"normal".equals(c.noteType())).count()).isEqualTo(5);
        assertThat(first.total()).isEqualTo(60);
    }

    @Test
    void exhaustedPoolFetchesFreshBatchEvenWithinOldCooldown() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow row = readyRow(queryKey, keyword, List.of(ID1, ID2), utcNow().minusHours(1));
        SearchRow saved = readyRow(queryKey, keyword, List.of(ID2, ID3), utcNow());
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(row), Optional.of(saved));
        when(provider.search(keyword, 60)).thenReturn(List.of(
                new XhsSearchItem(ID2, "t2", "normal", "第二道", "作者二", 20, null, null),
                new XhsSearchItem(ID3, "t3", "video", "第三道", "作者三", 30, null, null)));
        Map<String, NoteRow> notes = new LinkedHashMap<>();
        notes.put(ID1, summaryRow(ID1));
        notes.put(ID2, summaryRow(ID2));
        notes.put(ID3, summaryRow(ID3));
        when(repo.findNotes(anyList())).thenReturn(notes);
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed");

        XhsRecipeService.SearchResultDto page = service.searchCards("番茄炒蛋", false, 0, 10);
        assertThat(page.cards()).hasSize(2);

        XhsRecipeService.SearchResultDto next = service.searchCards("番茄炒蛋", false, 10, 10);
        assertThat(next.fromCache()).isFalse();
        assertThat(next.cards()).extracting(XhsRecipeService.SearchCardDto::noteId).containsExactly(ID2, ID3);
        verify(provider).search(keyword, 60);
        verify(repo).upsertSearchReady(queryKey, keyword, List.of(ID2, ID3));
    }

    @Test
    void exhaustedPoolAfterCooldownFetchesFreshBatch() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow old = readyRow(queryKey, keyword, List.of(ID1), utcNow().minusHours(30));
        SearchRow saved = readyRow(queryKey, keyword, List.of(ID2, ID3), utcNow());
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(old), Optional.of(saved));
        when(provider.search(keyword, 60)).thenReturn(List.of(
                new XhsSearchItem(ID2, "t2", "normal", "第二道", "作者二", 20, null, null),
                new XhsSearchItem(ID3, "t3", "video", "第三道", "作者三", 30, null, null)));
        Map<String, NoteRow> notes = new LinkedHashMap<>();
        notes.put(ID1, summaryRow(ID1));
        notes.put(ID2, summaryRow(ID2));
        notes.put(ID3, summaryRow(ID3));
        when(repo.findNotes(anyList())).thenReturn(notes);
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed");

        XhsRecipeService.SearchResultDto result = service.searchCards("番茄炒蛋", false, 1, 10);

        assertThat(result.fromCache()).isFalse();
        assertThat(result.stale()).isFalse();
        assertThat(result.cards()).extracting(XhsRecipeService.SearchCardDto::noteId).containsExactly(ID2, ID3);
        assertThat(result.hasMore()).isFalse();
        verify(repo).upsertSearchReady(queryKey, keyword, List.of(ID2, ID3));
    }

    @Test
    void searchDedupesAndCachesUpToSixtyCandidates() {
        String keyword = "番茄炒蛋 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow saved = readyRow(queryKey, keyword, List.of(ID1), utcNow());
        when(repo.findSearch(queryKey)).thenReturn(Optional.empty(), Optional.of(saved));
        List<XhsSearchItem> items = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            String id = String.format("6a0c1b78000000000702%04x", i);
            items.add(new XhsSearchItem(id, "t", "normal", "菜" + i, "作者", i, null, null));
        }
        items.add(new XhsSearchItem(items.get(0).noteId(), "t", "normal", "重复", "作者", 0, null, null));
        when(provider.search(keyword, 60)).thenReturn(items);
        when(repo.findNotes(anyList())).thenReturn(Map.of());
        when(repo.findNotes(List.of(ID1))).thenReturn(Map.of(ID1, summaryRow(ID1)));
        when(media.signUrl(anyString(), anyString())).thenReturn("/signed");

        service.searchCards("番茄炒蛋", false);

        verify(repo).upsertSearchReady(eq(queryKey), eq(keyword), argThat(list -> list.size() == 60));
    }

    // ------------------------------------------------------------ detail

    @Test
    void detailHitReturnsCachedFullNote() {
        LocalDateTime at = utcNow().minusHours(1);
        NoteRow full = new NoteRow(ID1, "番茄炒蛋", "作者", 41002, "normal", ID1 + "/cover.webp",
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "FULL", "做法正文", List.of("家常菜", "番茄"),
                List.of(new MediaRef(ID1 + "/img_0.webp", IMG1)), null, List.of(), at);
        when(repo.findNote(ID1)).thenReturn(Optional.of(full));
        when(media.signUrl(ID1, "img_0.webp")).thenReturn("/media/signed?exp=1&sig=abc");

        XhsRecipeService.DetailDto dto = service.getNoteDetail(ID1, "番茄炒蛋", false);

        assertThat(dto.fromCache()).isTrue();
        assertThat(dto.stale()).isFalse();
        assertThat(dto.content()).isEqualTo("做法正文");
        assertThat(dto.tags()).containsExactly("家常菜", "番茄");
        assertThat(dto.images()).hasSize(1);
        assertThat(dto.images().get(0).url()).isEqualTo("/media/signed?exp=1&sig=abc");
        assertThat(dto.images().get(0).sourceUrl()).isEqualTo(IMG1);
        assertThat(dto.detailFetchedAt()).endsWith("Z");
        verify(provider, never()).fetchDetail(anyString(), anyString());
    }

    @Test
    void detailHitReturnsCachedVideoAndComments() {
        LocalDateTime at = utcNow().minusHours(1);
        XhsContent.Video video = new XhsContent.Video("https://sns-video-v4.xhscdn.com/x.mp4", 101, 720, 960);
        List<XhsContent.Comment> comments = List.of(new XhsContent.Comment("c1", "小红薯", "https://img/c1.jpg",
                "先炒蛋再炒番茄", 6, 1795444290000L, "上海", 1,
                List.of(new XhsContent.CommentReply("r1", "作者", null, "对", 2, 1795444300000L, "北京", true))));
        NoteRow full = new NoteRow(ID1, "番茄炒蛋视频", "作者", 41002, "video", ID1 + "/cover.webp",
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "FULL", "正文",
                List.of("家常菜"), List.of(new MediaRef(ID1 + "/img_0.webp", IMG1)), video, comments, at);
        when(repo.findNote(ID1)).thenReturn(Optional.of(full));
        when(media.signUrl(ID1, "img_0.webp")).thenReturn("/m0");

        XhsRecipeService.DetailDto dto = service.getNoteDetail(ID1, "番茄炒蛋", false);

        assertThat(dto.noteType()).isEqualTo("video");
        assertThat(dto.video()).isEqualTo(video);
        assertThat(dto.comments()).hasSize(1);
        assertThat(dto.comments().get(0).authorName()).isEqualTo("小红薯");
        assertThat(dto.comments().get(0).replies().get(0).isAuthor()).isTrue();
        verify(provider, never()).fetchDetail(anyString(), anyString());
    }

    @Test
    void detailFetchPersistsVideoCommentsAndType() {
        XhsContent.Video video = new XhsContent.Video("https://sns-video-v4.xhscdn.com/x.mp4", 101, 720, 960);
        XhsContent.Comment comment = new XhsContent.Comment("c1", "小红薯", null, "先炒蛋", 6, 1795444290000L, "", 0, List.of());
        NoteRow base = new NoteRow(ID1, "标题", "作者", 10, "normal", null,
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "SUMMARY_ONLY", null, List.of(), List.of(), null, List.of(), null);
        NoteRow saved = new NoteRow(ID1, "番茄炒蛋视频", "作者", 42000, "video", ID1 + "/cover.webp",
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "FULL", "正文",
                List.of("家常菜"), List.of(new MediaRef(ID1 + "/img_0.webp", IMG1)), video, List.of(comment), utcNow());
        when(repo.findNote(ID1)).thenReturn(Optional.of(base), Optional.of(saved));
        when(provider.fetchDetail(ID1, "tok")).thenReturn(new XhsNoteDetail(ID1, "番茄炒蛋视频", "作者", 42000, "正文",
                List.of("家常菜"), List.of(IMG1), "https://www.xiaohongshu.com/explore/" + ID1, "video", video, List.of(comment)));
        when(media.downloadCover(ID1, IMG1)).thenReturn(ID1 + "/cover.webp");
        when(media.downloadImages(ID1, List.of(IMG1))).thenReturn(List.of(ID1 + "/img_0.webp"));
        when(media.signUrl(anyString(), anyString())).thenReturn("/m");

        XhsRecipeService.DetailDto dto = service.getNoteDetail(ID1, null, false);

        assertThat(dto.fromCache()).isFalse();
        assertThat(dto.noteType()).isEqualTo("video");
        assertThat(dto.video().url()).isEqualTo("https://sns-video-v4.xhscdn.com/x.mp4");
        assertThat(dto.comments()).hasSize(1);
        ArgumentCaptor<NoteFull> captor = ArgumentCaptor.forClass(NoteFull.class);
        verify(repo).upsertNoteFull(captor.capture());
        NoteFull full = captor.getValue();
        assertThat(full.noteType()).isEqualTo("video");
        assertThat(full.video()).isEqualTo(video);
        assertThat(full.comments()).hasSize(1);
        assertThat(full.comments().get(0).content()).isEqualTo("先炒蛋");
    }

    @Test
    void detailFetchLimitsCommentsToSixty() {
        NoteRow base = new NoteRow(ID1, "标题", "作者", 10, "normal", null,
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "SUMMARY_ONLY", null, List.of(), List.of(), null, List.of(), null);
        when(repo.findNote(ID1)).thenReturn(Optional.of(base), Optional.of(base));
        List<XhsContent.Comment> comments = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            comments.add(new XhsContent.Comment("c" + i, "网友" + i, null, "评论" + i, i, 1795444290000L, "", 0, List.of()));
        }
        when(provider.fetchDetail(ID1, "tok")).thenReturn(new XhsNoteDetail(ID1, "标题", "作者", 10, "正文",
                List.of(), List.of(), "https://www.xiaohongshu.com/explore/" + ID1, "normal", null, comments));
        when(media.downloadImages(ID1, List.of())).thenReturn(List.of());

        service.getNoteDetail(ID1, null, false);

        ArgumentCaptor<NoteFull> captor = ArgumentCaptor.forClass(NoteFull.class);
        verify(repo).upsertNoteFull(captor.capture());
        assertThat(captor.getValue().comments()).hasSize(60);
    }

    @Test
    void detailWithoutTokenAndWithoutDishRejectedAsExpired() {
        when(repo.findNote(ID1)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getNoteDetail(ID1, null, false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).error()).isEqualTo(ErrorCode.XHS_RECIPE_TOKEN_EXPIRED));
    }

    @Test
    void invalidNoteIdRejectedBeforeLookup() {
        assertThatThrownBy(() -> service.getNoteDetail("../evil", "番茄炒蛋", false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).error()).isEqualTo(ErrorCode.INVALID_PARAMETER));
        verify(repo, never()).findNote(anyString());
    }

    @Test
    void detailTokenExpiredReSearchesSilentlyAndRetriesOnce() {
        NoteRow base = new NoteRow(ID1, "番茄炒蛋", "作者", 41002, "normal", null,
                "https://www.xiaohongshu.com/explore/" + ID1, "old-token", "SUMMARY_ONLY", null, List.of(), List.of(), null, List.of(), null);
        NoteRow saved = new NoteRow(ID1, "番茄炒蛋", "作者", 42000, "normal", ID1 + "/cover.webp",
                "https://www.xiaohongshu.com/explore/" + ID1, "new-token", "FULL", "1. 番茄切块\n2. 炒蛋",
                List.of("家常菜", "番茄", "x".repeat(60)), List.of(new MediaRef(ID1 + "/img_0.webp", IMG1), new MediaRef(ID1 + "/img_1.webp", IMG2)),
                null, List.of(), utcNow());
        when(repo.findNote(ID1)).thenReturn(Optional.of(base), Optional.of(saved));
        when(provider.fetchDetail(ID1, "old-token")).thenThrow(new XhsBridgeException("XHS_TOKEN_EXPIRED", 502, "expired"));
        when(provider.search("番茄炒蛋 做法", 60)).thenReturn(List.of(
                new XhsSearchItem(ID2, "other", "normal", "其它", "x", 1, null, null),
                new XhsSearchItem(ID1, "new-token", "normal", "番茄炒蛋", "作者", 41002, COVER_URL, null)));
        XhsNoteDetail detail = new XhsNoteDetail(ID1, "番茄炒蛋（超详细）", "作者", 42000, "1. 番茄切块\n2. 炒蛋",
                List.of(" 家常菜 ", "番茄", "番茄", "", "x".repeat(80)),
                List.of(IMG1, IMG2, " "),
                "https://www.xiaohongshu.com/explore/" + ID1 + "?xsec_token=new-token&xsec_source=pc_search", "", null, List.of());
        when(provider.fetchDetail(ID1, "new-token")).thenReturn(detail);
        when(media.downloadCover(ID1, IMG1)).thenReturn(ID1 + "/cover.webp");
        when(media.downloadImages(ID1, List.of(IMG1, IMG2))).thenReturn(List.of(ID1 + "/img_0.webp", ID1 + "/img_1.webp"));
        when(media.signUrl(ID1, "img_0.webp")).thenReturn("/m0");
        when(media.signUrl(ID1, "img_1.webp")).thenReturn("/m1");

        XhsRecipeService.DetailDto dto = service.getNoteDetail(ID1, "番茄炒蛋（少油）", false);

        assertThat(dto.fromCache()).isFalse();
        assertThat(dto.stale()).isFalse();
        assertThat(dto.likesCount()).isEqualTo(42000);
        assertThat(dto.tags()).containsExactly("家常菜", "番茄", "x".repeat(60));
        assertThat(dto.images()).extracting(XhsRecipeService.ImageDto::sourceUrl).containsExactly(IMG1, IMG2);
        assertThat(dto.images()).extracting(XhsRecipeService.ImageDto::url).containsExactly("/m0", "/m1");

        ArgumentCaptor<NoteFull> captor = ArgumentCaptor.forClass(NoteFull.class);
        verify(repo).upsertNoteFull(captor.capture());
        NoteFull full = captor.getValue();
        assertThat(full.xsecToken()).isEqualTo("new-token");
        assertThat(full.content()).isEqualTo("1. 番茄切块\n2. 炒蛋");
        assertThat(full.coverMediaKey()).isEqualTo(ID1 + "/cover.webp");
        assertThat(full.tags()).containsExactly("家常菜", "番茄", "x".repeat(60));
        assertThat(full.title()).isEqualTo("番茄炒蛋（超详细）");
        assertThat(full.images()).extracting(MediaRef::sourceUrl).containsExactly(IMG1, IMG2);
        verify(provider, times(2)).fetchDetail(eq(ID1), anyString());
        verify(provider).fetchDetail(ID1, "old-token");
        verify(provider).fetchDetail(ID1, "new-token");
    }

    @Test
    void detailFailureMapsBridgeError() {
        NoteRow base = new NoteRow(ID1, "番茄炒蛋", "作者", 41002, "normal", null,
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "SUMMARY_ONLY", null, List.of(), List.of(), null, List.of(), null);
        when(repo.findNote(ID1)).thenReturn(Optional.of(base));
        when(provider.fetchDetail(ID1, "tok")).thenThrow(new XhsBridgeException("XHS_NOT_FOUND", 404, "gone"));

        assertThatThrownBy(() -> service.getNoteDetail(ID1, null, false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).error()).isEqualTo(ErrorCode.XHS_RECIPE_NOT_FOUND));
        verify(repo, never()).upsertNoteFull(any());
    }

    // ------------------------------------------------------------ comments (split from detail)

    private static XhsContent.Comment comment(String id) {
        return new XhsContent.Comment(id, "网友" + id, null, "评论" + id, 3, 1795444290000L, "上海", 0, List.of());
    }

    private static NoteRow fullRow(List<XhsContent.Comment> comments) {
        return new NoteRow(ID1, "番茄炒蛋", "作者", 41002, "normal", ID1 + "/cover.webp",
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "FULL", "正文",
                List.of("家常菜"), List.of(), null, comments, utcNow());
    }

    @Test
    void commentsFirstLoadUsesBridgeAndCachesSeparately() {
        when(repo.findNote(ID1)).thenReturn(Optional.of(fullRow(List.of())));
        when(repo.findCommentMeta(ID1)).thenReturn(Optional.empty());
        when(provider.fetchComments(ID1, "tok", List.of(), 2))
                .thenReturn(new XhsCommentsResult(List.of(comment("c1"), comment("c2")), 12, true));

        XhsRecipeService.CommentsDto dto = service.getNoteComments(ID1, "番茄炒蛋", false);

        assertThat(dto.items()).extracting(XhsContent.Comment::id).containsExactly("c1", "c2");
        assertThat(dto.total()).isEqualTo(12);
        assertThat(dto.hasMore()).isTrue();
        assertThat(dto.fromCache()).isFalse();
        verify(repo).updateNoteComments(eq(ID1), argThat(list -> list.size() == 2));
        verify(repo).upsertCommentMeta(ID1, 12, true);
        verify(provider, never()).fetchDetail(anyString(), anyString());
    }

    @Test
    void commentsFirstLoadReadsCacheWithoutBridge() {
        when(repo.findNote(ID1)).thenReturn(Optional.of(fullRow(List.of(comment("c1")))));
        when(repo.findCommentMeta(ID1)).thenReturn(Optional.of(new CommentMeta(12, true, utcNow())));

        XhsRecipeService.CommentsDto dto = service.getNoteComments(ID1, null, false);

        assertThat(dto.items()).hasSize(1);
        assertThat(dto.total()).isEqualTo(12);
        assertThat(dto.hasMore()).isTrue();
        assertThat(dto.fromCache()).isTrue();
        verify(provider, never()).fetchComments(anyString(), anyString(), anyList(), anyInt());
    }

    @Test
    void commentsMoreSendsKnownIdsAndMergesNewItems() {
        when(repo.findNote(ID1)).thenReturn(Optional.of(fullRow(List.of(comment("c1")))));
        when(repo.findCommentMeta(ID1)).thenReturn(Optional.of(new CommentMeta(12, true, utcNow())));
        when(provider.fetchComments(eq(ID1), eq("tok"), argThat(ids -> ids.contains("c1")), eq(2)))
                .thenReturn(new XhsCommentsResult(List.of(comment("c2"), comment("c3")), 12, true));

        XhsRecipeService.CommentsDto dto = service.getNoteComments(ID1, null, true);

        assertThat(dto.items()).extracting(XhsContent.Comment::id).containsExactly("c1", "c2", "c3");
        assertThat(dto.total()).isEqualTo(12);
        assertThat(dto.hasMore()).isTrue();
        assertThat(dto.fromCache()).isFalse();
        verify(repo).updateNoteComments(eq(ID1), argThat(list -> list.size() == 3));
        verify(repo).upsertCommentMeta(ID1, 12, true);
    }

    @Test
    void commentsMoreStopsWhenAllLoaded() {
        when(repo.findNote(ID1)).thenReturn(Optional.of(fullRow(List.of(comment("c1")))));
        when(repo.findCommentMeta(ID1)).thenReturn(Optional.of(new CommentMeta(1, false, utcNow())));

        XhsRecipeService.CommentsDto dto = service.getNoteComments(ID1, null, true);

        assertThat(dto.items()).hasSize(1);
        assertThat(dto.hasMore()).isFalse();
        assertThat(dto.fromCache()).isTrue();
        verify(provider, never()).fetchComments(anyString(), anyString(), anyList(), anyInt());
    }

    @Test
    void commentsForMissingNoteRejected() {
        when(repo.findNote(ID1)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getNoteComments(ID1, null, false))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).error()).isEqualTo(ErrorCode.XHS_RECIPE_NOT_FOUND));
    }

    @Test
    void warmFailureIsSilent() {
        org.mockito.Mockito.doThrow(new XhsBridgeException("XHS_BRIDGE_UNAVAILABLE", 503, "down"))
                .when(provider).warm();
        service.warmBridge();
        verify(provider).warm();
    }

    @Test
    void preferredTitleUsesCatalogDishFromGenericTitleContent() {
        when(repo.findCatalogNameContainedIn(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0);
            return text.contains("香煎鸡胸肉") ? "香煎鸡胸肉藜麦饭" : null;
        });

        String title = service.preferredTitle("(无标题)",
                "🥣今日低卡餐 香煎鸡胸肉拌藜麦饭\n简单又好吃", true);

        assertThat(title).isEqualTo("香煎鸡胸肉藜麦饭");
        assertThat(XhsRecipeService.displayTitle("今天吃酸粉🍜", null)).isEqualTo("今天吃酸粉🍜");
    }

    @Test
    void searchMergesPreviouslyViewedFullNoteIntoExistingPool() {
        String keyword = "酸菜鱼 做法";
        String queryKey = XhsRecipeService.queryKeyOf(keyword);
        SearchRow before = readyRow(queryKey, keyword, List.of(ID1), utcNow().minusHours(2));
        SearchRow after = readyRow(queryKey, keyword, List.of(ID2, ID1), utcNow());
        when(repo.findSearch(queryKey)).thenReturn(Optional.of(before), Optional.of(after));
        when(repo.findFullNoteIdsByTerms(List.of("酸菜鱼"), 60)).thenReturn(List.of(ID2));
        NoteRow full = new NoteRow(ID2, "酸菜鱼", "作者", 88, "normal", null,
                "https://www.xiaohongshu.com/explore/" + ID2, "tok", "FULL", "鱼片腌十分钟再下锅",
                List.of(), List.of(), null, List.of(), utcNow());
        Map<String, NoteRow> notes = new LinkedHashMap<>();
        notes.put(ID2, full);
        notes.put(ID1, summaryRow(ID1));
        when(repo.findNotes(List.of(ID2, ID1))).thenReturn(notes);
        when(repo.findCatalogNameContainedIn("酸菜鱼")).thenReturn("酸菜鱼");

        XhsRecipeService.SearchResultDto result = service.searchCards("酸菜鱼", false, 0, 10);

        assertThat(result.cards()).extracting(XhsRecipeService.SearchCardDto::noteId).containsExactly(ID2, ID1);
        assertThat(result.cards().get(0).detailCached()).isTrue();
        verify(repo).upsertSearchReady(queryKey, keyword, List.of(ID2, ID1));
        verify(provider, never()).search(anyString(), anyInt());
    }

    @Test
    void fullDetailHitAttachesNoteToCatalogDishPool() {
        NoteRow full = new NoteRow(ID1, "番茄炒蛋", "作者", 42, "normal", null,
                "https://www.xiaohongshu.com/explore/" + ID1, "tok", "FULL", "番茄切块，鸡蛋打散",
                List.of("家常菜"), List.of(), null, List.of(), utcNow());
        when(repo.findNote(ID1)).thenReturn(Optional.of(full));
        when(repo.findCatalogNameContainedIn("番茄炒蛋")).thenReturn("番茄炒蛋");
        when(media.signUrl(anyString(), anyString())).thenReturn("/m");

        service.getNoteDetail(ID1, "", false);

        verify(repo).prependToSearchReady("k1:番茄炒蛋 做法", "番茄炒蛋 做法", ID1);
    }
}
