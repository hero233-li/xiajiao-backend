package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.ApiResponse;
import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

@RestController
@RequestMapping("/api/v1/recipes/xhs")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "recipes-xhs", description = "今日食谱 · 小红书做法（全站共享缓存）")
public class XhsRecipeController {
    private final XhsRecipeService recipes;
    private final XhsMediaStorage mediaStorage;

    @GetMapping("/search")
    @Operation(summary = "按菜名搜索小红书做法（全站共享缓存；forceRefresh 仅管理员可用且受冷却约束）")
    public ApiResponse<XhsRecipeService.SearchResultDto> search(
            @RequestParam(value = "dishName", required = false) String dishName,
            @RequestParam(value = "forceRefresh", defaultValue = "false") boolean forceRefresh,
            @RequestParam(value = "offset", defaultValue = "0") int offset,
            @RequestParam(value = "limit", defaultValue = "10") int limit) {
        return ApiResponse.ok(recipes.searchCards(dishName, forceRefresh, offset, limit));
    }

    @GetMapping("/notes/{noteId}")
    @Operation(summary = "读取某条小红书笔记的完整做法（正文/标签/转存图片，全站共享缓存）")
    public ApiResponse<XhsRecipeService.DetailDto> detail(
            @PathVariable("noteId") String noteId,
            @RequestParam(value = "dishName", required = false) String dishName,
            @RequestParam(value = "forceRefresh", defaultValue = "false") boolean forceRefresh) {
        return ApiResponse.ok(recipes.getNoteDetail(noteId, dishName, forceRefresh));
    }

    @GetMapping("/notes/{noteId}/comments")
    @Operation(summary = "读取某条笔记的评论区（独立缓存；more=true 时按需向抓取桥加载后续评论）")
    public ApiResponse<XhsRecipeService.CommentsDto> comments(
            @PathVariable("noteId") String noteId,
            @RequestParam(value = "dishName", required = false) String dishName,
            @RequestParam(value = "more", defaultValue = "false") boolean more) {
        return ApiResponse.ok(recipes.getNoteComments(noteId, dishName, more));
    }

    @PostMapping("/warm")
    @Operation(summary = "轻量预热小红书抓取桥的 Chrome（不消耗抓取次数，失败静默）")
    public ApiResponse<java.util.Map<String, Object>> warm() {
        recipes.warmBridge();
        return ApiResponse.ok(java.util.Map.of("warmed", true));
    }

    @GetMapping("/media/{noteId}/{fileName}")
    @Operation(summary = "读取已转存的小红书图片（HMAC 签名 + 有效期，免登录）")
    public ResponseEntity<Resource> media(
            @PathVariable("noteId") String noteId,
            @PathVariable("fileName") String fileName,
            @RequestParam(value = "exp", required = false) Long exp,
            @RequestParam(value = "sig", required = false) String sig) {
        if (!mediaStorage.verifySignature(noteId, fileName, exp, sig)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "图片链接无效或已过期");
        }
        Path file;
        try {
            file = mediaStorage.resolve(noteId, fileName);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "图片不存在");
        }
        if (!Files.isRegularFile(file)) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "图片不存在");
        }
        Optional<MediaType> type = MediaTypeFactory.getMediaType(fileName);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(3600)).cachePrivate())
                .contentType(type.orElse(MediaType.APPLICATION_OCTET_STREAM))
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(file));
    }
}
