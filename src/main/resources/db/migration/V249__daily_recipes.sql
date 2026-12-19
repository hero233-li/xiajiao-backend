-- 今日食谱模块：新增独立 RBAC 权限码 recipes，并落库菜谱池与每日三餐搭配记录，支持多端同步。
SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';

-- 1. 新增独立 RBAC 权限码（ADMIN 默认拥有；普通用户通过后台 RBAC 单独授权）
INSERT INTO `app_permission` (`code`, `name`, `category`, `parent_code`, `route_prefix`, `sort_order`, `enabled`) VALUES
 ('recipes', '今日食谱', 'MENU', NULL, '/recipes', 65, true);

INSERT INTO `app_role_permission` (`role`, `permission_code`) VALUES
 ('ADMIN', 'recipes');

INSERT INTO `app_api_permission_rule` (`path_prefix`, `permission_code`, `enabled`) VALUES
 ('/api/v1/recipes', 'recipes', true);

-- 2. 用户菜谱池（每用户独立，首次访问自动初始化精选家常食谱）
CREATE TABLE `recipe_item` (
 `id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 `user_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 `name` varchar(120) NOT NULL,
 `meal_type` varchar(20) NOT NULL,
 `tags` varchar(255) NOT NULL DEFAULT '',
 `calories` integer NOT NULL DEFAULT 0,
 `prep_minutes` integer NOT NULL DEFAULT 15,
 `ingredients` text NOT NULL,
 `steps` text NOT NULL,
 `favorite` boolean NOT NULL DEFAULT false,
 `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 KEY `idx_recipe_item_user_meal` (`user_id`, `meal_type`),
 CONSTRAINT `fk_recipe_item_user` FOREIGN KEY (`user_id`) REFERENCES `app_user`(`id`) ON DELETE CASCADE,
 CONSTRAINT `ck_recipe_item_meal` CHECK (`meal_type` IN ('BREAKFAST', 'LUNCH', 'DINNER', 'SNACK')),
 CONSTRAINT `ck_recipe_item_cal` CHECK (`calories` >= 0),
 CONSTRAINT `ck_recipe_item_prep` CHECK (`prep_minutes` >= 0),
 CONSTRAINT `ck_recipe_item_fav` CHECK (`favorite` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

-- 3. 每日食谱搭配记录（按用户 + 日期 + 餐次唯一，保存抽签/手选结果与打卡状态）
CREATE TABLE `daily_meal_plan` (
 `id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 `user_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 `plan_date` date NOT NULL,
 `meal_type` varchar(20) NOT NULL,
 `recipe_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 `recipe_name` varchar(120) NOT NULL,
 `tags` varchar(255) NOT NULL DEFAULT '',
 `calories` integer NOT NULL DEFAULT 0,
 `prep_minutes` integer NOT NULL DEFAULT 15,
 `ingredients` text NOT NULL,
 `steps` text NOT NULL,
 `eaten` boolean NOT NULL DEFAULT false,
 `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 UNIQUE KEY `uk_daily_meal_user_date_slot` (`user_id`, `plan_date`, `meal_type`),
 KEY `idx_daily_meal_user_date` (`user_id`, `plan_date`),
 CONSTRAINT `fk_daily_meal_user` FOREIGN KEY (`user_id`) REFERENCES `app_user`(`id`) ON DELETE CASCADE,
 CONSTRAINT `fk_daily_meal_recipe` FOREIGN KEY (`recipe_id`) REFERENCES `recipe_item`(`id`) ON DELETE SET NULL,
 CONSTRAINT `ck_daily_meal_type` CHECK (`meal_type` IN ('BREAKFAST', 'LUNCH', 'DINNER', 'SNACK')),
 CONSTRAINT `ck_daily_meal_cal` CHECK (`calories` >= 0),
 CONSTRAINT `ck_daily_meal_prep` CHECK (`prep_minutes` >= 0),
 CONSTRAINT `ck_daily_meal_eaten` CHECK (`eaten` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
