SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';

-- 评论与详情解耦后单独缓存元数据：首批/「查看更多」各自回源，二次打开直接读 comments_json。
CREATE TABLE `xhs_recipe_comment_meta` (
 `note_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 `total` integer NOT NULL DEFAULT 0,
 `has_more` tinyint(1) NOT NULL DEFAULT 1,
 `fetched_at` datetime(6) NULL,
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT `fk_xhs_comment_note` FOREIGN KEY (`note_id`) REFERENCES `xhs_recipe_note_cache` (`note_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
