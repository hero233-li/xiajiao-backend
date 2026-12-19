package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.ApiResponse;
import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/recipes/xhs")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "recipes-xhs-board", description = "今日食谱 · 小红书榜单（最新/最热/每日/每周/每月，估算榜单）")
public class XhsBoardController {
    private final XhsBoardService boardService;
    private final XhsRecipeImportService importService;

    public record ImportRequest(String noteId) {}

    @GetMapping("/pool")
    @Operation(summary = "全局共享的小红书菜谱榜（每维度首屏最多 10 条，可 offset 分页；非官方榜单，按发布时间与互动量估算）")
    public ApiResponse<XhsBoardService.BoardPageDto> pool(
            @RequestParam(value = "category", defaultValue = "hot") String category,
            @RequestParam(value = "offset", defaultValue = "0") int offset,
            @RequestParam(value = "limit", defaultValue = "10") int limit) {
        return ApiResponse.ok(boardService.getPool(category, offset, limit));
    }

    @PostMapping("/pool/import")
    @Operation(summary = "将小红书榜单中的笔记加入当前用户自己的菜谱池（同名去重；缺失字段按正文推断并返回提示）")
    public ApiResponse<XhsRecipeImportService.ImportResult> importToPool(@RequestBody ImportRequest req) {
        if (req == null) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请求不能为空");
        }
        return ApiResponse.ok(importService.importNote(req.noteId()));
    }
}
