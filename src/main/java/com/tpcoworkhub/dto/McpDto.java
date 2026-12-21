package com.tpcoworkhub.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Wire DTOs for MCP server management, role permissions, and client delivery. */
public final class McpDto {

    private McpDto() {
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class HubTokenBinding {
        private String target;
        private String key;
        private String format;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SettingsView {
        private String revision;
        private String updatedBy;
        private long updatedAt;
        private int serverCount;
        private int enabledServerCount;
        private int roleCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ClientConfigHint {
        private boolean managed;
        private String revision;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ServerAdminView {
        private String id;
        private String name;
        private String displayName;
        private String description;
        private String protocolType;
        private String endpoint;
        private String authMode;
        private List<String> headerKeys;
        private List<String> queryKeys;
        private boolean hasSecrets;
        private List<HubTokenBinding> hubTokenBindings;
        private int timeoutSeconds;
        private boolean enabled;
        private int roleCount;
        private long createdAt;
        private long updatedAt;
    }

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ServerUpsertRequest {
        private String name;
        private String displayName;
        private String description;
        private String protocolType;
        private String endpoint;
        private String authMode;
        private Map<String, String> headers;
        private Map<String, String> query;
        private Boolean clearHeaders;
        private Boolean clearQuery;
        private List<HubTokenBinding> hubTokenBindings;
        private Integer timeoutSeconds;
        private Boolean enabled;
    }

    /** Client delivery item matching tp-coworkdsh wire contract. */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ClientServerView {
        private String name;
        private String displayName;
        private String description;
        private String protocolType;
        private String endpoint;
        private String authMode;
        private Map<String, String> headers;
        private Map<String, String> query;
        private List<HubTokenBinding> hubTokenBindings;
        private int timeoutSeconds;
        private List<String> roles = Collections.emptyList();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MyServersResponse {
        private boolean managed;
        private String revision;
        private List<ClientServerView> servers;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoleAdminView {
        private String id;
        private String name;
        private String displayName;
        private String description;
        private boolean enabled;
        private List<String> serverIds;
        private List<String> serverNames;
        private int userCount;
        private int memberCount;
        private List<String> usernames;
        private long createdAt;
        private long updatedAt;
    }

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RoleUpsertRequest {
        private String name;
        private String displayName;
        private String description;
        private Boolean enabled;
    }

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RoleServersUpdateRequest {
        private List<String> serverIds;
    }

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RoleUsersUpdateRequest {
        private List<String> usernames;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoleUsersView {
        private String roleId;
        private List<String> usernames;
        private int userCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoleUserItem {
        private String id;
        private String username;
        private String displayName;
        private String department;
        private String role;
        private boolean assigned;
        private Long assignedAt;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoleUserPageView {
        private String roleId;
        private String membership;
        private String query;
        private List<RoleUserItem> items;
        private long total;
        private int page;
        private int pageSize;
        private int totalPages;
        private int memberCount;
    }

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RoleMembersBatchRequest {
        private List<String> userIds;
        private List<String> usernames;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RoleMembersMutationResult {
        private String roleId;
        private int addedCount;
        private int removedCount;
        private int skippedCount;
        private int memberCount;
        private int userCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UserDirectoryItem {
        private String id;
        private String username;
        private String displayName;
        private String department;
        private String role;
        private List<String> mcpRoleIds;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProbeToolSummary {
        private String name;
        private String description;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProbeResult {
        private boolean ok;
        private String stage;
        private long durationMs;
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String protocolVersion;
        private int toolCount;
        private List<ProbeToolSummary> tools;
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String error;

        public static ProbeResult failure(String stage, long durationMs, String error) {
            return new ProbeResult(false, stage, durationMs, null, 0,
                    Collections.<ProbeToolSummary>emptyList(), error);
        }
    }
}
