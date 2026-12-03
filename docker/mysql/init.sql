-- 创建数据库
CREATE DATABASE IF NOT EXISTS `tpcoworkhub` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE `tpcoworkhub`;

-- 建表脚本
CREATE TABLE IF NOT EXISTS `users` (
  `id` VARCHAR(64),
  `username` VARCHAR(128) NOT NULL,
  `password_hash` VARCHAR(256) NOT NULL,
  `role` VARCHAR(128) NOT NULL DEFAULT 'user',
  `created_at` BIGINT NOT NULL,
  `updated_at` BIGINT NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_users_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX `idx_users_role` ON `users` (`role`);

CREATE TABLE IF NOT EXISTS `skills` (
  `id` VARCHAR(64),
  `owner_user_id` VARCHAR(128),
  `slug` VARCHAR(128),
  `skill_name` VARCHAR(128),
  `display_name` VARCHAR(128),
  `summary` VARCHAR(512),
  `latest_version_id` VARCHAR(64),
  `visibility` VARCHAR(128) NOT NULL DEFAULT 'private',
  `name` VARCHAR(128) NOT NULL,
  `description` VARCHAR(512),
  `content` VARCHAR(128),
  `mcp_config` VARCHAR(128),
  `protocol_type` VARCHAR(128) DEFAULT 'mcp',
  `version` VARCHAR(128),
  `author` VARCHAR(128),
  `tags` VARCHAR(128),
  `is_favorite` BIGINT DEFAULT 0,
  `source_url` VARCHAR(128),
  `source_id` VARCHAR(128),
  `source_label` VARCHAR(128),
  `source_branch` VARCHAR(128),
  `source_directory` VARCHAR(128),
  `canonical_skill_path` VARCHAR(128),
  `local_repo_path` VARCHAR(128),
  `directory_fingerprint` VARCHAR(128),
  `icon_url` VARCHAR(128),
  `icon_emoji` VARCHAR(128),
  `icon_background` VARCHAR(128),
  `category` VARCHAR(128) DEFAULT 'general',
  `is_builtin` BIGINT DEFAULT 0,
  `registry_slug` VARCHAR(128),
  `content_url` VARCHAR(128),
  `installed_content_hash` VARCHAR(128),
  `installed_version` VARCHAR(128),
  `installed_at` BIGINT,
  `updated_from_store_at` BIGINT,
  `prerequisites` VARCHAR(128),
  `compatibility` VARCHAR(128),
  `original_tags` VARCHAR(128),
  `safety_level` VARCHAR(128),
  `safety_score` BIGINT,
  `safety_report` VARCHAR(128),
  `safety_scanned_at` BIGINT,
  `current_version` BIGINT DEFAULT 0,
  `version_tracking_enabled` BIGINT DEFAULT 0,
  `created_at` BIGINT NOT NULL,
  `updated_at` BIGINT NOT NULL,
  `approval_status` VARCHAR(128),
  `rejection_reason` VARCHAR(512),
  `star_count` BIGINT DEFAULT 0,
  `download_count` BIGINT DEFAULT 0,
  `view_count` BIGINT DEFAULT 0,
  `trending_score` DOUBLE DEFAULT 0,
  `featured` BIGINT DEFAULT 0,
  `deleted_at` BIGINT,
  PRIMARY KEY (`id`),
  CONSTRAINT `fk_skills_users_owner_user_id` FOREIGN KEY (`owner_user_id`) REFERENCES `users` (`id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `skill_versions` (
  `id` VARCHAR(64),
  `skill_id` VARCHAR(64) NOT NULL,
  `version` VARCHAR(64) NOT NULL,
  `changelog` VARCHAR(512),
  `fingerprint` VARCHAR(64) NOT NULL,
  `readme_path` VARCHAR(255) NOT NULL,
  `created_by` VARCHAR(64) NOT NULL,
  `created_at` BIGINT NOT NULL,
  `deleted_at` BIGINT,
  `safety_level` VARCHAR(16),
  `safety_score` INT,
  `safety_report` MEDIUMTEXT,
  `scanner_version` VARCHAR(32),
  `scanned_at` BIGINT,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_skill_versions_skill_version` (`skill_id`, `version`),
  KEY `idx_skill_versions_skill_created` (`skill_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `skill_version_files` (
  `id` VARCHAR(64),
  `version_id` VARCHAR(64) NOT NULL,
  `path` VARCHAR(512) NOT NULL,
  `size` BIGINT NOT NULL,
  `sha256` VARCHAR(64) NOT NULL,
  `content_type` VARCHAR(128),
  `content` MEDIUMTEXT NOT NULL,
  `created_at` BIGINT NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_skill_version_files_path` (`version_id`, `path`),
  KEY `idx_skill_version_files_version` (`version_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 初始化测试数据
INSERT INTO `users` (`id`, `username`, `password_hash`, `role`, `created_at`, `updated_at`)
VALUES
  ('1', 'admin', '123456', 'admin', UNIX_TIMESTAMP(NOW()) * 1000, UNIX_TIMESTAMP(NOW()) * 1000),
  ('2', 'zzq01', '123456', 'user', UNIX_TIMESTAMP(NOW()) * 1000, UNIX_TIMESTAMP(NOW()) * 1000),
  ('3', 'zzq02', '123456', 'user', UNIX_TIMESTAMP(NOW()) * 1000, UNIX_TIMESTAMP(NOW()) * 1000),
  ('4', 'zzq03', '123456', 'user', UNIX_TIMESTAMP(NOW()) * 1000, UNIX_TIMESTAMP(NOW()) * 1000)
ON DUPLICATE KEY UPDATE `password_hash` = VALUES(`password_hash`), `role` = VALUES(`role`);
