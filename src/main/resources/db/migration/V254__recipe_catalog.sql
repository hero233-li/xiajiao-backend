-- 食谱全目录：全局共享菜名目录（小红书热门采集 + 经典菜补充），以及按用户隔离的收藏/浏览记录。
-- 不改动既有 V249 的 recipe_item / daily_meal_plan；今日打卡复用 daily_meal_plan（recipe_id 允许 NULL）。
SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';

CREATE TABLE `recipe_catalog` (
 `id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 `name` varchar(120) NOT NULL,
 `category` varchar(30) NOT NULL DEFAULT '家常菜',
 `heat` bigint NOT NULL DEFAULT 0,
 `note_count` int NOT NULL DEFAULT 0,
 `source` varchar(20) NOT NULL DEFAULT 'classic',
 `tags` varchar(255) NOT NULL DEFAULT '',
 `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY `uk_recipe_catalog_name` (`name`),
 KEY `idx_recipe_catalog_source_heat` (`source`, `heat`),
 KEY `idx_recipe_catalog_heat` (`heat`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE `recipe_catalog_favorite` (
 `user_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 `catalog_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY (`user_id`, `catalog_id`),
 KEY `idx_recipe_catalog_favorite_user_time` (`user_id`, `created_at`),
 CONSTRAINT `fk_recipe_catalog_favorite_user` FOREIGN KEY (`user_id`) REFERENCES `app_user`(`id`) ON DELETE CASCADE,
 CONSTRAINT `fk_recipe_catalog_favorite_catalog` FOREIGN KEY (`catalog_id`) REFERENCES `recipe_catalog`(`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE `recipe_catalog_view` (
 `user_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 `catalog_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 `view_count` int NOT NULL DEFAULT 1,
 `first_viewed_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `last_viewed_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 PRIMARY KEY (`user_id`, `catalog_id`),
 KEY `idx_recipe_catalog_view_user_last` (`user_id`, `last_viewed_at`),
 CONSTRAINT `fk_recipe_catalog_view_user` FOREIGN KEY (`user_id`) REFERENCES `app_user`(`id`) ON DELETE CASCADE,
 CONSTRAINT `fk_recipe_catalog_view_catalog` FOREIGN KEY (`catalog_id`) REFERENCES `recipe_catalog`(`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
