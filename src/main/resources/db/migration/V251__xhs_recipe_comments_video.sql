SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';

ALTER TABLE `xhs_recipe_note_cache`
 ADD COLUMN `video_json` text NULL AFTER `images_json`,
 ADD COLUMN `comments_json` mediumtext NULL AFTER `video_json`;

-- 旧搜索结果只有 3 个候选且不含评论/视频：作废搜索缓存，让下一次查询重新抓取 20 个候选。
DELETE FROM `xhs_recipe_search_cache`;

-- 旧详情缓存没有评论区与视频流：降级为摘要态，下次打开时按「摘要 + 视频 + 评论」整包重抓并缓存。
UPDATE `xhs_recipe_note_cache`
 SET `detail_status` = 'SUMMARY_ONLY', `detail_fetched_at` = NULL
 WHERE `detail_status` = 'FULL' AND `comments_json` IS NULL;
