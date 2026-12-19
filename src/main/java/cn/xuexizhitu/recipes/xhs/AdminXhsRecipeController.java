package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.ApiResponse;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.BridgeLoginQr;
import cn.xuexizhitu.recipes.xhs.XhsRecipeProvider.BridgeStatus;
import cn.xuexizhitu.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员：查看 learning 抓取桥登录态 / 拉取登录二维码（仅透传桥状态，不落库）。 */
@RestController
@RequestMapping("/api/v1/admin/xhs-recipe")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "admin-xhs-recipe", description = "管理员 · 小红书做法抓取桥状态与登录二维码")
public class AdminXhsRecipeController {
    private final XhsRecipeService recipes;

    @GetMapping("/status")
    @Operation(summary = "抓取桥登录态、浏览器驻留与当日查询次数（仅统计，不设上限）")
    public ApiResponse<BridgeStatus> status() {
        CurrentUser.requireAdmin();
        return ApiResponse.ok(recipes.bridgeStatus());
    }

    @GetMapping("/login-qr")
    @Operation(summary = "获取独立小红书小号的登录二维码（PNG Base64）")
    public ApiResponse<BridgeLoginQr> loginQr() {
        CurrentUser.requireAdmin();
        return ApiResponse.ok(recipes.bridgeLoginQr());
    }
}
