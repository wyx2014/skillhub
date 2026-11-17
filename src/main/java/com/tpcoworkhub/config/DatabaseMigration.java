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
                "`content` VARCHAR(300) NOT NULL," +
                "`images_json` LONGTEXT," +
                "`include_logs` BIGINT DEFAULT 0," +
                "`app_version` VARCHAR(64)," +
                "`platform` VARCHAR(64)," +
                "`created_at` BIGINT NOT NULL," +
                "KEY `idx_feedback_created_at` (`created_at`)" +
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
