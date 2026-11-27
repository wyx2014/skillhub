package com.tpcoworkhub.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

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
        ensureColumn("skills", "display_name", "VARCHAR(128)");
        ensureColumn("skills", "summary", "VARCHAR(512)");
        ensureColumn("skills", "latest_version_id", "VARCHAR(64)");
        ensureColumn("skills", "deleted_at", "BIGINT");
        ensureColumn("skills", "rejection_reason", "VARCHAR(512)");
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
                "`created_at` BIGINT NOT NULL," +
                "KEY `idx_feedback_created_at` (`created_at`)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        ensureColumn("feedback", "user_id", "VARCHAR(64)");
        ensureColumn("feedback", "feedback_type", "VARCHAR(16) NOT NULL DEFAULT 'issue'");
        ensureColumn("feedback", "status", "VARCHAR(16) NOT NULL DEFAULT 'new'");
        ensureColumn("feedback", "solution", "VARCHAR(2000)");
        ensureColumn("feedback", "contact", "VARCHAR(250)");
        ensureColumn("feedback", "log_archive", "MEDIUMTEXT");
        Integer feedbackLength = jdbcTemplate.queryForObject(
                "SELECT CHARACTER_MAXIMUM_LENGTH FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'feedback' AND COLUMN_NAME = 'content'",
                Integer.class);
        if (feedbackLength != null && feedbackLength < 4000) {
            jdbcTemplate.execute("ALTER TABLE `feedback` MODIFY COLUMN `content` VARCHAR(4000) NOT NULL");
        }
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
}
