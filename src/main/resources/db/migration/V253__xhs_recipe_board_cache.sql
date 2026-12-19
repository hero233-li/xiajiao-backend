SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';

-- 菜谱池「小红书公共榜单」全站共享缓存：按维度 + 周期（日/周/月）各存一份 Top 候选。
-- 最新/最热/每日：period_key=yyyy-MM-dd；每周：yyyy-Www；每月：yyyy-MM。
CREATE TABLE `xhs_recipe_board_cache` (
 `category` varchar(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 `period_key` varchar(16) NOT NULL,
 `items_json` mediumtext NOT NULL,
 `refreshed_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT `ck_xhs_board_category` CHECK (`category` IN ('latest', 'hot', 'daily', 'weekly', 'monthly'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
