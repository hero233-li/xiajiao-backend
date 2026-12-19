package cn.xuexizhitu.recipes;

import cn.xuexizhitu.common.BusinessException;
import cn.xuexizhitu.common.ErrorCode;
import cn.xuexizhitu.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 全菜谱目录：全局共享的菜名库 + 用户收藏/浏览记录。
 * 目录种子在 Flyway V254（表）与 V255（909 条：157 条小红书标题/榜单来源 + 752 条经典菜编辑补充）中。
 */
@Service
@RequiredArgsConstructor
public class RecipeCatalogService {
    private final JdbcTemplate jdbc;

    public record CatalogItemDto(
            String id,
            String name,
            String category,
            long heat,
            int noteCount,
            String source,
            List<String> tags,
            boolean favorite,
            boolean viewed,
            boolean cached,
            String lastViewedAt) {}

    public record CatalogPageDto(
            List<CatalogItemDto> items,
            int total,
            int offset,
            int limit,
            boolean hasMore,
            int totalAll,
            int viewedTotal,
            int favoriteTotal) {}

    private static final String FROM = "FROM recipe_catalog c "
            + "LEFT JOIN recipe_catalog_favorite f ON f.catalog_id = c.id AND f.user_id = ? "
            + "LEFT JOIN recipe_catalog_view v ON v.catalog_id = c.id AND v.user_id = ? ";

    private static final String SELECT = "SELECT c.id, c.name, c.category, c.heat, c.note_count, c.source, c.tags, "
            + "CASE WHEN f.catalog_id IS NULL THEN 0 ELSE 1 END AS favorite, "
            + "CASE WHEN v.catalog_id IS NOT NULL AND EXISTS (SELECT 1 FROM xhs_recipe_note_cache n "
            + "WHERE n.detail_status = 'FULL' AND n.title LIKE CONCAT('%', c.name, '%')) THEN 1 ELSE 0 END AS viewed, "
            + "CASE WHEN EXISTS (SELECT 1 FROM xhs_recipe_note_cache n WHERE n.detail_status = 'FULL' "
            + "AND n.title LIKE CONCAT('%', c.name, '%')) THEN 1 ELSE 0 END AS cached, v.last_viewed_at "
            + FROM;

