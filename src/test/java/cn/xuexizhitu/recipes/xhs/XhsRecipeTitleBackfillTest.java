package cn.xuexizhitu.recipes.xhs;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XhsRecipeTitleBackfillTest {
    private final XhsRecipeRepository repo = mock(XhsRecipeRepository.class);
    private final XhsRecipeService service = mock(XhsRecipeService.class);
    private final XhsRecipeTitleBackfill backfill = new XhsRecipeTitleBackfill(repo, service);

    @Test
    void renamesGenericTitleAndAttachesCatalogMatchesWithoutFetching() {
        when(repo.listFullNoteTitles()).thenReturn(List.of(
                new XhsRecipeRepository.NoteTitleRow("n1", "(无标题)", "番茄切块，鸡蛋打散"),
                new XhsRecipeRepository.NoteTitleRow("n2", "红烧排骨", "排骨焯水后炖煮"),
                new XhsRecipeRepository.NoteTitleRow("n3", "酸粉", "酸辣口味")));
        when(service.preferredTitle("(无标题)", "番茄切块，鸡蛋打散", true)).thenReturn("番茄炒蛋");
        when(service.preferredTitle("红烧排骨", "排骨焯水后炖煮", true)).thenReturn("红烧排骨");
        when(service.preferredTitle("酸粉", "酸辣口味", true)).thenReturn("酸粉");
        when(repo.findCatalogNameContainedIn("番茄炒蛋")).thenReturn("番茄炒蛋");
        when(repo.findCatalogNameContainedIn("红烧排骨")).thenReturn("红烧排骨");

        XhsRecipeTitleBackfill.BackfillResult result = backfill.backfill();

        assertThat(result.scanned()).isEqualTo(3);
        assertThat(result.renamed()).isEqualTo(1);
        assertThat(result.attached()).isEqualTo(2);
        verify(repo).updateNoteTitle("n1", "番茄炒蛋");
        verify(repo).prependToSearchReady("k1:番茄炒蛋 做法", "番茄炒蛋 做法", "n1");
        verify(repo).prependToSearchReady("k1:红烧排骨 做法", "红烧排骨 做法", "n2");
        verify(repo, never()).updateNoteTitle("n2", "红烧排骨");
    }
}
