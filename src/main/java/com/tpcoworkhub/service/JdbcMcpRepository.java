package com.tpcoworkhub.service;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Repository
public class JdbcMcpRepository implements McpRepository {

    private static final RowMapper<SettingsRow> SETTINGS_MAPPER = new RowMapper<SettingsRow>() {
        @Override
        public SettingsRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new SettingsRow(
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

    private static final RowMapper<RoleUserPageRow> ROLE_USER_PAGE_MAPPER = new RowMapper<RoleUserPageRow>() {
        @Override
        public RoleUserPageRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            long assignedAtRaw = rs.getLong("assigned_at");
            Long assignedAt = rs.wasNull() ? null : Long.valueOf(assignedAtRaw);
            return new RoleUserPageRow(
                    rs.getString("id"),
                    rs.getString("username"),
                    rs.getString("display_name"),
                    rs.getString("department"),
                    rs.getString("role"),
                    rs.getBoolean("assigned"),
                    assignedAt
            );
        }
    };

    private static final ResultSetExtractor<Map<String, List<String>>> ROLE_NAMES_BY_SERVER_EXTRACTOR =
            new ResultSetExtractor<Map<String, List<String>>>() {
                @Override
                public Map<String, List<String>> extractData(ResultSet rs) throws SQLException, DataAccessException {
                    Map<String, Set<String>> grouped = new HashMap<>();
                    while (rs.next()) {
                        String serverId = rs.getString("server_id");
                        String roleName = rs.getString("role_name");
                        if (serverId == null || roleName == null) {
                            continue;
                        }
                        String trimmed = roleName.trim();
                        if (trimmed.isEmpty()) {
                            continue;
                        }
                        grouped.computeIfAbsent(serverId, k -> new TreeSet<String>()).add(trimmed);
                    }
                    Map<String, List<String>> result = new HashMap<>(grouped.size());
                    for (Map.Entry<String, Set<String>> entry : grouped.entrySet()) {
                        result.put(entry.getKey(), new ArrayList<>(entry.getValue()));
                    }
                    return result;
                }
            };

    private static final int SQL_BATCH_CHUNK_SIZE = 200;

    private final JdbcTemplate jdbc;

    public JdbcMcpRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public SettingsRow findSettings() {
        List<SettingsRow> rows = jdbc.query(
                "SELECT `revision`, `updated_by`, `updated_at` FROM `mcp_settings` WHERE `id` = 1",
                SETTINGS_MAPPER);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void seedSettingsIfAbsent(SettingsRow row) {
        jdbc.update(
                "INSERT IGNORE INTO `mcp_settings` (`id`, `revision`, `updated_by`, `updated_at`) "
                        + "VALUES (1, ?, ?, ?)",
                row.getRevision(), row.getUpdatedBy(), row.getUpdatedAt());
    }

    @Override
    public void upsertSettings(SettingsRow row) {
        jdbc.update(
                "INSERT INTO `mcp_settings` (`id`, `revision`, `updated_by`, `updated_at`) "
                        + "VALUES (1, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE `revision` = VALUES(`revision`), "
                        + "`updated_by` = VALUES(`updated_by`), "
                        + "`updated_at` = VALUES(`updated_at`)",
                row.getRevision(), row.getUpdatedBy(), row.getUpdatedAt());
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
    public Map<String, List<String>> listEnabledRoleNamesByServerId() {
        Map<String, List<String>> result = jdbc.query(
                "SELECT DISTINCT rs.`server_id`, r.`name` AS `role_name` "
                        + "FROM `mcp_role_servers` rs "
                        + "INNER JOIN `mcp_roles` r ON r.`id` = rs.`role_id` "
                        + "INNER JOIN `mcp_servers` s ON s.`id` = rs.`server_id` "
                        + "WHERE s.`enabled` = 1 AND r.`enabled` = 1 "
                        + "ORDER BY rs.`server_id` ASC, r.`name` ASC",
                ROLE_NAMES_BY_SERVER_EXTRACTOR);
        return result == null ? Collections.<String, List<String>>emptyMap() : result;
    }

    @Override
    public Map<String, List<String>> listEnabledRoleNamesByServerIdForUsername(String username) {
        Map<String, List<String>> result = jdbc.query(
                "SELECT DISTINCT rs.`server_id`, r.`name` AS `role_name` "
                        + "FROM `mcp_role_servers` rs "
                        + "INNER JOIN `mcp_roles` r ON r.`id` = rs.`role_id` "
                        + "INNER JOIN `mcp_role_users` ru ON ru.`role_id` = r.`id` "
                        + "INNER JOIN `mcp_servers` s ON s.`id` = rs.`server_id` "
                        + "WHERE s.`enabled` = 1 AND r.`enabled` = 1 AND ru.`username` = ? "
                        + "ORDER BY rs.`server_id` ASC, r.`name` ASC",
                ROLE_NAMES_BY_SERVER_EXTRACTOR, username);
        return result == null ? Collections.<String, List<String>>emptyMap() : result;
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
    public Map<String, Integer> countUsersByRole() {
        Map<String, Integer> result = jdbc.query(
                "SELECT `role_id`, COUNT(*) AS `cnt` FROM `mcp_role_users` GROUP BY `role_id`",
                new ResultSetExtractor<Map<String, Integer>>() {
                    @Override
                    public Map<String, Integer> extractData(ResultSet rs) throws SQLException, DataAccessException {
                        Map<String, Integer> counts = new HashMap<>();
                        while (rs.next()) {
                            counts.put(rs.getString("role_id"), Integer.valueOf(rs.getInt("cnt")));
                        }
                        return counts;
                    }
                });
        return result == null ? Collections.<String, Integer>emptyMap() : result;
    }

    @Override
    public int countRoleUsers(String roleId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `mcp_role_users` WHERE `role_id` = ?",
                Integer.class, roleId);
        return count == null ? 0 : count.intValue();
    }

    @Override
    public long countRoleUsersPage(String roleId, String query, String membership) {
        boolean hasQuery = query != null && !query.isEmpty();
        String pattern = hasQuery ? "%" + escapeLike(query) + "%" : null;
        Long count;
        if (McpManagementService.MEMBERSHIP_ASSIGNED.equals(membership)) {
            if (!hasQuery) {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM `mcp_role_users` ru WHERE ru.`role_id` = ?",
                        Long.class, roleId);
            } else {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM `mcp_role_users` ru "
                                + "LEFT JOIN `users` u ON u.`username` = ru.`username` "
                                + "WHERE ru.`role_id` = ? "
                                + "AND (ru.`username` LIKE ? ESCAPE '\\\\' "
                                + "OR u.`display_name` LIKE ? ESCAPE '\\\\' "
                                + "OR u.`department` LIKE ? ESCAPE '\\\\')",
                        Long.class, roleId, pattern, pattern, pattern);
            }
        } else if (McpManagementService.MEMBERSHIP_UNASSIGNED.equals(membership)) {
            if (!hasQuery) {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM `users` u "
                                + "LEFT JOIN `mcp_role_users` ru ON ru.`role_id` = ? AND ru.`username` = u.`username` "
                                + "WHERE ru.`username` IS NULL",
                        Long.class, roleId);
            } else {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM `users` u "
                                + "LEFT JOIN `mcp_role_users` ru ON ru.`role_id` = ? AND ru.`username` = u.`username` "
                                + "WHERE ru.`username` IS NULL "
                                + "AND (u.`username` LIKE ? ESCAPE '\\\\' "
                                + "OR u.`display_name` LIKE ? ESCAPE '\\\\' "
                                + "OR u.`department` LIKE ? ESCAPE '\\\\')",
                        Long.class, roleId, pattern, pattern, pattern);
            }
        } else {
            if (!hasQuery) {
                count = jdbc.queryForObject("SELECT COUNT(*) FROM `users` u", Long.class);
            } else {
                count = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM `users` u "
                                + "WHERE (u.`username` LIKE ? ESCAPE '\\\\' "
                                + "OR u.`display_name` LIKE ? ESCAPE '\\\\' "
                                + "OR u.`department` LIKE ? ESCAPE '\\\\')",
                        Long.class, pattern, pattern, pattern);
            }
        }
        return count == null ? 0L : count.longValue();
    }

    @Override
    public List<RoleUserPageRow> listRoleUsersPage(String roleId, String query, String membership, int limit, int offset) {
        boolean hasQuery = query != null && !query.isEmpty();
        String pattern = hasQuery ? "%" + escapeLike(query) + "%" : null;
        if (McpManagementService.MEMBERSHIP_ASSIGNED.equals(membership)) {
            if (!hasQuery) {
                return jdbc.query(
                        "SELECT u.`id`, ru.`username`, u.`display_name`, u.`department`, u.`role`, "
                                + "1 AS `assigned`, ru.`created_at` AS `assigned_at` "
                                + "FROM `mcp_role_users` ru "
                                + "LEFT JOIN `users` u ON u.`username` = ru.`username` "
                                + "WHERE ru.`role_id` = ? "
                                + "ORDER BY ru.`username` ASC, ru.`id` ASC "
                                + "LIMIT ? OFFSET ?",
                        ROLE_USER_PAGE_MAPPER, roleId, Integer.valueOf(limit), Integer.valueOf(offset));
            }
            return jdbc.query(
                    "SELECT u.`id`, ru.`username`, u.`display_name`, u.`department`, u.`role`, "
                            + "1 AS `assigned`, ru.`created_at` AS `assigned_at` "
                            + "FROM `mcp_role_users` ru "
                            + "LEFT JOIN `users` u ON u.`username` = ru.`username` "
                            + "WHERE ru.`role_id` = ? "
                            + "AND (ru.`username` LIKE ? ESCAPE '\\\\' "
                            + "OR u.`display_name` LIKE ? ESCAPE '\\\\' "
                            + "OR u.`department` LIKE ? ESCAPE '\\\\') "
                            + "ORDER BY ru.`username` ASC, ru.`id` ASC "
                            + "LIMIT ? OFFSET ?",
                    ROLE_USER_PAGE_MAPPER, roleId, pattern, pattern, pattern,
                    Integer.valueOf(limit), Integer.valueOf(offset));
        }
        if (McpManagementService.MEMBERSHIP_UNASSIGNED.equals(membership)) {
            if (!hasQuery) {
                return jdbc.query(
                        "SELECT u.`id`, u.`username`, u.`display_name`, u.`department`, u.`role`, "
                                + "0 AS `assigned`, NULL AS `assigned_at` "
                                + "FROM `users` u "
                                + "LEFT JOIN `mcp_role_users` ru ON ru.`role_id` = ? AND ru.`username` = u.`username` "
                                + "WHERE ru.`username` IS NULL "
                                + "ORDER BY u.`username` ASC, u.`id` ASC "
                                + "LIMIT ? OFFSET ?",
                        ROLE_USER_PAGE_MAPPER, roleId, Integer.valueOf(limit), Integer.valueOf(offset));
            }
            return jdbc.query(
                    "SELECT u.`id`, u.`username`, u.`display_name`, u.`department`, u.`role`, "
                            + "0 AS `assigned`, NULL AS `assigned_at` "
                            + "FROM `users` u "
                            + "LEFT JOIN `mcp_role_users` ru ON ru.`role_id` = ? AND ru.`username` = u.`username` "
                            + "WHERE ru.`username` IS NULL "
                            + "AND (u.`username` LIKE ? ESCAPE '\\\\' "
                            + "OR u.`display_name` LIKE ? ESCAPE '\\\\' "
                            + "OR u.`department` LIKE ? ESCAPE '\\\\') "
                            + "ORDER BY u.`username` ASC, u.`id` ASC "
                            + "LIMIT ? OFFSET ?",
                    ROLE_USER_PAGE_MAPPER, roleId, pattern, pattern, pattern,
                    Integer.valueOf(limit), Integer.valueOf(offset));
        }
        if (!hasQuery) {
            return jdbc.query(
                    "SELECT u.`id`, u.`username`, u.`display_name`, u.`department`, u.`role`, "
                            + "CASE WHEN ru.`username` IS NOT NULL THEN 1 ELSE 0 END AS `assigned`, "
                            + "ru.`created_at` AS `assigned_at` "
                            + "FROM `users` u "
                            + "LEFT JOIN `mcp_role_users` ru ON ru.`role_id` = ? AND ru.`username` = u.`username` "
                            + "ORDER BY u.`username` ASC, u.`id` ASC "
                            + "LIMIT ? OFFSET ?",
                    ROLE_USER_PAGE_MAPPER, roleId, Integer.valueOf(limit), Integer.valueOf(offset));
        }
        return jdbc.query(
                "SELECT u.`id`, u.`username`, u.`display_name`, u.`department`, u.`role`, "
                        + "CASE WHEN ru.`username` IS NOT NULL THEN 1 ELSE 0 END AS `assigned`, "
                        + "ru.`created_at` AS `assigned_at` "
                        + "FROM `users` u "
                        + "LEFT JOIN `mcp_role_users` ru ON ru.`role_id` = ? AND ru.`username` = u.`username` "
                        + "WHERE (u.`username` LIKE ? ESCAPE '\\\\' "
                        + "OR u.`display_name` LIKE ? ESCAPE '\\\\' "
                        + "OR u.`department` LIKE ? ESCAPE '\\\\') "
                        + "ORDER BY u.`username` ASC, u.`id` ASC "
                        + "LIMIT ? OFFSET ?",
                ROLE_USER_PAGE_MAPPER, roleId, pattern, pattern, pattern,
                Integer.valueOf(limit), Integer.valueOf(offset));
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
        addRoleUsers(roleId, rows);
    }

    @Override
    public int addRoleUsers(final String roleId, List<RoleUserRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return 0;
        }
        int before = countRoleUsers(roleId);
        int added = 0;
        boolean sawNoInfo = false;
        for (int start = 0; start < rows.size(); start += SQL_BATCH_CHUNK_SIZE) {
            final List<RoleUserRow> chunk = rows.subList(start, Math.min(rows.size(), start + SQL_BATCH_CHUNK_SIZE));
            int[] counts = jdbc.batchUpdate(
                    "INSERT IGNORE INTO `mcp_role_users` (`id`, `role_id`, `username`, `created_at`) VALUES (?, ?, ?, ?)",
                    new BatchPreparedStatementSetter() {
                        @Override
                        public void setValues(PreparedStatement ps, int i) throws SQLException {
                            RoleUserRow row = chunk.get(i);
                            ps.setString(1, row.getId());
                            ps.setString(2, roleId);
                            ps.setString(3, row.getUsername());
                            ps.setLong(4, row.getCreatedAt());
                        }

                        @Override
                        public int getBatchSize() {
                            return chunk.size();
                        }
                    });
            for (int c : counts) {
                if (c == Statement.SUCCESS_NO_INFO) {
                    sawNoInfo = true;
                } else if (c > 0) {
                    added += c;
                }
            }
        }
        if (sawNoInfo) {
            return Math.max(0, countRoleUsers(roleId) - before);
        }
        return added;
    }

    @Override
    public int removeRoleUsers(String roleId, Collection<String> usernames) {
        if (usernames == null || usernames.isEmpty()) {
            return 0;
        }
        List<String> list = new ArrayList<>(usernames);
        int removed = 0;
        for (int start = 0; start < list.size(); start += SQL_BATCH_CHUNK_SIZE) {
            List<String> chunk = list.subList(start, Math.min(list.size(), start + SQL_BATCH_CHUNK_SIZE));
            Object[] params = new Object[chunk.size() + 1];
            params[0] = roleId;
            for (int i = 0; i < chunk.size(); i++) {
                params[i + 1] = chunk.get(i);
            }
            String sql = "DELETE FROM `mcp_role_users` WHERE `role_id` = ? AND `username` IN ("
                    + placeholders(chunk.size()) + ")";
            removed += jdbc.update(sql, params);
        }
        return removed;
    }

    @Override
    public UserRow findUserById(String id) {
        List<UserRow> rows = jdbc.query(
                "SELECT `id`, `username`, `display_name`, `department`, `role` FROM `users` WHERE `id` = ?",
                USER_MAPPER, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public List<UserRow> findUsersByIds(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(ids);
        List<UserRow> result = new ArrayList<>(list.size());
        for (int start = 0; start < list.size(); start += SQL_BATCH_CHUNK_SIZE) {
            List<String> chunk = list.subList(start, Math.min(list.size(), start + SQL_BATCH_CHUNK_SIZE));
            String sql = "SELECT `id`, `username`, `display_name`, `department`, `role` "
                    + "FROM `users` WHERE `id` IN (" + placeholders(chunk.size()) + ")";
            result.addAll(jdbc.query(sql, USER_MAPPER, chunk.toArray()));
        }
        return result;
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

    private static String placeholders(int count) {
        StringBuilder sb = new StringBuilder(count * 2);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('?');
        }
        return sb.toString();
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
