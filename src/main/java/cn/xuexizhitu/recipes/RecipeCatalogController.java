package cn.xuexizhitu.recipes;

import cn.xuexizhitu.common.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** 全菜谱目录与我的收藏/浏览记录（沿用 /api/v1/recipes 的 recipes RBAC 权限规则）。 */
@RestController
@RequestMapping("/api/v1/recipes/catalog")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "recipes", description = "全菜谱目录、收藏与浏览轨迹")
public class RecipeCatalogController {
    private final RecipeCatalogService catalog;

    public record FavoriteBody(boolean favorite) {}
    public record FavoriteNameBody(String name, boolean favorite) {}
    public record NameBody(String name) {}

    @GetMapping
    @Operation(summary = "全菜谱分页：全球共享菜名目录，带当前用户收藏/浏览标记；默认最近浏览置前后按热度")
    public ApiResponse<RecipeCatalogService.CatalogPageDto> list(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "sort", required = false) String sort,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "onlyViewed", required = false, defaultValue = "false") boolean onlyViewed,
            @RequestParam(value = "onlyFavorite", required = false, defaultValue = "false") boolean onlyFavorite,
            @RequestParam(value = "offset", required = false, defaultValue = "0") int offset,
            @RequestParam(value = "limit", required = false, defaultValue = "30") int limit) {
        return ApiResponse.ok(catalog.list(q, sort, category, onlyViewed, onlyFavorite, offset, limit));
    }

    @GetMapping("/categories")
    @Operation(summary = "全菜谱分类及数量（分类筛选）")
    public ApiResponse<List<RecipeCatalogService.CategoryCountDto>> categories() {
        return ApiResponse.ok(catalog.categories());
    }

    @GetMapping("/names")
    @Operation(summary = "全菜谱菜名列表（首页词条云一次性拉取，无分页）")
    public ApiResponse<List<String>> names() {
        return ApiResponse.ok(catalog.allNames());
    }

    @GetMapping("/favorites")
    @Operation(summary = "我的收藏菜谱（我的菜谱池）")
    public ApiResponse<RecipeCatalogService.CatalogPageDto> favorites(
            @RequestParam(value = "offset", required = false, defaultValue = "0") int offset,
            @RequestParam(value = "limit", required = false, defaultValue = "60") int limit) {
        return ApiResponse.ok(catalog.favorites(offset, limit));
    }

    @PostMapping("/{id}/favorite")
    @Operation(summary = "收藏菜谱")
    public ApiResponse<RecipeCatalogService.CatalogItemDto> favorite(
            @PathVariable String id, @RequestBody(required = false) FavoriteBody body) {
        boolean favorite = body == null || body.favorite();
        return ApiResponse.ok(catalog.setFavorite(id, favorite));
    }

    @PostMapping("/favorite-by-name")
    @Operation(summary = "按菜名收藏/取消收藏（榜单卡片使用，标题自动匹配最长目录菜名）")
    public ApiResponse<RecipeCatalogService.CatalogItemDto> favoriteByName(
            @RequestBody FavoriteNameBody body) {
        boolean favorite = body == null || body.favorite();
        String name = body == null ? null : body.name();
        return ApiResponse.ok(catalog.setFavoriteByName(name, favorite));
    }

    @DeleteMapping("/{id}/favorite")
    @Operation(summary = "取消收藏菜谱")
    public ApiResponse<RecipeCatalogService.CatalogItemDto> unfavorite(@PathVariable String id) {
        return ApiResponse.ok(catalog.deleteFavorite(id));
    }

    @PostMapping("/{id}/view")
    @Operation(summary = "记录当前用户浏览了该菜谱")
    public ApiResponse<RecipeCatalogService.CatalogItemDto> view(@PathVariable String id) {
        return ApiResponse.ok(catalog.recordCurrentUserView(id));
    }

    @PostMapping("/view")
    @Operation(summary = "按菜名记录浏览；菜名不存在时自动加入全目录（来源 viewed）")
    public ApiResponse<RecipeCatalogService.CatalogItemDto> viewByName(@RequestBody NameBody body) {
        return ApiResponse.ok(catalog.recordViewByName(body == null ? null : body.name()));
    }
}
