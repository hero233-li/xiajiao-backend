package cn.xuexizhitu.recipes.xhs;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 小红书公共榜单缓存（xhs_recipe_board_cache）。全站共享，不按用户隔离。
 */
@Repository
@RequiredArgsConstructor
class XhsRecipeBoardRepository {
    private final JdbcTemplate jdbc;

    record Row(String category, String periodKey, String itemsJson, LocalDateTime refreshedAt) {}

    Optional<Row> find(String category) {
        List<Row> rows = jdbc.query(
                "SELECT category, period_key, items_json, refreshed_at FROM xhs_recipe_board_cache WHERE category = ?",
                (rs, i) -> new Row(
                        rs.getString("category"),
                        rs.getString("period_key"),
                        rs.getString("items_json"),
                        rs.getObject("refreshed_at", LocalDateTime.class)),
                category);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    List<Row> findAll() {
        return jdbc.query(
                "SELECT category, period_key, items_json, refreshed_at FROM xhs_recipe_board_cache",
                (rs, i) -> new Row(
                        rs.getString("category"),
                        rs.getString("period_key"),
                        rs.getString("items_json"),
                        rs.getObject("refreshed_at", LocalDateTime.class)));
    }

    void upsert(String category, String periodKey, String itemsJson) {
        jdbc.update(
                "INSERT INTO xhs_recipe_board_cache (category, period_key, items_json, refreshed_at, updated_at) "
                        + "VALUES (?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)) "
                        + "ON DUPLICATE KEY UPDATE period_key = VALUES(period_key), items_json = VALUES(items_json), "
                        + "refreshed_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)",
                category, periodKey, itemsJson);
    }
}
