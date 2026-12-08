package com.tpcoworkhub.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

@Repository
public class JdbcMcpRepository implements McpRepository {

    private static final RowMapper<SettingsRow> SETTINGS_MAPPER = new RowMapper<SettingsRow>() {
        @Override
        public SettingsRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new SettingsRow(
                    rs.getBoolean("managed_enabled"),
                    rs.getString("revision"),
                    rs.getString("updated_by"),
                    rs.getLong("updated_at")
            );
        }
    };

    private static final RowMapper<ServerRow> SERVER_MAPPER = new RowMapper<ServerRow>() {
        @Override
        public ServerRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new ServerRow(
                    rs.getString("id"),
                    rs.getString("name"),
                    rs.getString("display_name"),
                    rs.getString("description"),
                    rs.getString("protocol_type"),
                    rs.getString("endpoint"),
                    rs.getString("auth_mode"),
                    rs.getString("encrypted_headers"),
                    rs.getString("encrypted_query"),
                    rs.getString("header_keys_json"),
                    rs.getString("query_keys_json"),
                    rs.getString("hub_token_bindings_json"),
                    rs.getInt("timeout_seconds"),
                    rs.getBoolean("enabled"),
                    rs.getString("created_by"),
                    rs.getLong("created_at"),
                    rs.getLong("updated_at")
            );
        }
    };

    private static final RowMapper<RoleRow> ROLE_MAPPER = new RowMapper<RoleRow>() {
        @Override
        public RoleRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new RoleRow(
                    rs.getString("id"),
                    rs.getString("name"),
                    rs.getString("display_name"),
                    rs.getString("description"),
                    rs.getBoolean("enabled"),
                    rs.getLong("created_at"),
                    rs.getLong("updated_at")
            );
        }
    };

    private static final RowMapper<RoleServerRow> ROLE_SERVER_MAPPER = new RowMapper<RoleServerRow>() {
        @Override
        public RoleServerRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new RoleServerRow(
                    rs.getString("id"),
                    rs.getString("role_id"),
                    rs.getString("server_id")
            );
        }
    };

    private static final RowMapper<RoleUserRow> ROLE_USER_MAPPER = new RowMapper<RoleUserRow>() {
        @Override
        public RoleUserRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new RoleUserRow(
                    rs.getString("id"),
                    rs.getString("role_id"),
                    rs.getString("username"),
                    rs.getLong("created_at")
            );
        }
    };

    private static final RowMapper<UserRow> USER_MAPPER = new RowMapper<UserRow>() {
        @Override
        public UserRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new UserRow(
                    rs.getString("id"),
                    rs.getString("username"),
                    rs.getString("display_name"),
                    rs.getString("department"),
                    rs.getString("role")
            );
        }
    };

    private final JdbcTemplate jdbc;

    public JdbcMcpRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SettingsRow findSettings() {
        List<SettingsRow> rows = jdbc.query(
                "SELECT `managed_enabled`, `revision`, `updated_by`, `updated_at` FROM `mcp_settings` WHERE `id` = 1",
                SETTINGS_MAPPER);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void seedSettingsIfAbsent(SettingsRow row) {
        jdbc.update(
                "INSERT IGNORE INTO `mcp_settings` (`id`, `managed_enabled`, `revision`, `updated_by`, `updated_at`) "
                        + "VALUES (1, ?, ?, ?, ?)",
                row.isManagedEnabled() ? 1 : 0, row.getRevision(), row.getUpdatedBy(), row.getUpdatedAt());
    }

    @Override
    public void upsertSettings(SettingsRow row) {
        jdbc.update(
                "INSERT INTO `mcp_settings` (`id`, `managed_enabled`, `revision`, `updated_by`, `updated_at`) "
                        + "VALUES (1, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE `managed_enabled` = VALUES(`managed_enabled`), "
                        + "`revision` = VALUES(`revision`), `updated_by` = VALUES(`updated_by`), "
                        + "`updated_at` = VALUES(`updated_at`)",
                row.isManagedEnabled() ? 1 : 0, row.getRevision(), row.getUpdatedBy(), row.getUpdatedAt());
    }

    @Override
    public List<ServerRow> listServers() {
        return jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `protocol_type`, `endpoint`, `auth_mode`, "
                        + "`encrypted_headers`, `encrypted_query`, `header_keys_json`, `query_keys_json`, "
                        + "`hub_token_bindings_json`, `timeout_seconds`, `enabled`, `created_by`, `created_at`, `updated_at` "
                        + "FROM `mcp_servers` ORDER BY `created_at` ASC, `name` ASC",
                SERVER_MAPPER);
    }

    @Override
    public List<ServerRow> listEnabledServers() {
        return jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `protocol_type`, `endpoint`, `auth_mode`, "
                        + "`encrypted_headers`, `encrypted_query`, `header_keys_json`, `query_keys_json`, "
                        + "`hub_token_bindings_json`, `timeout_seconds`, `enabled`, `created_by`, `created_at`, `updated_at` "
                        + "FROM `mcp_servers` WHERE `enabled` = 1 ORDER BY `created_at` ASC, `name` ASC",
                SERVER_MAPPER);
    }

    @Override
    public List<ServerRow> listEnabledServersForUsername(String username) {
        return jdbc.query(
                "SELECT DISTINCT s.`id`, s.`name`, s.`display_name`, s.`description`, s.`protocol_type`, s.`endpoint`, "
                        + "s.`auth_mode`, s.`encrypted_headers`, s.`encrypted_query`, s.`header_keys_json`, s.`query_keys_json`, "
                        + "s.`hub_token_bindings_json`, s.`timeout_seconds`, s.`enabled`, s.`created_by`, s.`created_at`, s.`updated_at` "
                        + "FROM `mcp_servers` s "
                        + "INNER JOIN `mcp_role_servers` rs ON rs.`server_id` = s.`id` "
                        + "INNER JOIN `mcp_roles` r ON r.`id` = rs.`role_id` "
                        + "INNER JOIN `mcp_role_users` ru ON ru.`role_id` = r.`id` "
                        + "WHERE s.`enabled` = 1 AND r.`enabled` = 1 AND ru.`username` = ? "
                        + "ORDER BY s.`created_at` ASC, s.`name` ASC",
                SERVER_MAPPER, username);
    }

    @Override
    public ServerRow findServerById(String id) {
        List<ServerRow> rows = jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `protocol_type`, `endpoint`, `auth_mode`, "
                        + "`encrypted_headers`, `encrypted_query`, `header_keys_json`, `query_keys_json`, "
                        + "`hub_token_bindings_json`, `timeout_seconds`, `enabled`, `created_by`, `created_at`, `updated_at` "
                        + "FROM `mcp_servers` WHERE `id` = ?",
                SERVER_MAPPER, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public ServerRow findServerByName(String name) {
        List<ServerRow> rows = jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `protocol_type`, `endpoint`, `auth_mode`, "
                        + "`encrypted_headers`, `encrypted_query`, `header_keys_json`, `query_keys_json`, "
                        + "`hub_token_bindings_json`, `timeout_seconds`, `enabled`, `created_by`, `created_at`, `updated_at` "
                        + "FROM `mcp_servers` WHERE `name` = ?",
                SERVER_MAPPER, name);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void insertServer(ServerRow row) {
        jdbc.update(
                "INSERT INTO `mcp_servers` (`id`, `name`, `display_name`, `description`, `protocol_type`, `endpoint`, "
                        + "`auth_mode`, `encrypted_headers`, `encrypted_query`, `header_keys_json`, `query_keys_json`, "
                        + "`hub_token_bindings_json`, `timeout_seconds`, `enabled`, `created_by`, `created_at`, `updated_at`) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.getId(), row.getName(), row.getDisplayName(), row.getDescription(), row.getProtocolType(),
                row.getEndpoint(), row.getAuthMode(), row.getEncryptedHeaders(), row.getEncryptedQuery(),
                row.getHeaderKeysJson(), row.getQueryKeysJson(), row.getHubTokenBindingsJson(),
                row.getTimeoutSeconds(), row.isEnabled() ? 1 : 0, row.getCreatedBy(),
                row.getCreatedAt(), row.getUpdatedAt());
    }

    @Override
    public void updateServer(ServerRow row) {
        jdbc.update(
                "UPDATE `mcp_servers` SET `display_name` = ?, `description` = ?, `protocol_type` = ?, `endpoint` = ?, "
                        + "`auth_mode` = ?, `encrypted_headers` = ?, `encrypted_query` = ?, `header_keys_json` = ?, "
                        + "`query_keys_json` = ?, `hub_token_bindings_json` = ?, `timeout_seconds` = ?, "
                        + "`enabled` = ?, `updated_at` = ? WHERE `id` = ?",
                row.getDisplayName(), row.getDescription(), row.getProtocolType(), row.getEndpoint(),
                row.getAuthMode(), row.getEncryptedHeaders(), row.getEncryptedQuery(), row.getHeaderKeysJson(),
                row.getQueryKeysJson(), row.getHubTokenBindingsJson(), row.getTimeoutSeconds(),
                row.isEnabled() ? 1 : 0, row.getUpdatedAt(), row.getId());
    }

    @Override
    public boolean deleteServer(String id) {
        return jdbc.update("DELETE FROM `mcp_servers` WHERE `id` = ?", id) > 0;
    }

    @Override
    public void deleteRoleServersByServerId(String serverId) {
        jdbc.update("DELETE FROM `mcp_role_servers` WHERE `server_id` = ?", serverId);
    }

    @Override
    public List<RoleRow> listRoles() {
        return jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `enabled`, `created_at`, `updated_at` "
                        + "FROM `mcp_roles` ORDER BY `created_at` ASC, `name` ASC",
                ROLE_MAPPER);
    }

    @Override
    public RoleRow findRoleById(String id) {
        List<RoleRow> rows = jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `enabled`, `created_at`, `updated_at` "
                        + "FROM `mcp_roles` WHERE `id` = ?",
                ROLE_MAPPER, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public RoleRow findRoleByName(String name) {
        List<RoleRow> rows = jdbc.query(
                "SELECT `id`, `name`, `display_name`, `description`, `enabled`, `created_at`, `updated_at` "
                        + "FROM `mcp_roles` WHERE `name` = ?",
                ROLE_MAPPER, name);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void insertRole(RoleRow row) {
        jdbc.update(
                "INSERT INTO `mcp_roles` (`id`, `name`, `display_name`, `description`, `enabled`, `created_at`, `updated_at`) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                row.getId(), row.getName(), row.getDisplayName(), row.getDescription(),
                row.isEnabled() ? 1 : 0, row.getCreatedAt(), row.getUpdatedAt());
    }

    @Override
    public void updateRole(RoleRow row) {
        jdbc.update(
                "UPDATE `mcp_roles` SET `display_name` = ?, `description` = ?, `enabled` = ?, `updated_at` = ? WHERE `id` = ?",
                row.getDisplayName(), row.getDescription(), row.isEnabled() ? 1 : 0, row.getUpdatedAt(), row.getId());
    }

    @Override
    public boolean deleteRole(String id) {
        return jdbc.update("DELETE FROM `mcp_roles` WHERE `id` = ?", id) > 0;
    }

    @Override
    public void deleteRoleServersByRoleId(String roleId) {
        jdbc.update("DELETE FROM `mcp_role_servers` WHERE `role_id` = ?", roleId);
    }

    @Override
    public void deleteRoleUsersByRoleId(String roleId) {
        jdbc.update("DELETE FROM `mcp_role_users` WHERE `role_id` = ?", roleId);
    }

    @Override
    public List<RoleServerRow> listAllRoleServers() {
        return jdbc.query(
                "SELECT `id`, `role_id`, `server_id` FROM `mcp_role_servers`",
                ROLE_SERVER_MAPPER);
    }

    @Override
    public void replaceRoleServers(String roleId, List<RoleServerRow> rows) {
        deleteRoleServersByRoleId(roleId);
        for (RoleServerRow row : rows) {
            jdbc.update(
                    "INSERT INTO `mcp_role_servers` (`id`, `role_id`, `server_id`) VALUES (?, ?, ?)",
                    row.getId(), row.getRoleId(), row.getServerId());
        }
    }

    @Override
    public List<RoleUserRow> listAllRoleUsers() {
        return jdbc.query(
                "SELECT `id`, `role_id`, `username`, `created_at` FROM `mcp_role_users` ORDER BY `username` ASC",
                ROLE_USER_MAPPER);
    }

    @Override
    public List<String> listRoleUsernames(String roleId) {
        return jdbc.queryForList(
                "SELECT `username` FROM `mcp_role_users` WHERE `role_id` = ? ORDER BY `username` ASC",
                String.class, roleId);
    }

    @Override
    public void replaceRoleUsers(String roleId, List<RoleUserRow> rows) {
        deleteRoleUsersByRoleId(roleId);
        for (RoleUserRow row : rows) {
            jdbc.update(
                    "INSERT INTO `mcp_role_users` (`id`, `role_id`, `username`, `created_at`) VALUES (?, ?, ?, ?)",
                    row.getId(), row.getRoleId(), row.getUsername(), row.getCreatedAt());
        }
    }

    @Override
    public List<UserRow> searchUsers(String query, int limit) {
        if (query == null || query.isEmpty()) {
            return jdbc.query(
                    "SELECT `id`, `username`, `display_name`, `department`, `role` "
                            + "FROM `users` ORDER BY `username` ASC LIMIT ?",
                    USER_MAPPER, limit);
        }
        String pattern = "%" + escapeLike(query) + "%";
        return jdbc.query(
                "SELECT `id`, `username`, `display_name`, `department`, `role` FROM `users` "
                        + "WHERE `username` LIKE ? ESCAPE '\\\\' "
                        + "OR `display_name` LIKE ? ESCAPE '\\\\' "
                        + "OR `department` LIKE ? ESCAPE '\\\\' "
                        + "ORDER BY `username` ASC LIMIT ?",
                USER_MAPPER, pattern, pattern, pattern, limit);
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
