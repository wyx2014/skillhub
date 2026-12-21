package com.tpcoworkhub.service;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Persistence contract for MCP settings, servers, roles, bindings, and user directory search. */
public interface McpRepository {

    SettingsRow findSettings();

    void seedSettingsIfAbsent(SettingsRow row);

    void upsertSettings(SettingsRow row);

    List<ServerRow> listServers();

    List<ServerRow> listEnabledServers();

    List<ServerRow> listEnabledServersForUsername(String username);

    Map<String, List<String>> listEnabledRoleNamesByServerId();

    Map<String, List<String>> listEnabledRoleNamesByServerIdForUsername(String username);

    ServerRow findServerById(String id);

    ServerRow findServerByName(String name);

    void insertServer(ServerRow row);

    void updateServer(ServerRow row);

    boolean deleteServer(String id);

    void deleteRoleServersByServerId(String serverId);

    List<RoleRow> listRoles();

    RoleRow findRoleById(String id);

    RoleRow findRoleByName(String name);

    void insertRole(RoleRow row);

    void updateRole(RoleRow row);

    boolean deleteRole(String id);

    void deleteRoleServersByRoleId(String roleId);

    void deleteRoleUsersByRoleId(String roleId);

    List<RoleServerRow> listAllRoleServers();

    void replaceRoleServers(String roleId, List<RoleServerRow> rows);

    List<RoleUserRow> listAllRoleUsers();

    Map<String, Integer> countUsersByRole();

    int countRoleUsers(String roleId);

    long countRoleUsersPage(String roleId, String query, String membership);

    List<RoleUserPageRow> listRoleUsersPage(String roleId, String query, String membership, int limit, int offset);

    List<String> listRoleUsernames(String roleId);

    void replaceRoleUsers(String roleId, List<RoleUserRow> rows);

    int addRoleUsers(String roleId, List<RoleUserRow> rows);

    int removeRoleUsers(String roleId, Collection<String> usernames);

    UserRow findUserById(String id);

    List<UserRow> findUsersByIds(Collection<String> ids);

    List<UserRow> searchUsers(String query, int limit);

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class SettingsRow {
        private String revision;
        private String updatedBy;
        private long updatedAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class ServerRow {
        private String id;
        private String name;
        private String displayName;
        private String description;
        private String protocolType;
        private String endpoint;
        private String authMode;
        private String encryptedHeaders;
        private String encryptedQuery;
        private String headerKeysJson;
        private String queryKeysJson;
        private String hubTokenBindingsJson;
        private int timeoutSeconds;
        private boolean enabled;
        private String createdBy;
        private long createdAt;
        private long updatedAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class RoleRow {
        private String id;
        private String name;
        private String displayName;
        private String description;
        private boolean enabled;
        private long createdAt;
        private long updatedAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class RoleServerRow {
        private String id;
        private String roleId;
        private String serverId;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class RoleUserRow {
        private String id;
        private String roleId;
        private String username;
        private long createdAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class UserRow {
        private String id;
        private String username;
        private String displayName;
        private String department;
        private String role;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class RoleUserPageRow {
        private String id;
        private String username;
        private String displayName;
        private String department;
        private String role;
        private boolean assigned;
        private Long assignedAt;
    }
}
