package com.tpcoworkhub.config;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DatabaseMigrationTest {

    @Test
    void ensuresSkillNameColumnAndBackfillsFromFrontmatterOrSlug() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DatabaseMigration migration = new DatabaseMigration();
        ReflectionTestUtils.setField(migration, "jdbcTemplate", jdbc);

        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), any(), any()))
                .thenReturn(1);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("skills"), eq("skill_name")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("feedback"), eq("diagnostics_summary_json")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("skill_versions"), eq("auth_manifest_json")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("skill_versions"), eq("auth_grant_status")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("skill_versions"), eq("auth_approved_by")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("skill_versions"), eq("auth_approved_at")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("users"), eq("display_name")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.COLUMNS"), eq(Integer.class), eq("users"), eq("department")))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("INFORMATION_SCHEMA.STATISTICS"), eq(Integer.class), any(), any()))
                .thenReturn(0);
        when(jdbc.queryForObject(contains("CHARACTER_MAXIMUM_LENGTH"), eq(Integer.class)))
                .thenReturn(512, 4000);

        Map<String, Object> withFrontmatter = new HashMap<>();
        withFrontmatter.put("id", "skill-1");
        withFrontmatter.put("slug", "self-improving-agent");
        withFrontmatter.put("latest_version_id", "ver-1");

        Map<String, Object> withoutFrontmatter = new HashMap<>();
        withoutFrontmatter.put("id", "skill-2");
        withoutFrontmatter.put("slug", "legacy-skill");
        withoutFrontmatter.put("latest_version_id", "ver-2");

        when(jdbc.queryForList(contains("FROM `skills` WHERE `skill_name` IS NULL")))
                .thenReturn(Arrays.asList(withFrontmatter, withoutFrontmatter));
        when(jdbc.queryForList(contains("FROM `skill_versions`"), eq("ver-1")))
                .thenReturn(Collections.singletonList(Collections.<String, Object>singletonMap("readme_path", "SKILL.md")));
        when(jdbc.queryForList(contains("FROM `skill_version_files` WHERE `version_id` = ? AND `path` = ?"), eq("ver-1"), eq("SKILL.md")))
                .thenReturn(Collections.singletonList(Collections.<String, Object>singletonMap(
                        "content", "---\nname: \"self-improvement\"\n---\n# Guide")));

        when(jdbc.queryForList(contains("FROM `skill_versions`"), eq("ver-2")))
                .thenReturn(Collections.<Map<String, Object>>emptyList());
        when(jdbc.queryForList(contains("LOWER(`path`) IN ('skill.md', 'skills.md')"), eq("ver-2")))
                .thenReturn(Collections.singletonList(Collections.<String, Object>singletonMap(
                        "content", "# No frontmatter")));

        migration.run();

        verify(jdbc).execute("ALTER TABLE `skills` ADD COLUMN `skill_name` VARCHAR(128)");
        verify(jdbc).execute("ALTER TABLE `skill_versions` ADD COLUMN `auth_manifest_json` TEXT NULL");
        verify(jdbc).execute("ALTER TABLE `skill_versions` ADD COLUMN `auth_grant_status` VARCHAR(16) NOT NULL DEFAULT 'none'");
        verify(jdbc).execute("ALTER TABLE `skill_versions` ADD COLUMN `auth_approved_by` VARCHAR(64) NULL");
        verify(jdbc).execute("ALTER TABLE `skill_versions` ADD COLUMN `auth_approved_at` BIGINT NULL");
        verify(jdbc).execute("ALTER TABLE `skill_versions` ADD INDEX `idx_skill_versions_auth_grant_status` (`auth_grant_status`)");
        verify(jdbc).execute("ALTER TABLE `feedback` ADD COLUMN `diagnostics_summary_json` LONGTEXT");
        verify(jdbc).execute("ALTER TABLE `feedback` ADD INDEX `idx_feedback_type_status_created` (`feedback_type`, `status`, `created_at`)");
        verify(jdbc).execute("ALTER TABLE `feedback` ADD INDEX `idx_feedback_user_id` (`user_id`)");
        verify(jdbc).execute(contains("CREATE TABLE IF NOT EXISTS `feedback_attachments`"));
        verify(jdbc).execute(contains("CREATE TABLE IF NOT EXISTS `skill_auth_policy`"));
        verify(jdbc).execute("ALTER TABLE `users` ADD COLUMN `display_name` VARCHAR(128) NULL");
        verify(jdbc).execute("ALTER TABLE `users` ADD COLUMN `department` VARCHAR(128) NULL");
        verify(jdbc).execute(argThat((String sql) -> sql != null
                && sql.contains("CREATE TABLE IF NOT EXISTS `mcp_settings`")
                && !sql.contains("managed_enabled")));
        verify(jdbc).update("INSERT IGNORE INTO `mcp_settings` (`id`, `revision`, `updated_by`, `updated_at`) VALUES (1, '0', 'system', 0)");
        verify(jdbc).execute(contains("CREATE TABLE IF NOT EXISTS `mcp_servers`"));
        verify(jdbc).execute(contains("CREATE TABLE IF NOT EXISTS `mcp_roles`"));
        verify(jdbc).execute(contains("CREATE TABLE IF NOT EXISTS `mcp_role_servers`"));
        verify(jdbc).execute(contains("CREATE TABLE IF NOT EXISTS `mcp_role_users`"));
        verify(jdbc).update(contains("UPDATE `skills` SET `skill_name` = ?"), eq("self-improvement"), eq("skill-1"));
        verify(jdbc).update(contains("UPDATE `skills` SET `skill_name` = ?"), eq("legacy-skill"), eq("skill-2"));
    }
}
