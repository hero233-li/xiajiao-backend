package cn.xuexizhitu.recipes.xhs;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 抓取桥错误 → 受控业务异常的统一映射。所有对外文案均为固定中文，不直接透出桥内部信息。
 */
final class XhsRecipeErrors {
    private static final Pattern RETRY_MINUTES = Pattern.compile("约\\s*(\\d+)\\s*分钟");

    private XhsRecipeErrors() {}

    static boolean is(XhsBridgeException e, String code) {
        return code.equals(e.code());
    }

    static String friendlyMessage(XhsBridgeException e) {
        if (e != null && "XHS_CAPTCHA_BLOCKED".equals(e.code())) {
            String raw = e.getMessage();
            if (raw != null) {
                Matcher m = RETRY_MINUTES.matcher(raw);
                if (m.find()) {
                    String suffix = raw.contains("重新登录") ? "；连续验证失败，请重新登录后再试" : "";
                    return "小红书安全验证中，约 " + m.group(1) + " 分钟后可重试" + suffix;
                }
                if (raw.contains("重新登录")) {
                    return "小红书安全验证中，已暂停自动抓取，请重新登录后再试";
                }
            }
        }
        return friendlyMessage(e.code());
    }

    static String friendlyMessage(String code) {
        return switch (code == null ? "" : code) {
            case "XHS_LOGIN_REQUIRED" -> "小红书登录已失效，请稍后重试";
            case "XHS_CAPTCHA_BLOCKED" -> "小红书安全验证中，请稍后重试";
            case "BRIDGE_BUSY" -> "小红书做法查询繁忙，请稍后再试";
            case "BRIDGE_TIMEOUT" -> "小红书做法查询超时，请稍后再试";
            case "XHS_NOT_FOUND" -> "没有找到该菜的小红书做法";
            case "XHS_TOKEN_EXPIRED" -> "小红书笔记链接已失效，请重新搜索";
            default -> "小红书做法服务暂时不可用，请稍后再试";
        };
    }

    static ErrorCode errorCode(String code) {
        return switch (code == null ? "" : code) {
            case "XHS_LOGIN_REQUIRED" -> ErrorCode.XHS_RECIPE_LOGIN_REQUIRED;
            case "XHS_CAPTCHA_BLOCKED" -> ErrorCode.XHS_RECIPE_CAPTCHA_BLOCKED;
            case "BRIDGE_BUSY" -> ErrorCode.XHS_RECIPE_BUSY;
            case "BRIDGE_TIMEOUT" -> ErrorCode.XHS_RECIPE_TIMEOUT;
            case "XHS_NOT_FOUND" -> ErrorCode.XHS_RECIPE_NOT_FOUND;
            case "XHS_TOKEN_EXPIRED" -> ErrorCode.XHS_RECIPE_TOKEN_EXPIRED;
            default -> ErrorCode.XHS_RECIPE_UNAVAILABLE;
        };
    }

    static BusinessException toBusiness(XhsBridgeException e) {
        return new BusinessException(errorCode(e.code()), friendlyMessage(e));
    }
}