    public CatalogPageDto list(String rawQuery, String rawSort, String rawCategory, boolean onlyViewed, boolean onlyFavorite,
                               int rawOffset, int rawLimit) {
        String userId = CurrentUser.idOrThrow();
        int offset = Math.max(0, rawOffset);
        int limit = Math.max(1, Math.min(60, rawLimit));
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        params.add(userId);
        params.add(userId);
        if (rawQuery != null && !rawQuery.isBlank()) {
            String like = "%" + escapeLike(rawQuery.trim()) + "%";
            where.append(" AND c.name LIKE ? ESCAPE '!'");
            params.add(like);
        }
        if (rawCategory != null && !rawCategory.isBlank()) {
            where.append(" AND c.category = ?");
            params.add(rawCategory.trim());
        }
        if (onlyViewed) {
            where.append(" AND v.catalog_id IS NOT NULL AND EXISTS (SELECT 1 FROM xhs_recipe_note_cache n "
                    + "WHERE n.detail_status = 'FULL' AND n.title LIKE CONCAT('%', c.name, '%'))");
        }
        if (onlyFavorite) {
            where.append(" AND f.catalog_id IS NOT NULL");
        }
        String order;
        String sort = rawSort == null ? "" : rawSort.trim().toLowerCase(Locale.ROOT);
        if ("recent".equals(sort) || onlyViewed) {
            order = " ORDER BY v.last_viewed_at IS NULL ASC, v.last_viewed_at DESC, c.heat DESC, c.name ASC";
        } else if (onlyFavorite) {
            order = " ORDER BY f.created_at DESC, c.heat DESC, c.name ASC";
        } else {
            // 默认：最近浏览过的菜置前，其次按真实互动热度；同热度按来源与名称稳定排序
            order = " ORDER BY v.catalog_id IS NULL ASC, v.last_viewed_at DESC, "
                    + "CASE WHEN c.source = 'xhs' THEN 0 ELSE 1 END ASC, c.heat DESC, c.name ASC";
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) " + FROM + where, Integer.class,
                params.toArray());
        int safeTotal = total == null ? 0 : total;
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(limit);
        pageParams.add(offset);
        List<CatalogItemDto> items = jdbc.query(SELECT + where + order + " LIMIT ? OFFSET ?",
                this::map, pageParams.toArray());
        int totalAll = count("SELECT COUNT(*) FROM recipe_catalog");
        int viewedTotal = jdbc.queryForObject(
                "SELECT COUNT(*) FROM recipe_catalog_view v JOIN recipe_catalog c ON c.id = v.catalog_id "
                        + "WHERE v.user_id = ? AND EXISTS (SELECT 1 FROM xhs_recipe_note_cache n "
                        + "WHERE n.detail_status = 'FULL' AND n.title LIKE CONCAT('%', c.name, '%'))",
                Integer.class, userId);
        int favoriteTotal = jdbc.queryForObject(
                "SELECT COUNT(*) FROM recipe_catalog_favorite f JOIN recipe_catalog c ON c.id = f.catalog_id WHERE f.user_id = ?",
                Integer.class, userId);
        return new CatalogPageDto(items, safeTotal, offset, limit, offset + items.size() < safeTotal,
                totalAll, viewedTotal, favoriteTotal);
    }

    public CatalogPageDto favorites(int rawOffset, int rawLimit) {
        return list(null, "favorite", null, false, true, rawOffset, rawLimit);
    }

    public record CategoryCountDto(String category, int count) {}

    /** 全菜谱分类筛选项与各自数量（固定分类来自目录种子，不随用户变化）。 */
    public List<CategoryCountDto> categories() {
        CurrentUser.idOrThrow();
        return jdbc.query(
                "SELECT category, COUNT(*) AS cnt FROM recipe_catalog GROUP BY category ORDER BY cnt DESC, category ASC",
                (rs, rowNum) -> new CategoryCountDto(rs.getString("category"), rs.getInt("cnt")));
    }

    public CatalogItemDto getItem(String userId, String id) {
        List<CatalogItemDto> rows = jdbc.query(SELECT + " WHERE c.id = ?", this::map, userId, userId, id);
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "菜谱不存在");
        }
        return rows.get(0);
    }

    /** 首页词条云用：一次返回全目录菜名（仅名称，避免拉整页详情）。按热度优先排序。 */
    public List<String> allNames() {
        CurrentUser.idOrThrow();
        return jdbc.queryForList(
                "SELECT name FROM recipe_catalog ORDER BY heat DESC, name ASC", String.class);
    }

    public CatalogItemDto setFavorite(String id, boolean favorite) {
        String userId = CurrentUser.idOrThrow();
        getItem(userId, id);
        if (favorite) {
            jdbc.update("INSERT IGNORE INTO recipe_catalog_favorite (user_id, catalog_id) VALUES (?, ?)", userId, id);
        } else {
            jdbc.update("DELETE FROM recipe_catalog_favorite WHERE user_id = ? AND catalog_id = ?", userId, id);
        }
        return getItem(userId, id);
    }

    /**
     * 榜单笔记标题通常带修饰语（如「巨下饭的番茄炒蛋」）。这里只在目录里查找已存在的最长匹配菜名，
     * 不创建新条目，供 /recipes/xhs/pool 给每个卡片标注收藏状态。
     */
    public CatalogItemDto findExistingByName(String rawName) {
        String userId = CurrentUser.idOrThrow();
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty()) return null;
        if (name.length() > 120) name = name.substring(0, 120);
        List<CatalogItemDto> rows = jdbc.query(SELECT + " WHERE c.name = ?", this::map, userId, userId, name);
        if (!rows.isEmpty()) return rows.get(0);
        List<CatalogItemDto> contained = jdbc.query(
                SELECT + " WHERE ? LIKE CONCAT('%', c.name, '%') ORDER BY CHAR_LENGTH(c.name) DESC, c.heat DESC LIMIT 1",
                this::map, userId, userId, name);
        return contained.isEmpty() ? null : contained.get(0);
    }

    /**
     * 榜单卡片上的「收藏」：按标题匹配目录菜名（没有匹配时按标题建一条 viewed 目录项），
     * 再写入当前用户的收藏，从而立即出现在「我的菜谱池」。不触发任何小红书抓取。
     */
    @Transactional
    public CatalogItemDto setFavoriteByName(String rawName, boolean favorite) {
        CatalogItemDto item = resolveByName(rawName, true);
        return setFavorite(item.id(), favorite);
    }

    public CatalogItemDto deleteFavorite(String id) {
        return setFavorite(id, false);
    }

    @Transactional
    public CatalogItemDto recordView(String userId, String catalogId) {
        getItem(userId, catalogId);
        jdbc.update("INSERT INTO recipe_catalog_view (user_id, catalog_id) VALUES (?, ?) "
                        + "ON DUPLICATE KEY UPDATE view_count = view_count + 1, last_viewed_at = CURRENT_TIMESTAMP(6)",
                userId, catalogId);
        return getItem(userId, catalogId);
    }

    public CatalogItemDto recordCurrentUserView(String catalogId) {
        return recordView(CurrentUser.idOrThrow(), catalogId);
    }

    @Transactional
    public CatalogItemDto recordViewByName(String rawName) {
        String userId = CurrentUser.idOrThrow();
        CatalogItemDto item = resolveByName(rawName, true);
        return recordView(userId, item.id());
    }

    /** 根据 catalogId 或菜名解析目录项；菜名不存在且 create=true 时新建一个浏览来源的目录项。 */
    @Transactional
    public CatalogItemDto resolveForCheckin(String rawCatalogId, String rawDishName) {
        if (rawCatalogId != null && !rawCatalogId.isBlank()) {
            return getItem(CurrentUser.idOrThrow(), rawCatalogId.trim());
        }
        if (rawDishName == null || rawDishName.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "请选择一道菜");
        }
        return resolveByName(rawDishName, true);
    }

    private CatalogItemDto resolveByName(String rawName, boolean create) {
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_PARAMETER, "菜名不能为空");
        }
        if (name.length() > 120) {
            name = name.substring(0, 120);
        }
        List<CatalogItemDto> rows = jdbc.query(SELECT + " WHERE c.name = ?", this::map,
                CurrentUser.idOrThrow(), CurrentUser.idOrThrow(), name);
        if (!rows.isEmpty()) {
            return rows.get(0);
        }
        // 榜单/搜索笔记标题常带修饰语：从标题里挑出最长的已有菜名（如「巨下饭的番茄炒蛋」→「番茄炒蛋」）。
        List<CatalogItemDto> contained = jdbc.query(
                SELECT + " WHERE ? LIKE CONCAT('%', c.name, '%') ORDER BY CHAR_LENGTH(c.name) DESC, c.heat DESC LIMIT 1",
                this::map, CurrentUser.idOrThrow(), CurrentUser.idOrThrow(), name);
        if (!contained.isEmpty()) {
            return contained.get(0);
        }
        if (!create) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "菜谱不存在");
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO recipe_catalog (id, name, category, heat, note_count, source, tags) "
                        + "VALUES (?, ?, '家常菜', 0, 0, 'viewed', '浏览')",
                id, name);
        return getItem(CurrentUser.idOrThrow(), id);
    }

    private CatalogItemDto map(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp last = rs.getTimestamp("last_viewed_at");
        return new CatalogItemDto(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("category"),
                rs.getLong("heat"),
                rs.getInt("note_count"),
                rs.getString("source"),
                splitTags(rs.getString("tags")),
                rs.getBoolean("favorite"),
                rs.getBoolean("viewed"),
                rs.getBoolean("cached"),
                last == null ? null : last.toLocalDateTime().toString());
    }

    private int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static List<String> splitTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split("[,，]")).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }

    private static String escapeLike(String s) {
        return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
