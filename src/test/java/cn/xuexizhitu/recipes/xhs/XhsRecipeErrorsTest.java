package cn.xuexizhitu.recipes.xhs;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class XhsRecipeErrorsTest {
    @Test
    void captchaCooldownMessageShowsFriendlyWaitMinutes() {
        XhsBridgeException e = new XhsBridgeException("XHS_CAPTCHA_BLOCKED", 429,
                "小红书安全验证中，约 87 分钟后可重试");
        assertEquals("小红书安全验证中，约 87 分钟后可重试", XhsRecipeErrors.friendlyMessage(e));
    }

    @Test
    void manualVerificationMessageAsksForRelogin() {
        XhsBridgeException e = new XhsBridgeException("XHS_CAPTCHA_BLOCKED", 429,
                "小红书安全验证中，已暂停自动抓取，请重新登录后再试");
        assertEquals("小红书安全验证中，已暂停自动抓取，请重新登录后再试", XhsRecipeErrors.friendlyMessage(e));
    }

    @Test
    void manualVerificationWithMinutesAppendsReloginHint() {
        XhsBridgeException e = new XhsBridgeException("XHS_CAPTCHA_BLOCKED", 429,
                "小红书安全验证中，约 1440 分钟后可重试；连续验证失败，已暂停自动抓取，请重新登录后再试");
        assertEquals("小红书安全验证中，约 1440 分钟后可重试；连续验证失败，请重新登录后再试",
                XhsRecipeErrors.friendlyMessage(e));
    }

    @Test
    void otherBridgeErrorsKeepCodeMapping() {
        XhsBridgeException e = new XhsBridgeException("XHS_LOGIN_REQUIRED", 503, "login required");
        assertEquals(XhsRecipeErrors.friendlyMessage("XHS_LOGIN_REQUIRED"), XhsRecipeErrors.friendlyMessage(e));
    }
}
