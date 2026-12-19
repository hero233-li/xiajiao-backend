package cn.xuexizhitu.recipes;

import cn.xuexizhitu.common.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/recipes")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "recipes", description = "今日食谱与随机抽签搭配")
public class RecipeController {
    private final RecipeService recipes;

    public record FavoriteBody(boolean favorite) {}

    @GetMapping("/daily")
    @Operation(summary = "读取指定日期的今日食谱搭配（默认当天，首次自动初始化菜谱池）")
    public ApiResponse<RecipeService.DailyPlanDto> getDaily(
            @RequestParam(value = "date", required = false) String date) {
        return ApiResponse.ok(recipes.getDailyPlan(date));
    }

    @PostMapping("/daily/draw")
    @Operation(summary = "一键生成今日搭配或单餐随机抽签并持久化")
    public ApiResponse<RecipeService.DailyPlanDto> drawDaily(
            @RequestBody(required = false) RecipeService.DrawRequest body) {
        return ApiResponse.ok(recipes.drawDaily(body));
    }

    @PutMapping("/daily/slot")
    @Operation(summary = "手动指定某餐次的菜谱")
    public ApiResponse<RecipeService.DailyPlanDto> setSlot(
            @RequestBody RecipeService.SetSlotRequest body) {
        return ApiResponse.ok(recipes.setSlot(body));
    }

    @PatchMapping("/daily/slot/eaten")
    @Operation(summary = "切换某餐次的已吃打卡状态")
    public ApiResponse<RecipeService.DailyPlanDto> setSlotEaten(
            @RequestBody RecipeService.SetEatenRequest body) {
        return ApiResponse.ok(recipes.setSlotEaten(body));
    }

    @PostMapping("/today/checkin")
    @Operation(summary = "把全菜谱/榜单的一道菜加入某天某餐次（冲突时先回 conflict，replace=true 才替换）")
    public ApiResponse<RecipeService.CheckinResultDto> checkin(
            @RequestBody RecipeService.CheckinRequest body) {
        return ApiResponse.ok(recipes.checkin(body));
    }

    @GetMapping("/items")
    @Operation(summary = "列出当前用户的菜谱池")
    public ApiResponse<List<RecipeService.RecipeItemDto>> listItems(
            @RequestParam(value = "mealType", required = false) String mealType) {
        return ApiResponse.ok(recipes.listItems(mealType));
    }

    @PostMapping("/items")
    @Operation(summary = "新增一道自定义菜谱到菜谱池")
    public ApiResponse<RecipeService.RecipeItemDto> createItem(
            @RequestBody RecipeService.CreateRecipeRequest body) {
        return ApiResponse.ok(recipes.createItem(body));
    }

    @PatchMapping("/items/{id}/favorite")
    @Operation(summary = "收藏或取消收藏菜谱")
    public ApiResponse<RecipeService.RecipeItemDto> toggleFavorite(
            @PathVariable String id,
            @RequestBody FavoriteBody body) {
        return ApiResponse.ok(recipes.toggleFavorite(id, body != null && body.favorite()));
    }

    @DeleteMapping("/items/{id}")
    @Operation(summary = "从菜谱池删除一道菜谱")
    public ApiResponse<Void> deleteItem(@PathVariable String id) {
        recipes.deleteItem(id);
        return ApiResponse.ok(null);
    }
}
