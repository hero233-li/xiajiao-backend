SET NAMES utf8mb4 COLLATE utf8mb4_0900_bin;
SET time_zone = '+00:00';

CREATE TABLE `xhs_recipe_search_cache` (
 `query_key` varchar(120) NOT NULL PRIMARY KEY,
 `keyword` varchar(150) NOT NULL,
 `status` varchar(20) NOT NULL DEFAULT 'READY',
 `note_ids_json` text NOT NULL,
 `error_code` varchar(64) NULL,
 `error_message` varchar(255) NULL,
 `hit_count` integer NOT NULL DEFAULT 0,
 `last_refresh_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `fetched_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT `ck_xhs_search_status` CHECK (`status` IN ('READY', 'FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;

CREATE TABLE `xhs_recipe_note_cache` (
 `note_id` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
 `title` varchar(255) NOT NULL,
 `author_name` varchar(100) NOT NULL DEFAULT '',
 `likes_count` integer NOT NULL DEFAULT 0,
 `note_type` varchar(20) NOT NULL DEFAULT 'normal',
 `cover_media_key` varchar(255) NULL,
 `source_url` varchar(500) NOT NULL,
 `xsec_token` varchar(512) NULL,
 `detail_status` varchar(20) NOT NULL DEFAULT 'SUMMARY_ONLY',
 `content` mediumtext NULL,
 `tags_json` text NULL,
 `images_json` text NULL,
 `detail_fetched_at` datetime(6) NULL,
 `created_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 `updated_at` datetime(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 CONSTRAINT `ck_xhs_note_detail_status` CHECK (`detail_status` IN ('SUMMARY_ONLY', 'FULL')),
 CONSTRAINT `ck_xhs_note_likes` CHECK (`likes_count` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin;
