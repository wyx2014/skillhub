package com.tpcoworkhub.config;

import com.tpcoworkhub.common.SkillFrontmatter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class DatabaseMigration implements CommandLineRunner {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    public void run(String... args) {
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `model_fallback` (" +
                "`id` TINYINT PRIMARY KEY,`revision` VARCHAR(36) NOT NULL,`enabled` BOOLEAN NOT NULL," +
                "`provider_name` VARCHAR(120) NOT NULL,`base_url` VARCHAR(2048) NOT NULL," +
                "`encrypted_key` TEXT NOT NULL,`models_json` TEXT NOT NULL,`default_model` VARCHAR(256) NOT NULL" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.update("INSERT IGNORE INTO model_fallback VALUES (1, 'initial', false, '', '', '', '[]', '')");
        ensureColumn("skills", "slug", "VARCHAR(128)");
        ensureColumn("skills", "skill_name", "VARCHAR(128)");
        ensureColumn("skills", "display_name", "VARCHAR(128)");
        ensureColumn("skills", "summary", "VARCHAR(512)");
        ensureColumn("skills", "latest_version_id", "VARCHAR(64)");
        ensureColumn("skills", "deleted_at", "BIGINT");
        ensureColumn("skills", "rejection_reason", "VARCHAR(512)");
        ensureIndex("skills", "idx_skills_public_downloads",
                "`visibility`, `approval_status`, `deleted_at`, `download_count`, `updated_at`");
        Integer descriptionLength = jdbcTemplate.queryForObject(
                "SELECT CHARACTER_MAXIMUM_LENGTH FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skills' AND COLUMN_NAME = 'description'",
                Integer.class);
        if (descriptionLength != null && descriptionLength < 512) {
            jdbcTemplate.execute("ALTER TABLE `skills` MODIFY COLUMN `description` VARCHAR(512)");
        }
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `skill_versions` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`skill_id` VARCHAR(64) NOT NULL," +
                "`version` VARCHAR(64) NOT NULL," +
                "`changelog` VARCHAR(512)," +
                "`fingerprint` VARCHAR(64) NOT NULL," +
                "`readme_path` VARCHAR(255) NOT NULL," +
                "`created_by` VARCHAR(64) NOT NULL," +
                "`created_at` BIGINT NOT NULL," +
                "`deleted_at` BIGINT," +
                "UNIQUE KEY `uk_skill_versions_skill_version` (`skill_id`, `version`)," +
                "KEY `idx_skill_versions_skill_created` (`skill_id`, `created_at`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        // 版本级安全扫描结果
        ensureColumn("skill_versions", "safety_level", "VARCHAR(16)");
        ensureColumn("skill_versions", "safety_score", "INT");
        ensureColumn("skill_versions", "safety_report", "MEDIUMTEXT");
        ensureColumn("skill_versions", "scanner_version", "VARCHAR(32)");
        ensureColumn("skill_versions", "scanned_at", "BIGINT");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `skill_version_files` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`version_id` VARCHAR(64) NOT NULL," +
                "`path` VARCHAR(512) NOT NULL," +
                "`size` BIGINT NOT NULL," +
                "`sha256` VARCHAR(64) NOT NULL," +
                "`content_type` VARCHAR(128)," +
                "`content` MEDIUMTEXT NOT NULL," +
                "`created_at` BIGINT NOT NULL," +
                "UNIQUE KEY `uk_skill_version_files_path` (`version_id`, `path`)," +
                "KEY `idx_skill_version_files_version` (`version_id`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        backfillSkillNames();
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `feedback` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`username` VARCHAR(128)," +
                "`user_id` VARCHAR(64),`feedback_type` VARCHAR(16) NOT NULL DEFAULT 'issue'," +
                "`status` VARCHAR(16) NOT NULL DEFAULT 'new'," +
                "`content` VARCHAR(4000) NOT NULL,`solution` VARCHAR(2000),`contact` VARCHAR(250)," +
                "`images_json` LONGTEXT,`log_archive` MEDIUMTEXT," +
                "`include_logs` BIGINT DEFAULT 0," +
                "`app_version` VARCHAR(64)," +
                "`platform` VARCHAR(64)," +
                "`device_id` VARCHAR(128)," +
                "`arch` VARCHAR(32)," +
                "`os_version` VARCHAR(128)," +
                "`client_ip` VARCHAR(64)," +
                "`user_agent` VARCHAR(512)," +
                "`log_status` VARCHAR(32)," +
                "`log_error` VARCHAR(512)," +
                "`log_size_bytes` BIGINT," +
                "`has_session_log` TINYINT(1) NOT NULL DEFAULT 0," +
                "`error_count` INT NOT NULL DEFAULT 0," +
                "`warn_count` INT NOT NULL DEFAULT 0," +
                "`image_count` INT NOT NULL DEFAULT 0," +
                "`diagnostics_summary_json` LONGTEXT," +
                "`server_context_json` TEXT," +
                "`created_at` BIGINT NOT NULL," +
                "KEY `idx_feedback_created_at` (`created_at`)," +
                "KEY `idx_feedback_type_status_created` (`feedback_type`, `status`, `created_at`)," +
                "KEY `idx_feedback_user_id` (`user_id`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        ensureColumn("feedback", "user_id", "VARCHAR(64)");
        ensureColumn("feedback", "feedback_type", "VARCHAR(16) NOT NULL DEFAULT 'issue'");
        ensureColumn("feedback", "status", "VARCHAR(16) NOT NULL DEFAULT 'new'");
        ensureColumn("feedback", "solution", "VARCHAR(2000)");
        ensureColumn("feedback", "contact", "VARCHAR(250)");
        ensureColumn("feedback", "log_archive", "MEDIUMTEXT");
        ensureColumn("feedback", "app_version", "VARCHAR(64)");
        ensureColumn("feedback", "platform", "VARCHAR(64)");
        ensureColumn("feedback", "device_id", "VARCHAR(128)");
        ensureColumn("feedback", "arch", "VARCHAR(32)");
        ensureColumn("feedback", "os_version", "VARCHAR(128)");
        ensureColumn("feedback", "client_ip", "VARCHAR(64)");
        ensureColumn("feedback", "user_agent", "VARCHAR(512)");
        ensureColumn("feedback", "log_status", "VARCHAR(32)");
        ensureColumn("feedback", "log_error", "VARCHAR(512)");
        ensureColumn("feedback", "log_size_bytes", "BIGINT");
        ensureColumn("feedback", "has_session_log", "TINYINT(1) NOT NULL DEFAULT 0");
        ensureColumn("feedback", "error_count", "INT NOT NULL DEFAULT 0");
        ensureColumn("feedback", "warn_count", "INT NOT NULL DEFAULT 0");
        ensureColumn("feedback", "image_count", "INT NOT NULL DEFAULT 0");
        ensureColumn("feedback", "diagnostics_summary_json", "LONGTEXT");
        ensureColumn("feedback", "server_context_json", "TEXT");
        ensureIndex("feedback", "idx_feedback_type_status_created", "`feedback_type`, `status`, `created_at`");
        ensureIndex("feedback", "idx_feedback_user_id", "`user_id`");
        Integer feedbackLength = jdbcTemplate.queryForObject(
                "SELECT CHARACTER_MAXIMUM_LENGTH FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'feedback' AND COLUMN_NAME = 'content'",
                Integer.class);
        if (feedbackLength != null && feedbackLength < 4000) {
            jdbcTemplate.execute("ALTER TABLE `feedback` MODIFY COLUMN `content` VARCHAR(4000) NOT NULL");
        }
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `feedback_attachments` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`feedback_id` VARCHAR(64) NOT NULL," +
                "`kind` VARCHAR(32) NOT NULL," +
                "`filename` VARCHAR(255) NOT NULL," +
                "`content_type` VARCHAR(128) NOT NULL," +
                "`byte_size` BIGINT NOT NULL," +
                "`sha256` VARCHAR(64) NOT NULL," +
                "`storage_path` VARCHAR(512) NOT NULL," +
                "`created_at` BIGINT NOT NULL," +
                "KEY `idx_feedback_attachments_feedback_id` (`feedback_id`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `cowork_client_sessions` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`user_id` VARCHAR(64) NOT NULL," +
                "`username` VARCHAR(128) NOT NULL," +
                "`device_id` VARCHAR(128) NOT NULL," +
                "`source` VARCHAR(24) NOT NULL," +
                "`status` VARCHAR(16) NOT NULL," +
                "`app_version` VARCHAR(64)," +
                "`platform` VARCHAR(32)," +
                "`arch` VARCHAR(32)," +
                "`client_ip` VARCHAR(64)," +
                "`user_agent` VARCHAR(255)," +
                "`online_since` BIGINT NOT NULL," +
                "`last_seen_at` BIGINT NOT NULL," +
                "`offline_at` BIGINT," +
                "`created_at` BIGINT NOT NULL," +
                "`updated_at` BIGINT NOT NULL," +
                "UNIQUE KEY `uk_cowork_sessions_user_device` (`user_id`, `device_id`)," +
                "KEY `idx_cowork_sessions_last_seen` (`last_seen_at`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `cowork_daily_active_users` (" +
                "`stat_date` CHAR(10) NOT NULL," +
                "`user_id` VARCHAR(64) NOT NULL," +
                "`username` VARCHAR(128) NOT NULL," +
                "`source` VARCHAR(24) NOT NULL," +
                "`app_version` VARCHAR(64)," +
                "`platform` VARCHAR(32)," +
                "`arch` VARCHAR(32)," +
                "`client_ip` VARCHAR(64)," +
                "`device_ids_json` TEXT," +
                "`device_count` INT NOT NULL DEFAULT 1," +
                "`first_seen_at` BIGINT NOT NULL," +
                "`last_seen_at` BIGINT NOT NULL," +
                "`heartbeat_count` INT NOT NULL DEFAULT 1," +
                "`updated_at` BIGINT NOT NULL," +
                "PRIMARY KEY (`stat_date`, `user_id`)," +
                "KEY `idx_daily_active_user_date` (`user_id`, `stat_date`)," +
                "KEY `idx_daily_active_date_last` (`stat_date`, `last_seen_at`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `cowork_daily_online_stats` (" +
                "`stat_date` CHAR(10) NOT NULL," +
                "`dau_users` INT NOT NULL DEFAULT 0," +
                "`active_devices` INT NOT NULL DEFAULT 0," +
                "`peak_online_users` INT NOT NULL DEFAULT 0," +
                "`peak_online_at` BIGINT NULL," +
                "`peak_online_devices` INT NOT NULL DEFAULT 0," +
                "`peak_devices_at` BIGINT NULL," +
                "`platform_dist_json` TEXT," +
                "`version_dist_json` TEXT," +
                "`reconciled_at` BIGINT NULL," +
                "`updated_at` BIGINT NOT NULL," +
                "PRIMARY KEY (`stat_date`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `skill_auth_policy` (" +
                "`id` BIGINT PRIMARY KEY," +
                "`policy_json` MEDIUMTEXT NOT NULL," +
                "`revision` VARCHAR(64) NOT NULL," +
                "`updated_by` VARCHAR(64) NULL," +
                "`updated_at` BIGINT NOT NULL" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        ensureColumn("users", "display_name", "VARCHAR(128) NULL");
        ensureColumn("users", "department", "VARCHAR(128) NULL");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `mcp_settings` (" +
                "`id` BIGINT PRIMARY KEY," +
                "`revision` VARCHAR(64) NOT NULL," +
                "`updated_by` VARCHAR(64) NULL," +
                "`updated_at` BIGINT NOT NULL" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.update("INSERT IGNORE INTO `mcp_settings` (`id`, `revision`, `updated_by`, `updated_at`) VALUES (1, '0', 'system', 0)");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `mcp_servers` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`name` VARCHAR(32) NOT NULL," +
                "`display_name` VARCHAR(128) NOT NULL," +
                "`description` TEXT NULL," +
                "`protocol_type` VARCHAR(32) NOT NULL DEFAULT 'streamableHttp'," +
                "`endpoint` VARCHAR(512) NOT NULL," +
                "`auth_mode` VARCHAR(32) NOT NULL DEFAULT 'none'," +
                "`encrypted_headers` TEXT NULL," +
                "`encrypted_query` TEXT NULL," +
                "`header_keys_json` TEXT NULL," +
                "`query_keys_json` TEXT NULL," +
                "`hub_token_bindings_json` TEXT NULL," +
                "`timeout_seconds` INT NOT NULL DEFAULT 60," +
                "`enabled` TINYINT(1) NOT NULL DEFAULT 1," +
                "`created_by` VARCHAR(64) NULL," +
                "`created_at` BIGINT NOT NULL," +
                "`updated_at` BIGINT NOT NULL," +
                "UNIQUE KEY `uk_mcp_servers_name` (`name`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `mcp_roles` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`name` VARCHAR(64) NOT NULL," +
                "`display_name` VARCHAR(128) NOT NULL," +
                "`description` TEXT NULL," +
                "`enabled` TINYINT(1) NOT NULL DEFAULT 1," +
                "`created_at` BIGINT NOT NULL," +
                "`updated_at` BIGINT NOT NULL," +
                "UNIQUE KEY `uk_mcp_roles_name` (`name`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `mcp_role_servers` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`role_id` VARCHAR(64) NOT NULL," +
                "`server_id` VARCHAR(64) NOT NULL," +
                "UNIQUE KEY `uk_mcp_role_server` (`role_id`, `server_id`)," +
                "KEY `idx_mcp_role_servers_server` (`server_id`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `mcp_role_users` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`role_id` VARCHAR(64) NOT NULL," +
                "`username` VARCHAR(128) NOT NULL," +
                "`created_at` BIGINT NOT NULL," +
                "UNIQUE KEY `uk_mcp_role_user` (`role_id`, `username`)," +
                "KEY `idx_mcp_role_users_username` (`username`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `client_releases` (" +
                "`id` VARCHAR(64) PRIMARY KEY," +
                "`platform` VARCHAR(16) NOT NULL," +
                "`arch` VARCHAR(16) NOT NULL DEFAULT 'x64'," +
                "`version` VARCHAR(64) NOT NULL," +
                "`release_notes` TEXT," +
                "`file_name` VARCHAR(255) NOT NULL," +
                "`storage_path` VARCHAR(512) NOT NULL," +
                "`file_size` BIGINT NOT NULL," +
                "`sha256` CHAR(64) NOT NULL," +
                "`status` VARCHAR(16) NOT NULL," +
                "`published_at` BIGINT," +
                "`created_by` VARCHAR(64)," +
                "`created_at` BIGINT NOT NULL," +
                "`updated_at` BIGINT NOT NULL," +
                "UNIQUE KEY `uk_client_releases_target_version` (`platform`, `arch`, `version`)," +
                "KEY `idx_client_releases_target_status` (`platform`, `arch`, `status`)," +
                "KEY `idx_client_releases_target_created` (`platform`, `arch`, `created_at`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `client_release_gray_users` (" +
                "`release_id` VARCHAR(64) NOT NULL," +
                "`user_id` VARCHAR(64) NOT NULL," +
                "`created_at` BIGINT NOT NULL," +
                "PRIMARY KEY (`release_id`, `user_id`)," +
                "KEY `idx_client_release_gray_user_id` (`user_id`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `web_search_settings` (" +
                "`id` TINYINT PRIMARY KEY," +
                "`enabled` INT NOT NULL DEFAULT 0," +
                "`primary_provider` VARCHAR(32) NOT NULL DEFAULT 'bocha'," +
                "`bocha_base_url` VARCHAR(2048) NOT NULL DEFAULT 'https://api.bocha.cn/v1/web-search'," +
                "`bocha_api_key_encrypted` TEXT NULL," +
                "`qianfan_base_url` VARCHAR(2048) NOT NULL DEFAULT 'https://qianfan.baidubce.com/v2/ai_search/web_search'," +
                "`qianfan_api_key_encrypted` TEXT NULL," +
                "`revision` INT NOT NULL DEFAULT 0," +
                "`updated_at` VARCHAR(64) NULL," +
                "`updated_by` VARCHAR(128) NULL" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        jdbcTemplate.update("INSERT IGNORE INTO `web_search_settings` " +
                "(`id`, `enabled`, `primary_provider`, `bocha_base_url`, `bocha_api_key_encrypted`, " +
                "`qianfan_base_url`, `qianfan_api_key_encrypted`, `revision`, `updated_at`, `updated_by`) " +
                "VALUES (1, 0, 'bocha', 'https://api.bocha.cn/v1/web-search', NULL, " +
                "'https://qianfan.baidubce.com/v2/ai_search/web_search', NULL, 0, NULL, NULL)");
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS `server_diagnostic_events` (" +
                "`id` BIGINT AUTO_INCREMENT PRIMARY KEY," +
                "`created_at` BIGINT NOT NULL," +
                "`request_id` VARCHAR(64) NOT NULL," +
                "`level` VARCHAR(8) NOT NULL," +
                "`category` VARCHAR(32) NOT NULL," +
                "`http_method` VARCHAR(8)," +
                "`path` VARCHAR(160)," +
                "`http_status` INT," +
                "`duration_ms` INT," +
                "`user_id` VARCHAR(64)," +
                "`device_id` VARCHAR(128)," +
                "`error_code` VARCHAR(64)," +
                "`summary` VARCHAR(512)," +
                "KEY `idx_sde_user_created` (`user_id`, `created_at`)," +
                "KEY `idx_sde_request_id` (`request_id`)," +
                "KEY `idx_sde_created_at` (`created_at`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
    }

    private void ensureColumn(String table, String column, String definition) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?",
                Integer.class,
                table,
                column
        );
        if (count == null || count == 0) {
            jdbcTemplate.execute("ALTER TABLE `" + table + "` ADD COLUMN `" + column + "` " + definition);
        }
    }

    private void ensureIndex(String table, String indexName, String columnsSql) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?",
                Integer.class,
                table,
                indexName
        );
        if (count == null || count == 0) {
            jdbcTemplate.execute("ALTER TABLE `" + table + "` ADD INDEX `" + indexName + "` (" + columnsSql + ")");
        }
    }

    /** Idempotently populates skills.skill_name from the latest version's SKILL.md frontmatter name, falling back to slug. */
    private void backfillSkillNames() {
        List<Map<String, Object>> missing = jdbcTemplate.queryForList(
                "SELECT `id`, `slug`, `latest_version_id` FROM `skills` WHERE `skill_name` IS NULL OR TRIM(`skill_name`) = ''");
        for (Map<String, Object> row : missing) {
            String id = asTrimmedString(row.get("id"));
            if (id == null) {
                continue;
            }
            String slug = asTrimmedString(row.get("slug"));
            String latestVersionId = asTrimmedString(row.get("latest_version_id"));
            String readmeContent = loadVersionReadmeContent(latestVersionId);
            String resolved = SkillFrontmatter.resolveSkillName(readmeContent, slug);
            if (resolved != null) {
                jdbcTemplate.update(
                        "UPDATE `skills` SET `skill_name` = ? WHERE `id` = ? AND (`skill_name` IS NULL OR TRIM(`skill_name`) = '')",
                        resolved, id);
            }
        }
    }

    private String loadVersionReadmeContent(String versionId) {
        if (versionId == null) {
            return null;
        }
        List<Map<String, Object>> versions = jdbcTemplate.queryForList(
                "SELECT `readme_path` FROM `skill_versions` WHERE `id` = ? LIMIT 1", versionId);
        String readmePath = versions.isEmpty() ? null : asTrimmedString(versions.get(0).get("readme_path"));
        if (readmePath != null) {
            List<Map<String, Object>> exact = jdbcTemplate.queryForList(
                    "SELECT `content` FROM `skill_version_files` WHERE `version_id` = ? AND `path` = ? LIMIT 1",
                    versionId, readmePath);
            if (!exact.isEmpty()) {
                return asRawString(exact.get(0).get("content"));
            }
        }
        List<Map<String, Object>> fallback = jdbcTemplate.queryForList(
                "SELECT `content` FROM `skill_version_files` WHERE `version_id` = ? AND LOWER(`path`) IN ('skill.md', 'skills.md') LIMIT 1",
                versionId);
        return fallback.isEmpty() ? null : asRawString(fallback.get(0).get("content"));
    }

    private static String asTrimmedString(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static String asRawString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
