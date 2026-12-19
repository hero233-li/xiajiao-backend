package cn.xuexizhitu.recipes.xhs;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class XhsRecipeImportServiceTest {
    private static XhsRecipeService.DetailDto detail(String title, String content, List<String> tags) {
        return new XhsRecipeService.DetailDto(
                "6a0c1b78000000000702fe3a", title, "作者", 100, "normal",
                content, tags, List.of(), "https://www.xiaohongshu.com/explore/x",
                false, false, null, null, null, List.of());
    }

    @Test
    void draftsRecipeFromTitleContentAndTags() {
        String content = """
                番茄炒蛋这样做超下饭！
                食材：番茄2个、鸡蛋3个、葱花少许
                做法：
                1. 番茄切块，鸡蛋打散
                2. 鸡蛋炒熟盛出，番茄炒出汁后倒回鸡蛋
                3. 加盐调味出锅
                每份约 320 大卡，15分钟
                """;
        var draft = XhsRecipeImportService.draftFromDetail(
                detail("番茄炒蛋", content, List.of("家常菜", "下饭菜")));

        assertThat(draft.name()).isEqualTo("番茄炒蛋");
        assertThat(draft.mealType()).isEqualTo("DINNER");
        assertThat(draft.tags()).contains("家常菜").contains("下饭菜");
        assertThat(draft.calories()).isEqualTo(320);
        assertThat(draft.prepMinutes()).isEqualTo(15);
        assertThat(draft.ingredients()).contains("番茄").contains("鸡蛋");
        assertThat(draft.steps()).contains("番茄切块").contains("鸡蛋炒熟");
        assertThat(draft.missingFields()).doesNotContain("ingredients", "steps", "calories");
    }

    @Test
    void draftsWithDefaultsAndMissingFieldsWhenNoteHasNoRecipeText() {
        var draft = XhsRecipeImportService.draftFromDetail(detail("周末去哪儿", "今天天气真好", List.of()));

        assertThat(draft.name()).isEqualTo("周末去哪儿");
        assertThat(draft.calories()).isZero();
        assertThat(draft.missingFields()).contains("ingredients", "calories");
        // 正文原样兜底为步骤草稿，提示用户可再编辑
        assertThat(draft.steps()).contains("今天天气真好");
    }

    @Test
    void cleansLineBreakStylesAndTruncatesLongTitle() {
        String longTitle = "超长标题".repeat(40);
        String content = "食材：鸡蛋2个\r\n做法：\r\n1、把鸡蛋打散\r\n2、下锅炒熟\r\n";
        var draft = XhsRecipeImportService.draftFromDetail(detail(longTitle, content, List.of()));

        assertThat(draft.name()).hasSize(120);
        assertThat(draft.ingredients()).contains("鸡蛋");
        assertThat(draft.steps()).contains("把鸡蛋打散");
    }

    @Test
    void untitledNoteUsesContentExcerptAsRecipeName() {
        var draft = XhsRecipeImportService.draftFromDetail(detail("(无标题)", "今天的家常晚饭\n食材：鸡蛋2个\n做法：\n1. 炒熟", List.of()));

        assertThat(draft.name()).isEqualTo("今天的家常晚饭");
        assertThat(draft.ingredients()).contains("鸡蛋");
    }
}
