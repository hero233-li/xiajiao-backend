-- 菜谱大全每日补充日志：每个自然日只执行一次补录（服务启动时若当天未跑会补跑）。
SET NAMES utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE TABLE `recipe_catalog_refill_log` (
 `refill_date` date NOT NULL PRIMARY KEY,
 `added_count` int NOT NULL DEFAULT 0,
 `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
