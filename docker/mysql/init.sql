-- 创建数据库
CREATE DATABASE IF NOT EXISTS `tpcoworkhub` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE `tpcoworkhub`;

-- 建表脚本
CREATE TABLE IF NOT EXISTS `users` (
  `id` VARCHAR(64),
  `username` VARCHAR(128) NOT NULL,
  `password_hash` VARCHAR(256) NOT NULL,
  `role` VARCHAR(128) NOT NULL DEFAULT 'user',
  `display_name` VARCHAR(128) NULL,
  `department` VARCHAR(128) NULL,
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
  KEY `idx_skills_public_downloads` (`visibility`, `approval_status`, `deleted_at`, `download_count`, `updated_at`),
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

CREATE TABLE IF NOT EXISTS `feedback` (
  `id` VARCHAR(64),
  `username` VARCHAR(128),
  `user_id` VARCHAR(64),
  `feedback_type` VARCHAR(16) NOT NULL DEFAULT 'issue',
  `status` VARCHAR(16) NOT NULL DEFAULT 'new',
  `content` VARCHAR(4000) NOT NULL,
  `solution` VARCHAR(2000),
  `contact` VARCHAR(250),
  `images_json` LONGTEXT,
  `log_archive` MEDIUMTEXT,
  `include_logs` BIGINT DEFAULT 0,
  `app_version` VARCHAR(64),
  `platform` VARCHAR(64),
  `device_id` VARCHAR(128),
  `arch` VARCHAR(32),
  `os_version` VARCHAR(128),
  `client_ip` VARCHAR(64),
  `user_agent` VARCHAR(512),
  `log_status` VARCHAR(32),
  `log_error` VARCHAR(512),
  `log_size_bytes` BIGINT,
  `has_session_log` TINYINT(1) NOT NULL DEFAULT 0,
  `error_count` INT NOT NULL DEFAULT 0,
  `warn_count` INT NOT NULL DEFAULT 0,
  `image_count` INT NOT NULL DEFAULT 0,
  `diagnostics_summary_json` LONGTEXT,
  `server_context_json` TEXT,
  `created_at` BIGINT NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_feedback_created_at` (`created_at`),
  KEY `idx_feedback_type_status_created` (`feedback_type`, `status`, `created_at`),
  KEY `idx_feedback_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `feedback_attachments` (
  `id` VARCHAR(64),
  `feedback_id` VARCHAR(64) NOT NULL,
  `kind` VARCHAR(32) NOT NULL,
  `filename` VARCHAR(255) NOT NULL,
  `content_type` VARCHAR(128) NOT NULL,
  `byte_size` BIGINT NOT NULL,
  `sha256` VARCHAR(64) NOT NULL,
  `storage_path` VARCHAR(512) NOT NULL,
  `created_at` BIGINT NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_feedback_attachments_feedback_id` (`feedback_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `cowork_client_sessions` (
  `id` VARCHAR(64),
  `user_id` VARCHAR(64) NOT NULL,
  `username` VARCHAR(128) NOT NULL,
  `device_id` VARCHAR(128) NOT NULL,
  `source` VARCHAR(24) NOT NULL,
  `status` VARCHAR(16) NOT NULL,
  `app_version` VARCHAR(64),
  `platform` VARCHAR(32),
  `arch` VARCHAR(32),
  `client_ip` VARCHAR(64),
  `user_agent` VARCHAR(255),
  `online_since` BIGINT NOT NULL,
  `last_seen_at` BIGINT NOT NULL,
  `offline_at` BIGINT,
  `created_at` BIGINT NOT NULL,
  `updated_at` BIGINT NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cowork_sessions_user_device` (`user_id`, `device_id`),
  KEY `idx_cowork_sessions_last_seen` (`last_seen_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `cowork_daily_active_users` (
  `stat_date` CHAR(10) NOT NULL,
  `user_id` VARCHAR(64) NOT NULL,
  `username` VARCHAR(128) NOT NULL,
  `source` VARCHAR(24) NOT NULL,
  `app_version` VARCHAR(64),
  `platform` VARCHAR(32),
  `arch` VARCHAR(32),
  `client_ip` VARCHAR(64),
  `device_ids_json` TEXT,
  `device_count` INT NOT NULL DEFAULT 1,
  `first_seen_at` BIGINT NOT NULL,
  `last_seen_at` BIGINT NOT NULL,
  `heartbeat_count` INT NOT NULL DEFAULT 1,
  `updated_at` BIGINT NOT NULL,
  PRIMARY KEY (`stat_date`, `user_id`),
  KEY `idx_daily_active_user_date` (`user_id`, `stat_date`),
  KEY `idx_daily_active_date_last` (`stat_date`, `last_seen_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `cowork_daily_online_stats` (
  `stat_date` CHAR(10) NOT NULL,
  `dau_users` INT NOT NULL DEFAULT 0,
  `active_devices` INT NOT NULL DEFAULT 0,
  `peak_online_users` INT NOT NULL DEFAULT 0,
  `peak_online_at` BIGINT NULL,
  `peak_online_devices` INT NOT NULL DEFAULT 0,
  `peak_devices_at` BIGINT NULL,
  `platform_dist_json` TEXT,
  `version_dist_json` TEXT,
  `reconciled_at` BIGINT NULL,
  `updated_at` BIGINT NOT NULL,
  PRIMARY KEY (`stat_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `skill_auth_policy` (
  `id` BIGINT PRIMARY KEY,
  `policy_json` MEDIUMTEXT NOT NULL,
  `revision` VARCHAR(64) NOT NULL,
  `updated_by` VARCHAR(64) NULL,
  `updated_at` BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mcp_settings` (
  `id` BIGINT PRIMARY KEY,
  `revision` VARCHAR(64) NOT NULL,
  `updated_by` VARCHAR(64) NULL,
  `updated_at` BIGINT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mcp_servers` (
  `id` VARCHAR(64) PRIMARY KEY,
  `name` VARCHAR(32) NOT NULL,
  `display_name` VARCHAR(128) NOT NULL,
  `description` TEXT NULL,
  `protocol_type` VARCHAR(32) NOT NULL DEFAULT 'streamableHttp',
  `endpoint` VARCHAR(512) NOT NULL,
  `auth_mode` VARCHAR(32) NOT NULL DEFAULT 'none',
  `encrypted_headers` TEXT NULL,
  `encrypted_query` TEXT NULL,
  `header_keys_json` TEXT NULL,
  `query_keys_json` TEXT NULL,
  `hub_token_bindings_json` TEXT NULL,
  `timeout_seconds` INT NOT NULL DEFAULT 60,
  `enabled` TINYINT(1) NOT NULL DEFAULT 1,
  `created_by` VARCHAR(64) NULL,
  `created_at` BIGINT NOT NULL,
  `updated_at` BIGINT NOT NULL,
  UNIQUE KEY `uk_mcp_servers_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mcp_roles` (
  `id` VARCHAR(64) PRIMARY KEY,
  `name` VARCHAR(64) NOT NULL,
  `display_name` VARCHAR(128) NOT NULL,
  `description` TEXT NULL,
  `enabled` TINYINT(1) NOT NULL DEFAULT 1,
  `created_at` BIGINT NOT NULL,
  `updated_at` BIGINT NOT NULL,
  UNIQUE KEY `uk_mcp_roles_name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mcp_role_servers` (
  `id` VARCHAR(64) PRIMARY KEY,
  `role_id` VARCHAR(64) NOT NULL,
  `server_id` VARCHAR(64) NOT NULL,
  UNIQUE KEY `uk_mcp_role_server` (`role_id`, `server_id`),
  KEY `idx_mcp_role_servers_server` (`server_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `mcp_role_users` (
  `id` VARCHAR(64) PRIMARY KEY,
  `role_id` VARCHAR(64) NOT NULL,
  `username` VARCHAR(128) NOT NULL,
  `created_at` BIGINT NOT NULL,
  UNIQUE KEY `uk_mcp_role_user` (`role_id`, `username`),
  KEY `idx_mcp_role_users_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `client_releases` (
  `id` VARCHAR(64) PRIMARY KEY,
  `platform` VARCHAR(16) NOT NULL,
  `arch` VARCHAR(16) NOT NULL DEFAULT 'x64',
  `version` VARCHAR(64) NOT NULL,
  `release_notes` TEXT,
  `file_name` VARCHAR(255) NOT NULL,
  `storage_path` VARCHAR(512) NOT NULL,
  `file_size` BIGINT NOT NULL,
  `sha256` CHAR(64) NOT NULL,
  `status` VARCHAR(16) NOT NULL,
  `published_at` BIGINT,
  `created_by` VARCHAR(64),
  `created_at` BIGINT NOT NULL,
  `updated_at` BIGINT NOT NULL,
  UNIQUE KEY `uk_client_releases_target_version` (`platform`, `arch`, `version`),
  KEY `idx_client_releases_target_status` (`platform`, `arch`, `status`),
  KEY `idx_client_releases_target_created` (`platform`, `arch`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `client_release_gray_users` (
  `release_id` VARCHAR(64) NOT NULL,
  `user_id` VARCHAR(64) NOT NULL,
  `created_at` BIGINT NOT NULL,
  PRIMARY KEY (`release_id`, `user_id`),
  KEY `idx_client_release_gray_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `web_search_settings` (
  `id` TINYINT PRIMARY KEY,
  `enabled` INT NOT NULL DEFAULT 0,
  `primary_provider` VARCHAR(32) NOT NULL DEFAULT 'bocha',
  `bocha_base_url` VARCHAR(2048) NOT NULL DEFAULT 'https://api.bocha.cn/v1/web-search',
  `bocha_api_key_encrypted` TEXT NULL,
  `qianfan_base_url` VARCHAR(2048) NOT NULL DEFAULT 'https://qianfan.baidubce.com/v2/ai_search/web_search',
  `qianfan_api_key_encrypted` TEXT NULL,
  `revision` INT NOT NULL DEFAULT 0,
  `updated_at` VARCHAR(64) NULL,
  `updated_by` VARCHAR(128) NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT IGNORE INTO `web_search_settings`
  (`id`, `enabled`, `primary_provider`, `bocha_base_url`, `bocha_api_key_encrypted`,
   `qianfan_base_url`, `qianfan_api_key_encrypted`, `revision`, `updated_at`, `updated_by`)
VALUES
  (1, 0, 'bocha', 'https://api.bocha.cn/v1/web-search', NULL,
   'https://qianfan.baidubce.com/v2/ai_search/web_search', NULL, 0, NULL, NULL);

CREATE TABLE IF NOT EXISTS `server_diagnostic_events` (
  `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
  `created_at` BIGINT NOT NULL,
  `request_id` VARCHAR(64) NOT NULL,
  `level` VARCHAR(8) NOT NULL,
  `category` VARCHAR(32) NOT NULL,
  `http_method` VARCHAR(8),
  `path` VARCHAR(160),
  `http_status` INT,
  `duration_ms` INT,
  `user_id` VARCHAR(64),
  `device_id` VARCHAR(128),
  `error_code` VARCHAR(64),
  `summary` VARCHAR(512),
  KEY `idx_sde_user_created` (`user_id`, `created_at`),
  KEY `idx_sde_request_id` (`request_id`),
  KEY `idx_sde_created_at` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 初始化测试数据
INSERT INTO `users` (`id`, `username`, `password_hash`, `role`, `created_at`, `updated_at`)
VALUES ('1', 'admin', '123456', 'admin', UNIX_TIMESTAMP(NOW()) * 1000, UNIX_TIMESTAMP(NOW()) * 1000)
ON DUPLICATE KEY UPDATE `password_hash` = VALUES(`password_hash`);
