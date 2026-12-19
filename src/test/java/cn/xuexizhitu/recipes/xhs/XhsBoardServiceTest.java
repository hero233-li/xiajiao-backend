package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.BusinessException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XhsBoardServiceTest {
    private static final long NOW = Instant.parse("2026-12-19T10:00:00Z").toEpochMilli();
    private static final long HOUR = 3_600_000L;

    private static XhsRecipeProvider.XhsBoardItem item(
            String id, long publishedAt, long likes, long collected, long comments, long share) {
        return new XhsRecipeProvider.XhsBoardItem(id, "tok", "normal", "标题" + id, "作者",
                likes, collected, comments, share, publishedAt, null, null);
    }

    @Test
    void resolveCategorySupportsKeysAndChineseAliases() {
        assertThat(XhsBoardService.resolveCategory(null).key()).isEqualTo("latest");
        assertThat(XhsBoardService.resolveCategory(" 最新 ").key()).isEqualTo("latest");
        assertThat(XhsBoardService.resolveCategory("最热").key()).isEqualTo("hot");
        assertThat(XhsBoardService.resolveCategory("日榜").key()).isEqualTo("daily");
        assertThat(XhsBoardService.resolveCategory("周榜").key()).isEqualTo("weekly");
        assertThat(XhsBoardService.resolveCategory("月榜").key()).isEqualTo("monthly");
        assertThatThrownBy(() -> XhsBoardService.resolveCategory("official"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void periodKeysUseShanghaiDateAndIsoWeek() {
        // 2026-12-20 01:00 Shanghai，周日，ISO 周仍属于 2026-W51
        Instant instant = Instant.parse("2026-12-19T17:00:00Z");
        assertThat(XhsBoardService.periodKey(XhsBoardService.resolveCategory("latest"), instant))
                .isEqualTo("2026-12-20");
        assertThat(XhsBoardService.periodKey(XhsBoardService.resolveCategory("weekly"), instant))
                .isEqualTo("2026-W51");
        assertThat(XhsBoardService.periodKey(XhsBoardService.resolveCategory("monthly"), instant))
                .isEqualTo("2026-12");
    }

    @Test
    void latestOrdersByPublishedAtDescending() {
        var latest = XhsBoardService.resolveCategory("latest");
        var older = item("old", NOW - 5 * HOUR, 9999, 9999, 9999, 9999);
        var newest = item("new", NOW - 1 * HOUR, 1, 0, 0, 0);
        var middle = item("mid", NOW - 2 * HOUR, 100, 0, 0, 0);
        List<XhsRecipeProvider.XhsBoardItem> ranked =
                XhsBoardService.rank(latest, List.of(older, newest, middle), NOW);
        assertThat(ranked).extracting(XhsRecipeProvider.XhsBoardItem::noteId)
                .containsExactly("new", "mid", "old");
    }

    @Test
    void hotOrdersByWeightedInteractions() {
        var hot = XhsBoardService.resolveCategory("hot");
        var likesOnly = item("likes", NOW - HOUR, 100, 0, 0, 0);
        var collectedHeavy = item("collected", NOW - HOUR, 10, 50, 0, 0); // 110
        var commentHeavy = item("comments", NOW - HOUR, 10, 0, 50, 0); // 110，但点赞少于 collectedHeavy
        var shared = item("share", NOW - HOUR, 100, 0, 0, 500); // 600
        List<XhsRecipeProvider.XhsBoardItem> ranked =
                XhsBoardService.rank(hot, List.of(likesOnly, collectedHeavy, commentHeavy, shared), NOW);
        assertThat(ranked).extracting(XhsRecipeProvider.XhsBoardItem::noteId)
                .containsExactly("share", "collected", "comments", "likes");
        assertThat(XhsBoardService.heatOf(shared)).isEqualTo(600);
    }

    @Test
    void dailyWeeklyMonthlyApplyTimeWindows() {
        var inDaily = item("in-daily", NOW - 2 * HOUR, 10, 0, 0, 0);
        var inWeekly = item("in-weekly", NOW - 3 * 24 * HOUR, 900, 0, 0, 0);
        var inMonthly = item("in-monthly", NOW - 20 * 24 * HOUR, 800, 0, 0, 0);
        var tooOld = item("too-old", NOW - 40 * 24 * HOUR, 5000, 0, 0, 0);
        List<XhsRecipeProvider.XhsBoardItem> all = List.of(inDaily, inWeekly, inMonthly, tooOld);

        assertThat(XhsBoardService.rank(XhsBoardService.resolveCategory("daily"), all, NOW))
                .extracting(XhsRecipeProvider.XhsBoardItem::noteId).containsExactly("in-daily");
        assertThat(XhsBoardService.rank(XhsBoardService.resolveCategory("weekly"), all, NOW))
                .extracting(XhsRecipeProvider.XhsBoardItem::noteId).containsExactly("in-weekly", "in-daily");
        assertThat(XhsBoardService.rank(XhsBoardService.resolveCategory("monthly"), all, NOW))
                .extracting(XhsRecipeProvider.XhsBoardItem::noteId)
                .containsExactly("in-weekly", "in-monthly", "in-daily");
    }

    @Test
    void rankDropsMissingOrFutureTimestampsAndCapsAtThirty() {
        var hot = XhsBoardService.resolveCategory("hot");
        var missing = item("missing", 0, 999999, 0, 0, 0);
        var future = item("future", NOW + 3 * 24 * HOUR, 999999, 0, 0, 0);
        java.util.ArrayList<XhsRecipeProvider.XhsBoardItem> many = new java.util.ArrayList<>();
        many.add(missing);
        many.add(future);
        for (int i = 0; i < 40; i++) {
            many.add(item("n" + i, NOW - HOUR, i, 0, 0, 0));
        }
        List<XhsRecipeProvider.XhsBoardItem> ranked = XhsBoardService.rank(hot, many, NOW);
        assertThat(ranked).hasSize(30);
        assertThat(ranked.get(0).noteId()).isEqualTo("n39");
        assertThat(ranked).extracting(XhsRecipeProvider.XhsBoardItem::noteId)
                .doesNotContain("missing", "future");
    }
}
