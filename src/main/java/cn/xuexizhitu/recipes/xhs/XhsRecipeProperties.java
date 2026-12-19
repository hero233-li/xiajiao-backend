package cn.xuexizhitu.recipes.xhs;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 今日食谱 · 小红书做法（抓取桥 + 本地缓存 + 签名图片）配置。
 */
@ConfigurationProperties("app.xhs-recipe")
public record XhsRecipeProperties(
        boolean enabled,
        String bridgeBaseUrl,
        String bridgeToken,
        String mediaSecret,
        long mediaTtlSeconds,
        int refreshCooldownHours,
        int maxImagesPerNote,
        long maxImageBytes,
        int searchCacheHours,
        int detailCacheDays,
        int boardCacheHours) {

    public static final String DEFAULT_BRIDGE_BASE_URL = "http://172.18.0.1:18799";
    public static final long DEFAULT_MEDIA_TTL_SECONDS = 7200;
    public static final int DEFAULT_REFRESH_COOLDOWN_HOURS = 24;
    public static final int DEFAULT_MAX_IMAGES_PER_NOTE = 9;
    public static final long DEFAULT_MAX_IMAGE_BYTES = 2L * 1024 * 1024;
    public static final int DEFAULT_SEARCH_CACHE_HOURS = 24;
    public static final int DEFAULT_DETAIL_CACHE_DAYS = 7;
    public static final int DEFAULT_BOARD_CACHE_HOURS = 24;

    public XhsRecipeProperties {
        bridgeBaseUrl = normalizeBaseUrl(bridgeBaseUrl);
        bridgeToken = bridgeToken == null ? "" : bridgeToken.trim();
        mediaSecret = mediaSecret == null ? "" : mediaSecret.trim();
        if (mediaTtlSeconds <= 0) mediaTtlSeconds = DEFAULT_MEDIA_TTL_SECONDS;
        if (refreshCooldownHours <= 0) refreshCooldownHours = DEFAULT_REFRESH_COOLDOWN_HOURS;
        if (maxImagesPerNote <= 0) maxImagesPerNote = DEFAULT_MAX_IMAGES_PER_NOTE;
        if (maxImagesPerNote > DEFAULT_MAX_IMAGES_PER_NOTE) maxImagesPerNote = DEFAULT_MAX_IMAGES_PER_NOTE;
        if (maxImageBytes <= 0) maxImageBytes = DEFAULT_MAX_IMAGE_BYTES;
        if (searchCacheHours <= 0) searchCacheHours = DEFAULT_SEARCH_CACHE_HOURS;
        if (detailCacheDays <= 0) detailCacheDays = DEFAULT_DETAIL_CACHE_DAYS;
        if (boardCacheHours <= 0) boardCacheHours = DEFAULT_BOARD_CACHE_HOURS;
    }

    private static String normalizeBaseUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value.isEmpty() ? DEFAULT_BRIDGE_BASE_URL : value;
    }
}
