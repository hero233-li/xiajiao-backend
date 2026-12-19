package cn.xuexizhitu.recipes;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RecipeServiceTest {

    private final RecipeService service = new RecipeService(mock(JdbcTemplate.class), mock(RecipeCatalogService.class));

    @Test
    void pickRecipePrefersTagAndAvoidsCurrentDish() {
        List<RecipeService.RecipeItemDto> pool = List.of(
                new RecipeService.RecipeItemDto("r1", "番茄牛腩饭", "LUNCH", List.of("家常", "下饭"), 640, 35, "牛腩", "炖", false),
                new RecipeService.RecipeItemDto("r2", "鸡胸藜麦饭", "LUNCH", List.of("减脂", "高蛋白"), 510, 18, "鸡胸", "煎", true),
                new RecipeService.RecipeItemDto("r3", "虾仁滑蛋饭", "LUNCH", List.of("快手", "高蛋白"), 560, 12, "虾仁", "炒", false));

        RecipeService.RecipeItemDto picked = service.pickRecipe(pool, "LUNCH", "高蛋白", false, "r2");
        assertThat(picked).isNotNull();
        assertThat(picked.id()).isEqualTo("r3");
    }

    @Test
    void pickRecipeFallsBackToSameMealWhenFilterMatchesNothing() {
        List<RecipeService.RecipeItemDto> pool = List.of(
                new RecipeService.RecipeItemDto("b1", "燕麦碗", "BREAKFAST", List.of("快手"), 320, 8, "燕麦", "煮", false),
                new RecipeService.RecipeItemDto("l1", "照烧鸡腿饭", "LUNCH", List.of("下饭"), 650, 22, "鸡腿", "煎", true));

        RecipeService.RecipeItemDto picked = service.pickRecipe(pool, "BREAKFAST", "不存在标签", true, null);
        assertThat(picked).isNotNull();
        assertThat(picked.id()).isEqualTo("b1");
    }
}
