-- V257: V256 已将 789 条小红书来源菜名的 source 归为 xhs，但旧标签仍留有「经典」。
-- 统一把 source='xhs' 且 tags 含「经典」的标签改为「小红书」，避免卡片把小红书来源显示成经典菜。
SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';
UPDATE `recipe_catalog`
SET `tags` = REPLACE(`tags`, '经典', '小红书'), `updated_at` = CURRENT_TIMESTAMP(6)
WHERE `source` = 'xhs' AND `tags` LIKE '%经典%';
