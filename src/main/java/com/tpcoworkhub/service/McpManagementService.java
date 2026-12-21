package com.tpcoworkhub.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.dto.McpDto.ClientConfigHint;
import com.tpcoworkhub.dto.McpDto.ClientServerView;
import com.tpcoworkhub.dto.McpDto.HubTokenBinding;
import com.tpcoworkhub.dto.McpDto.MyServersResponse;
import com.tpcoworkhub.dto.McpDto.ProbeResult;
import com.tpcoworkhub.dto.McpDto.RoleAdminView;
import com.tpcoworkhub.dto.McpDto.RoleMembersBatchRequest;
import com.tpcoworkhub.dto.McpDto.RoleMembersMutationResult;
import com.tpcoworkhub.dto.McpDto.RoleUpsertRequest;
import com.tpcoworkhub.dto.McpDto.RoleUserItem;
import com.tpcoworkhub.dto.McpDto.RoleUserPageView;
import com.tpcoworkhub.dto.McpDto.RoleUsersView;
import com.tpcoworkhub.dto.McpDto.ServerAdminView;
import com.tpcoworkhub.dto.McpDto.ServerUpsertRequest;
import com.tpcoworkhub.dto.McpDto.SettingsView;
import com.tpcoworkhub.dto.McpDto.UserDirectoryItem;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.McpRepository.RoleRow;
import com.tpcoworkhub.service.McpRepository.RoleServerRow;
import com.tpcoworkhub.service.McpRepository.RoleUserPageRow;
import com.tpcoworkhub.service.McpRepository.RoleUserRow;
import com.tpcoworkhub.service.McpRepository.ServerRow;
import com.tpcoworkhub.service.McpRepository.SettingsRow;
import com.tpcoworkhub.service.McpRepository.UserRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Manages MCP server configurations, encrypted header/query secrets, role permissions,
 * connectivity probes, and authenticated client delivery.
 */
@Service
public class McpManagementService {
    private static final Logger log = LoggerFactory.getLogger(McpManagementService.class);

    public static final String PROTOCOL_STREAMABLE_HTTP = "streamableHttp";
    public static final String AUTH_NONE = "none";
    public static final String AUTH_FIXED = "fixed";
    public static final String AUTH_HUB_TOKEN = "hub-token";
    public static final String MEMBERSHIP_UNASSIGNED = "unassigned";
    public static final String MEMBERSHIP_ASSIGNED = "assigned";
    public static final String MEMBERSHIP_ALL = "all";

    private static final int IV_LENGTH = 12;
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final int MIN_TIMEOUT_SECONDS = 5;
    private static final int MAX_TIMEOUT_SECONDS = 600;
    private static final int MAX_ENDPOINT_LENGTH = 512;
    private static final int MAX_DISPLAY_NAME_LENGTH = 120;
    private static final int MAX_DESCRIPTION_LENGTH = 2000;
    private static final int MAX_MAP_ENTRIES = 50;
    private static final int MAX_KEY_LENGTH = 128;
    private static final int MAX_VALUE_LENGTH = 4096;
    private static final int MAX_HUB_TOKEN_BINDINGS = 10;
    private static final int MAX_ROLE_USERS = 50000;
    private static final int MAX_BATCH_ROLE_USERS = 500;
    private static final int DEFAULT_ROLE_USER_PAGE_SIZE = 20;
    private static final int MAX_ROLE_USER_PAGE_SIZE = 100;
    private static final int MAX_SEARCH_QUERY_LENGTH = 200;
    private static final int DEFAULT_USER_SEARCH_LIMIT = 100;
    private static final int MAX_USER_SEARCH_LIMIT = 500;

    private static final Pattern SERVER_NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,31}$");
    private static final Pattern ROLE_NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");
    private static final Pattern HEADER_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$");
    private static final Pattern DIGITS_ONLY = Pattern.compile("^[0-9]+$");
    private static final Pattern HEX_OR_OCTAL_INT = Pattern.compile("^0[xX][0-9a-fA-F]+$");

    private static final Set<String> FORBIDDEN_HEADERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "host",
            "content-length",
            "transfer-encoding",
            "connection",
            "cookie",
            "mcp-session-id",
            "mcp-protocol-version"
    )));

    private final McpRepository repository;
    private final McpConnectivityProbe probe;
    private final ObjectMapper json;
    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec encryptionKey;

    @Autowired
    public McpManagementService(McpRepository repository,
                                McpConnectivityProbe probe,
                                ObjectMapper json,
                                @Value("${tpcoworkhub.auth.secret:change-me}") String secret) {
        this.repository = repository;
        this.probe = probe;
        this.json = json == null ? new ObjectMapper() : json;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("skillhub/mcp-servers/v1:" + (secret == null ? "" : secret)).getBytes(StandardCharsets.UTF_8));
            this.encryptionKey = new SecretKeySpec(Arrays.copyOf(digest, 16), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot initialize MCP secret encryption", e);
        }
    }

    // ---- Client delivery & client-config hint ----

    public ClientConfigHint clientConfigHint() {
        SettingsRow settings = loadOrSeedSettings();
        return new ClientConfigHint(true, settings.getRevision());
    }

    public MyServersResponse myServers(Users user) {
        if (user == null) {
            throw new IllegalArgumentException("用户信息不能为空");
        }
        SettingsRow settings = loadOrSeedSettings();
        boolean isAdmin = "admin".equalsIgnoreCase(user.getRole());
        List<ServerRow> rows = isAdmin
                ? repository.listEnabledServers()
                : repository.listEnabledServersForUsername(user.getUsername());
        Map<String, List<String>> rolesByServerId = rows.isEmpty()
                ? Collections.<String, List<String>>emptyMap()
                : (isAdmin
                        ? repository.listEnabledRoleNamesByServerId()
                        : repository.listEnabledRoleNamesByServerIdForUsername(user.getUsername()));
        List<ClientServerView> servers = new ArrayList<>(rows.size());
        for (ServerRow row : rows) {
            try {
                servers.add(toClientServerView(row, rolesByServerId.get(row.getId())));
            } catch (RuntimeException e) {
                String cause = e.getCause() == null ? "none" : e.getCause().getClass().getSimpleName();
                log.warn("Skipping MCP server id={} name={} due to {}: {} (cause={})",
                        row.getId(), row.getName(), e.getClass().getSimpleName(), e.getMessage(), cause);
            }
        }
        return new MyServersResponse(true, settings.getRevision(), servers);
    }

    // ---- Admin settings ----

    public SettingsView getSettings() {
        SettingsRow settings = loadOrSeedSettings();
        List<ServerRow> servers = repository.listServers();
        int enabledCount = 0;
        for (ServerRow row : servers) {
            if (row.isEnabled()) {
                enabledCount++;
            }
        }
        int roleCount = repository.listRoles().size();
        return new SettingsView(
                settings.getRevision(),
                settings.getUpdatedBy(),
                settings.getUpdatedAt(),
                servers.size(),
                enabledCount,
                roleCount
        );
    }

    // ---- Admin servers ----

    public List<ServerAdminView> listServers() {
        List<ServerRow> servers = repository.listServers();
        Map<String, Integer> roleCounts = countRolesByServer();
        List<ServerAdminView> views = new ArrayList<>(servers.size());
        for (ServerRow row : servers) {
            Integer count = roleCounts.get(row.getId());
            views.add(toServerAdminView(row, count == null ? 0 : count.intValue()));
        }
        return views;
    }

    @Transactional
    public ServerAdminView createServer(ServerUpsertRequest input, String createdBy) {
        if (input == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String name = validateServerName(input.getName());
        if (repository.findServerByName(name) != null) {
            throw new ConflictException("MCP 服务标识已存在：" + name);
        }
        String displayName = validateDisplayName(input.getDisplayName());
        String description = validateDescription(input.getDescription());
        String protocolType = validateProtocolType(input.getProtocolType());
        String endpoint = validateEndpoint(input.getEndpoint());
        String authMode = validateAuthMode(input.getAuthMode());
        List<HubTokenBinding> bindings = validateHubTokenBindings(authMode, input.getHubTokenBindings());
        Map<String, String> headers = mergeSecretMap(
                Collections.<String, String>emptyMap(), input.getHeaders(), input.getClearHeaders(), true, true);
        Map<String, String> query = mergeSecretMap(
                Collections.<String, String>emptyMap(), input.getQuery(), input.getClearQuery(), false, true);
        int timeoutSeconds = validateTimeout(input.getTimeoutSeconds());
        boolean enabled = input.getEnabled() == null ? true : input.getEnabled().booleanValue();

        long now = System.currentTimeMillis();
        ServerRow row = new ServerRow(
                UUID.randomUUID().toString(),
                name,
                displayName,
                description,
                protocolType,
                endpoint,
                authMode,
                encryptSecretMap(headers),
                encryptSecretMap(query),
                encodeStringList(new ArrayList<>(headers.keySet())),
                encodeStringList(new ArrayList<>(query.keySet())),
                encodeBindings(bindings),
                timeoutSeconds,
                enabled,
                createdBy,
                now,
                now
        );
        repository.insertServer(row);
        bumpRevision(createdBy);
        return toServerAdminView(row, 0);
    }

    @Transactional
    public ServerAdminView updateServer(String id, ServerUpsertRequest input, String updatedBy) {
        if (input == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        ServerRow existing = requireServer(id);
        if (input.getName() != null && !input.getName().trim().isEmpty()
                && !existing.getName().equals(input.getName().trim())) {
            throw new IllegalArgumentException("MCP 服务标识创建后不可修改");
        }
        String displayName = validateDisplayName(input.getDisplayName());
        String description = validateDescription(input.getDescription());
        String protocolType = validateProtocolType(input.getProtocolType());
        String endpoint = validateEndpoint(input.getEndpoint());
        String authMode = validateAuthMode(input.getAuthMode());
        List<HubTokenBinding> bindings = validateHubTokenBindings(authMode, input.getHubTokenBindings());

        String[] headersState = resolveUpdatedSecrets(
                existing.getEncryptedHeaders(), existing.getHeaderKeysJson(),
                input.getHeaders(), input.getClearHeaders(), true);
        String[] queryState = resolveUpdatedSecrets(
                existing.getEncryptedQuery(), existing.getQueryKeysJson(),
                input.getQuery(), input.getClearQuery(), false);
        int timeoutSeconds = input.getTimeoutSeconds() == null
                ? existing.getTimeoutSeconds()
                : validateTimeout(input.getTimeoutSeconds());
        boolean enabled = input.getEnabled() == null ? existing.isEnabled() : input.getEnabled().booleanValue();

        long now = System.currentTimeMillis();
        ServerRow updated = new ServerRow(
                existing.getId(),
                existing.getName(),
                displayName,
                description,
                protocolType,
                endpoint,
                authMode,
                headersState[0],
                queryState[0],
                headersState[1],
                queryState[1],
                encodeBindings(bindings),
                timeoutSeconds,
                enabled,
                existing.getCreatedBy(),
                existing.getCreatedAt(),
                now
        );
        repository.updateServer(updated);
        bumpRevision(updatedBy);
        Integer roleCount = countRolesByServer().get(updated.getId());
        return toServerAdminView(updated, roleCount == null ? 0 : roleCount.intValue());
    }

    @Transactional
    public void deleteServer(String id, String updatedBy) {
        requireServer(id);
        repository.deleteRoleServersByServerId(id);
        repository.deleteServer(id);
        bumpRevision(updatedBy);
    }

    public ProbeResult testServer(String id, String callerBearerToken) {
        ServerRow server = requireServer(id);
        Map<String, String> probeHeaders;
        Map<String, String> probeQuery;
        try {
            probeHeaders = new LinkedHashMap<>(decryptSecretMap(server.getEncryptedHeaders()));
            probeQuery = new LinkedHashMap<>(decryptSecretMap(server.getEncryptedQuery()));
        } catch (IllegalStateException e) {
            return ProbeResult.failure("config", 0L, "该 MCP 服务的加密凭据无法使用当前密钥解密，请重新填写或清空后保存");
        }
        Set<String> extraSecrets = new LinkedHashSet<>();
        addEncodedSecrets(extraSecrets, probeQuery.values());

        if (AUTH_HUB_TOKEN.equals(server.getAuthMode())) {
            String token = callerBearerToken == null ? "" : callerBearerToken.trim();
            if (token.isEmpty()) {
                return ProbeResult.failure("auth", 0L, "当前请求缺少管理员登录 Token，无法测试 hub-token 鉴权服务");
            }
            extraSecrets.add(token);
            extraSecrets.add("Bearer " + token);
            addEncodedSecret(extraSecrets, token);
            addEncodedSecret(extraSecrets, "Bearer " + token);

            List<HubTokenBinding> bindings = decodeBindings(server.getHubTokenBindingsJson());
            if (bindings.isEmpty()) {
                bindings = Collections.singletonList(new HubTokenBinding("header", "Authorization", "bearer"));
            }
            for (HubTokenBinding binding : bindings) {
                String value = "bearer".equals(binding.getFormat()) ? ("Bearer " + token) : token;
                if ("header".equals(binding.getTarget())) {
                    removeHeaderIgnoreCase(probeHeaders, binding.getKey());
                    probeHeaders.put(binding.getKey(), value);
                } else if ("query".equals(binding.getTarget())) {
                    probeQuery.put(binding.getKey(), value);
                }
            }
        }
        return probe.probe(server.getEndpoint(), probeHeaders, probeQuery, extraSecrets);
    }

    // ---- Admin roles ----

    public List<RoleAdminView> listRoles() {
        List<RoleRow> roles = repository.listRoles();
        Map<String, ServerRow> serverById = new HashMap<>();
        for (ServerRow server : repository.listServers()) {
            serverById.put(server.getId(), server);
        }
        Map<String, List<String>> roleToServerIds = new HashMap<>();
        Map<String, List<String>> roleToServerNames = new HashMap<>();
        for (RoleServerRow link : repository.listAllRoleServers()) {
            ServerRow server = serverById.get(link.getServerId());
            if (server == null) {
                continue;
            }
            roleToServerIds.computeIfAbsent(link.getRoleId(), k -> new ArrayList<String>()).add(server.getId());
            roleToServerNames.computeIfAbsent(link.getRoleId(), k -> new ArrayList<String>()).add(server.getDisplayName());
        }
        Map<String, Integer> roleUserCounts = repository.countUsersByRole();

        List<RoleAdminView> result = new ArrayList<>(roles.size());
        for (RoleRow role : roles) {
            List<String> sIds = roleToServerIds.getOrDefault(role.getId(), Collections.<String>emptyList());
            List<String> sNames = roleToServerNames.getOrDefault(role.getId(), Collections.<String>emptyList());
            Integer countBoxed = roleUserCounts.get(role.getId());
            int memberCount = countBoxed == null ? 0 : countBoxed.intValue();
            result.add(new RoleAdminView(
                    role.getId(),
                    role.getName(),
                    role.getDisplayName(),
                    role.getDescription() == null ? "" : role.getDescription(),
                    role.isEnabled(),
                    sIds,
                    sNames,
                    memberCount,
                    memberCount,
                    Collections.<String>emptyList(),
                    role.getCreatedAt(),
                    role.getUpdatedAt()
            ));
        }
        return result;
    }

    @Transactional
    public RoleAdminView createRole(RoleUpsertRequest input, String updatedBy) {
        if (input == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String name = validateRoleName(input.getName());
        if (repository.findRoleByName(name) != null) {
            throw new ConflictException("MCP 角色标识已存在：" + name);
        }
        String displayName = validateDisplayName(input.getDisplayName());
        String description = validateDescription(input.getDescription());
        boolean enabled = input.getEnabled() == null ? true : input.getEnabled().booleanValue();

        long now = System.currentTimeMillis();
        RoleRow row = new RoleRow(
                UUID.randomUUID().toString(),
                name,
                displayName,
                description,
                enabled,
                now,
                now
        );
        repository.insertRole(row);
        bumpRevision(updatedBy);
        return new RoleAdminView(
                row.getId(),
                row.getName(),
                row.getDisplayName(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.isEnabled(),
                Collections.<String>emptyList(),
                Collections.<String>emptyList(),
                0,
                0,
                Collections.<String>emptyList(),
                row.getCreatedAt(),
                row.getUpdatedAt()
        );
    }

    @Transactional
    public RoleAdminView updateRole(String id, RoleUpsertRequest input, String updatedBy) {
        if (input == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        RoleRow existing = requireRole(id);
        if (input.getName() != null && !input.getName().trim().isEmpty()
                && !existing.getName().equals(input.getName().trim())) {
            throw new IllegalArgumentException("MCP 角色标识创建后不可修改");
        }
        String displayName = validateDisplayName(input.getDisplayName());
        String description = validateDescription(input.getDescription());
        boolean enabled = input.getEnabled() == null ? existing.isEnabled() : input.getEnabled().booleanValue();

        long now = System.currentTimeMillis();
        RoleRow updated = new RoleRow(
                existing.getId(),
                existing.getName(),
                displayName,
                description,
                enabled,
                existing.getCreatedAt(),
                now
        );
        repository.updateRole(updated);
        bumpRevision(updatedBy);
        return findRoleView(updated.getId());
    }

    @Transactional
    public void deleteRole(String id, String updatedBy) {
        requireRole(id);
        repository.deleteRoleServersByRoleId(id);
        repository.deleteRoleUsersByRoleId(id);
        repository.deleteRole(id);
        bumpRevision(updatedBy);
    }

    @Transactional
    public RoleAdminView replaceRoleServers(String roleId, List<String> rawServerIds, String updatedBy) {
        requireRole(roleId);
        if (rawServerIds == null) {
            throw new IllegalArgumentException("serverIds 不能为空");
        }
        Set<String> uniqueIds = new LinkedHashSet<>();
        for (String raw : rawServerIds) {
            String trimmed = trimToEmpty(raw);
            if (trimmed.isEmpty()) {
                continue;
            }
            if (repository.findServerById(trimmed) == null) {
                throw new IllegalArgumentException("MCP 服务不存在：" + trimmed);
            }
            uniqueIds.add(trimmed);
        }
        List<RoleServerRow> rows = new ArrayList<>(uniqueIds.size());
        for (String serverId : uniqueIds) {
            rows.add(new RoleServerRow(UUID.randomUUID().toString(), roleId, serverId));
        }
        repository.replaceRoleServers(roleId, rows);
        bumpRevision(updatedBy);
        return findRoleView(roleId);
    }

    public RoleUsersView getRoleUsers(String roleId) {
        requireRole(roleId);
        List<String> usernames = repository.listRoleUsernames(roleId);
        return new RoleUsersView(roleId, usernames, usernames.size());
    }

    public RoleUserPageView pageRoleUsers(String roleId,
                                          String rawQuery,
                                          String rawMembership,
                                          Integer rawPage,
                                          Integer rawPageSize) {
        requireRole(roleId);
        String membership = validateMembership(rawMembership);
        String query = trimToEmpty(rawQuery);
        if (query.length() > MAX_SEARCH_QUERY_LENGTH) {
            throw new IllegalArgumentException("搜索关键词长度不能超过 " + MAX_SEARCH_QUERY_LENGTH + " 个字符");
        }
        int page = rawPage == null || rawPage.intValue() < 1 ? 1 : rawPage.intValue();
        int pageSize = rawPageSize == null ? DEFAULT_ROLE_USER_PAGE_SIZE : rawPageSize.intValue();
        if (pageSize < 1) {
            pageSize = 1;
        } else if (pageSize > MAX_ROLE_USER_PAGE_SIZE) {
            pageSize = MAX_ROLE_USER_PAGE_SIZE;
        }

        long total = repository.countRoleUsersPage(roleId, query, membership);
        int totalPages = total == 0L ? 0 : (int) ((total + pageSize - 1L) / pageSize);
        long offset = (long) (page - 1) * (long) pageSize;
        List<RoleUserPageRow> rows = (total == 0L || offset >= total || offset > Integer.MAX_VALUE)
                ? Collections.<RoleUserPageRow>emptyList()
                : repository.listRoleUsersPage(roleId, query, membership, pageSize, (int) offset);
        int memberCount = (MEMBERSHIP_ASSIGNED.equals(membership) && query.isEmpty())
                ? (int) total
                : repository.countRoleUsers(roleId);

        List<RoleUserItem> items = new ArrayList<>(rows.size());
        for (RoleUserPageRow row : rows) {
            items.add(new RoleUserItem(
                    row.getId(),
                    row.getUsername(),
                    row.getDisplayName() == null ? "" : row.getDisplayName(),
                    row.getDepartment() == null ? "" : row.getDepartment(),
                    row.getRole() == null ? "" : row.getRole(),
                    row.isAssigned(),
                    row.getAssignedAt()
            ));
        }
        return new RoleUserPageView(roleId, membership, query, items, total, page, pageSize, totalPages, memberCount);
    }

    @Transactional
    public RoleMembersMutationResult batchAddRoleUsers(String roleId,
                                                       RoleMembersBatchRequest input,
                                                       String updatedBy) {
        requireRole(roleId);
        if (input == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Set<String> uniqueUserIds = collectTrimmedNonEmpty(input.getUserIds());
        Set<String> uniqueUsernames = collectTrimmedNonEmpty(input.getUsernames());
        int rawTotal = uniqueUserIds.size() + uniqueUsernames.size();
        if (rawTotal == 0) {
            throw new IllegalArgumentException("请至少选择一名用户");
        }
        if (rawTotal > MAX_BATCH_ROLE_USERS) {
            throw new IllegalArgumentException("单次批量操作最多支持 " + MAX_BATCH_ROLE_USERS + " 名用户");
        }

        Set<String> targetUsernames = new LinkedHashSet<>();
        if (!uniqueUserIds.isEmpty()) {
            List<UserRow> foundUsers = repository.findUsersByIds(uniqueUserIds);
            Map<String, UserRow> userById = new HashMap<>(foundUsers.size());
            for (UserRow u : foundUsers) {
                userById.put(u.getId(), u);
            }
            for (String userId : uniqueUserIds) {
                UserRow matched = userById.get(userId);
                if (matched == null) {
                    throw new IllegalArgumentException("存在无效或不存在的用户 ID：" + userId);
                }
                targetUsernames.add(matched.getUsername());
            }
        }
        for (String username : uniqueUsernames) {
            if (username.length() > MAX_KEY_LENGTH || containsWhitespaceOrControl(username)) {
                throw new IllegalArgumentException("无效的员工账号：" + username);
            }
            targetUsernames.add(username);
        }

        long now = System.currentTimeMillis();
        List<RoleUserRow> rows = new ArrayList<>(targetUsernames.size());
        for (String username : targetUsernames) {
            rows.add(new RoleUserRow(UUID.randomUUID().toString(), roleId, username, now));
        }
        int added = repository.addRoleUsers(roleId, rows);
        int memberCount = repository.countRoleUsers(roleId);
        if (memberCount > MAX_ROLE_USERS) {
            throw new IllegalArgumentException("单角色分配员工数量不能超过 " + MAX_ROLE_USERS);
        }
        if (added > 0) {
            bumpRevision(updatedBy);
        }
        int skipped = Math.max(0, targetUsernames.size() - added);
        return new RoleMembersMutationResult(roleId, added, 0, skipped, memberCount, memberCount);
    }

    @Transactional
    public RoleMembersMutationResult batchRemoveRoleUsers(String roleId,
                                                          RoleMembersBatchRequest input,
                                                          String updatedBy) {
        requireRole(roleId);
        if (input == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        Set<String> uniqueUserIds = collectTrimmedNonEmpty(input.getUserIds());
        Set<String> uniqueUsernames = collectTrimmedNonEmpty(input.getUsernames());
        int rawTotal = uniqueUserIds.size() + uniqueUsernames.size();
        if (rawTotal == 0) {
            throw new IllegalArgumentException("请至少选择一名用户");
        }
        if (rawTotal > MAX_BATCH_ROLE_USERS) {
            throw new IllegalArgumentException("单次批量操作最多支持 " + MAX_BATCH_ROLE_USERS + " 名用户");
        }

        Set<String> targetUsernames = new LinkedHashSet<>();
        int unresolvedIds = 0;
        if (!uniqueUserIds.isEmpty()) {
            List<UserRow> foundUsers = repository.findUsersByIds(uniqueUserIds);
            Map<String, UserRow> userById = new HashMap<>(foundUsers.size());
            for (UserRow u : foundUsers) {
                userById.put(u.getId(), u);
            }
            for (String userId : uniqueUserIds) {
                UserRow matched = userById.get(userId);
                if (matched == null) {
                    unresolvedIds++;
                } else {
                    targetUsernames.add(matched.getUsername());
                }
            }
        }
        for (String username : uniqueUsernames) {
            if (username.length() > MAX_KEY_LENGTH || containsWhitespaceOrControl(username)) {
                throw new IllegalArgumentException("无效的员工账号：" + username);
            }
            targetUsernames.add(username);
        }

        int removed = targetUsernames.isEmpty() ? 0 : repository.removeRoleUsers(roleId, targetUsernames);
        if (removed > 0) {
            bumpRevision(updatedBy);
        }
        int memberCount = repository.countRoleUsers(roleId);
        int skipped = Math.max(0, (targetUsernames.size() - removed) + unresolvedIds);
        return new RoleMembersMutationResult(roleId, 0, removed, skipped, memberCount, memberCount);
    }

    @Transactional
    public RoleMembersMutationResult removeRoleUser(String roleId, String userIdOrUsername, String updatedBy) {
        requireRole(roleId);
        String target = trimToEmpty(userIdOrUsername);
        if (target.isEmpty()) {
            throw new IllegalArgumentException("用户标识不能为空");
        }
        UserRow found = repository.findUserById(target);
        String username = found != null ? found.getUsername() : target;
        int removed = repository.removeRoleUsers(roleId, Collections.singletonList(username));
        if (removed > 0) {
            bumpRevision(updatedBy);
        }
        int memberCount = repository.countRoleUsers(roleId);
        return new RoleMembersMutationResult(roleId, 0, removed, removed > 0 ? 0 : 1, memberCount, memberCount);
    }

    private static String validateMembership(String raw) {
        String value = trimToEmpty(raw).toLowerCase(Locale.ROOT);
        if (value.isEmpty()) {
            return MEMBERSHIP_UNASSIGNED;
        }
        if (MEMBERSHIP_UNASSIGNED.equals(value)
                || MEMBERSHIP_ASSIGNED.equals(value)
                || MEMBERSHIP_ALL.equals(value)) {
            return value;
        }
        throw new IllegalArgumentException("不支持的成员筛选类型：" + value);
    }

    private static Set<String> collectTrimmedNonEmpty(List<String> values) {
        Set<String> result = new LinkedHashSet<>();
        if (values == null) {
            return result;
        }
        for (String raw : values) {
            String trimmed = trimToEmpty(raw);
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    @Transactional
    public RoleUsersView replaceRoleUsers(String roleId, List<String> rawUsernames, String updatedBy) {
        requireRole(roleId);
        if (rawUsernames == null) {
            throw new IllegalArgumentException("usernames 不能为空");
        }
        if (rawUsernames.size() > MAX_ROLE_USERS) {
            throw new IllegalArgumentException("单角色分配员工数量不能超过 " + MAX_ROLE_USERS);
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : rawUsernames) {
            String username = trimToEmpty(raw);
            if (username.isEmpty()) {
                continue;
            }
            if (username.length() > MAX_KEY_LENGTH || containsWhitespaceOrControl(username)) {
                throw new IllegalArgumentException("无效的员工账号：" + username);
            }
            unique.add(username);
        }
        long now = System.currentTimeMillis();
        List<RoleUserRow> rows = new ArrayList<>(unique.size());
        for (String username : unique) {
            rows.add(new RoleUserRow(UUID.randomUUID().toString(), roleId, username, now));
        }
        repository.replaceRoleUsers(roleId, rows);
        bumpRevision(updatedBy);
        List<String> sorted = new ArrayList<>(unique);
        Collections.sort(sorted);
        return new RoleUsersView(roleId, sorted, sorted.size());
    }

    // ---- User directory search ----

    public List<UserDirectoryItem> searchUsers(String query, Integer rawLimit) {
        int limit = rawLimit == null ? DEFAULT_USER_SEARCH_LIMIT : rawLimit.intValue();
        if (limit < 1) {
            limit = 1;
        } else if (limit > MAX_USER_SEARCH_LIMIT) {
            limit = MAX_USER_SEARCH_LIMIT;
        }
        String q = trimToEmpty(query);
        List<UserRow> users = repository.searchUsers(q, limit);
        Map<String, List<String>> userToRoleIds = new HashMap<>();
        for (RoleUserRow link : repository.listAllRoleUsers()) {
            userToRoleIds.computeIfAbsent(link.getUsername(), k -> new ArrayList<String>()).add(link.getRoleId());
        }
        List<UserDirectoryItem> items = new ArrayList<>(users.size());
        for (UserRow user : users) {
            List<String> roleIds = userToRoleIds.getOrDefault(user.getUsername(), Collections.<String>emptyList());
            items.add(new UserDirectoryItem(
                    user.getId(),
                    user.getUsername(),
                    user.getDisplayName() == null ? "" : user.getDisplayName(),
                    user.getDepartment() == null ? "" : user.getDepartment(),
                    user.getRole(),
                    roleIds
            ));
        }
        return items;
    }

    // ---- Encryption helpers ----

    String encryptSecretMap(Map<String, String> secrets) {
        if (secrets == null || secrets.isEmpty()) {
            return null;
        }
        try {
            byte[] plaintext = json.writeValueAsBytes(secrets);
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            byte[] ciphertext = cipher.doFinal(plaintext);
            return Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(iv.length + ciphertext.length).put(iv).put(ciphertext).array());
        } catch (JsonProcessingException | GeneralSecurityException e) {
            throw new IllegalStateException("Cannot encrypt MCP server secrets", e);
        }
    }

    Map<String, String> decryptSecretMap(String encrypted) {
        if (encrypted == null || encrypted.trim().isEmpty()) {
            return new LinkedHashMap<>();
        }
        try {
            ByteBuffer encoded = ByteBuffer.wrap(Base64.getDecoder().decode(encrypted.trim()));
            if (encoded.remaining() <= IV_LENGTH) {
                throw new IllegalStateException("Corrupted MCP secret payload");
            }
            byte[] iv = new byte[IV_LENGTH];
            encoded.get(iv);
            byte[] ciphertext = new byte[encoded.remaining()];
            encoded.get(ciphertext);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey, new GCMParameterSpec(128, iv));
            byte[] plaintext = cipher.doFinal(ciphertext);
            Map<String, String> decoded = json.readValue(plaintext, new TypeReference<LinkedHashMap<String, String>>() {});
            return decoded == null ? new LinkedHashMap<String, String>() : decoded;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot decrypt MCP server secrets", e);
        }
    }

    // ---- Validation ----

    static String validateServerName(String raw) {
        String name = trimToEmpty(raw);
        if (!SERVER_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("MCP 服务标识必须为小写字母、数字、下划线或短横线，以字母或数字开头且不超过 32 字符");
        }
        return name;
    }

    static String validateRoleName(String raw) {
        String name = trimToEmpty(raw);
        if (!ROLE_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("角色标识必须为小写字母、数字、下划线或短横线，以字母或数字开头且不超过 64 字符");
        }
        return name;
    }

    static String validateDisplayName(String raw) {
        String name = trimToEmpty(raw);
        if (name.isEmpty() || name.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new IllegalArgumentException("显示名称不能为空且不能超过 " + MAX_DISPLAY_NAME_LENGTH + " 个字符");
        }
        return name;
    }

    static String validateDescription(String raw) {
        String desc = trimToEmpty(raw);
        if (desc.isEmpty()) {
            return null;
        }
        if (desc.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException("描述长度不能超过 " + MAX_DESCRIPTION_LENGTH + " 个字符");
        }
        return desc;
    }

    static String validateProtocolType(String raw) {
        String protocol = trimToEmpty(raw);
        if (protocol.isEmpty()) {
            return PROTOCOL_STREAMABLE_HTTP;
        }
        if (!PROTOCOL_STREAMABLE_HTTP.equals(protocol)) {
            throw new IllegalArgumentException("不支持的协议类型：" + protocol + "（当前仅支持 streamableHttp）");
        }
        return protocol;
    }

    static String validateAuthMode(String raw) {
        String mode = trimToEmpty(raw);
        if (mode.isEmpty()) {
            return AUTH_NONE;
        }
        if (!AUTH_NONE.equals(mode) && !AUTH_FIXED.equals(mode) && !AUTH_HUB_TOKEN.equals(mode)) {
            throw new IllegalArgumentException("不支持的鉴权方式：" + mode);
        }
        return mode;
    }

    static int validateTimeout(Integer raw) {
        if (raw == null) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        int val = raw.intValue();
        if (val < MIN_TIMEOUT_SECONDS || val > MAX_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException("超时时间必须在 " + MIN_TIMEOUT_SECONDS + " 到 " + MAX_TIMEOUT_SECONDS + " 秒之间");
        }
        return val;
    }

    static String validateEndpoint(String raw) {
        String endpoint = trimToEmpty(raw);
        if (endpoint.isEmpty() || endpoint.length() > MAX_ENDPOINT_LENGTH) {
            throw new IllegalArgumentException("上游地址不能为空且不能超过 " + MAX_ENDPOINT_LENGTH + " 个字符");
        }
        if (containsWhitespaceOrControl(endpoint) || endpoint.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("上游地址包含非法字符");
        }
        if (endpoint.indexOf('?') >= 0) {
            throw new IllegalArgumentException("上游地址不能包含 Query 参数（请将 ? 后的参数配置到加密 Query 参数中）");
        }
        if (endpoint.indexOf('#') >= 0) {
            throw new IllegalArgumentException("上游地址不能包含锚点片段 #");
        }
        URI uri;
        try {
            uri = new URI(endpoint);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("上游地址格式无效");
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("上游地址仅支持 http:// 或 https://");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("上游地址不允许包含用户信息（user:pass@）");
        }
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("上游地址不允许包含 Query 参数或锚点片段");
        }
        String host = uri.getHost();
        if (host == null || host.trim().isEmpty()) {
            throw new IllegalArgumentException("上游地址缺少有效主机名");
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            throw new IllegalArgumentException("上游地址端口不合法");
        }
        validateEndpointHost(host.trim());
        return endpoint;
    }

    private static void validateEndpointHost(String rawHost) {
        String host = rawHost.startsWith("[") && rawHost.endsWith("]")
                ? rawHost.substring(1, rawHost.length() - 1)
                : rawHost;
        String lower = host.toLowerCase(Locale.ROOT);
        if ("metadata.google.internal".equals(lower)) {
            throw new IllegalArgumentException("上游地址不允许指向云元数据地址");
        }
        // Reject integer / hex IPv4 obfuscations (e.g., 2852039166, 0xa9fea9fe).
        if (DIGITS_ONLY.matcher(lower).matches() || HEX_OR_OCTAL_INT.matcher(lower).matches()) {
            throw new IllegalArgumentException("上游地址主机名格式无效");
        }
        if (host.indexOf(':') >= 0) {
            // IPv6 literal: InetAddress.getByName does not perform DNS lookup for literals.
            try {
                InetAddress addr = InetAddress.getByName(host);
                if (isBlockedIpAddress(addr)) {
                    throw new IllegalArgumentException("上游地址不允许指向链路本地或 0.0.0.0/8 地址");
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalArgumentException("上游地址 IPv6 主机格式无效");
            }
            return;
        }
        int[] ipv4 = tryParseStrictIpv4(lower);
        if (ipv4 != null) {
            if (isBlockedIpv4Octets(ipv4[0], ipv4[1])) {
                throw new IllegalArgumentException("上游地址不允许指向链路本地（169.254.0.0/16）或 0.0.0.0/8 地址");
            }
            return;
        }
        // Reject dotted-numeric with leading zero/hex/octal octets (e.g., 0251.0376.0251.0376 or 169.254.43518).
        String[] labels = lower.split("\\.", -1);
        boolean allNumericLike = labels.length >= 2;
        for (String label : labels) {
            if (label.isEmpty()) {
                throw new IllegalArgumentException("上游地址主机名格式无效");
            }
            if (!(DIGITS_ONLY.matcher(label).matches() || HEX_OR_OCTAL_INT.matcher(label).matches())) {
                allNumericLike = false;
            }
        }
        if (allNumericLike) {
            throw new IllegalArgumentException("上游地址不允许使用非标准数字 IP 格式");
        }
    }

    static boolean isBlockedIpAddress(InetAddress address) {
        if (address == null) {
            return true;
        }
        if (address.isAnyLocalAddress() || address.isLinkLocalAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            return isBlockedIpv4Octets(bytes[0] & 0xFF, bytes[1] & 0xFF);
        }
        if (bytes.length == 16) {
            boolean ipv4Mapped = true;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) {
                    ipv4Mapped = false;
                    break;
                }
            }
            if (ipv4Mapped && (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF) {
                return isBlockedIpv4Octets(bytes[12] & 0xFF, bytes[13] & 0xFF);
            }
        }
        return false;
    }

    private static boolean isBlockedIpv4Octets(int first, int second) {
        return first == 0 || (first == 169 && second == 254);
    }

    private static int[] tryParseStrictIpv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3 || !DIGITS_ONLY.matcher(part).matches()) {
                return null;
            }
            if (part.length() > 1 && part.charAt(0) == '0') {
                return null;
            }
            int num = Integer.parseInt(part);
            if (num < 0 || num > 255) {
                return null;
            }
            octets[i] = num;
        }
        return octets;
    }

    static String validateHeaderKey(String raw) {
        String key = trimToEmpty(raw);
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH || !HEADER_KEY_PATTERN.matcher(key).matches()) {
            throw new IllegalArgumentException("Header 名称格式无效：" + key);
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if (FORBIDDEN_HEADERS.contains(lower) || lower.startsWith("proxy-") || lower.startsWith("x-forwarded-")) {
            throw new IllegalArgumentException("禁止配置受保护或逐跳 Header：" + key);
        }
        return key;
    }

    static String validateQueryKey(String raw) {
        String key = trimToEmpty(raw);
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH || containsWhitespaceOrControl(key)
                || key.indexOf('=') >= 0 || key.indexOf('&') >= 0
                || key.indexOf('?') >= 0 || key.indexOf('#') >= 0) {
            throw new IllegalArgumentException("Query 参数名格式无效：" + key);
        }
        return key;
    }

    static List<HubTokenBinding> validateHubTokenBindings(String authMode, List<HubTokenBinding> raw) {
        if (!AUTH_HUB_TOKEN.equals(authMode)) {
            return Collections.emptyList();
        }
        if (raw == null) {
            return Collections.singletonList(new HubTokenBinding("header", "Authorization", "bearer"));
        }
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("hub-token 鉴权模式至少需要配置一条 Token 绑定规则");
        }
        if (raw.size() > MAX_HUB_TOKEN_BINDINGS) {
            throw new IllegalArgumentException("Token 绑定规则数量不能超过 " + MAX_HUB_TOKEN_BINDINGS);
        }
        Set<String> seen = new HashSet<>();
        List<HubTokenBinding> normalized = new ArrayList<>(raw.size());
        for (HubTokenBinding item : raw) {
            if (item == null) {
                throw new IllegalArgumentException("Token 绑定规则不能为空");
            }
            String target = trimToEmpty(item.getTarget());
            if (!"header".equals(target) && !"query".equals(target)) {
                throw new IllegalArgumentException("Token 绑定目标仅支持 header 或 query：" + target);
            }
            String key = "header".equals(target) ? validateHeaderKey(item.getKey()) : validateQueryKey(item.getKey());
            String format = trimToEmpty(item.getFormat());
            if (format.isEmpty()) {
                format = "bearer";
            }
            if (!"bearer".equals(format) && !"raw".equals(format)) {
                throw new IllegalArgumentException("Token 注入格式仅支持 bearer 或 raw：" + format);
            }
            String dedupeKey = target + ":" + ("header".equals(target) ? key.toLowerCase(Locale.ROOT) : key);
            if (!seen.add(dedupeKey)) {
                throw new IllegalArgumentException("Token 绑定规则存在重复项：" + target + " " + key);
            }
            normalized.add(new HubTokenBinding(target, key, format));
        }
        return normalized;
    }

    private String[] resolveUpdatedSecrets(String existingEncrypted,
                                           String existingKeysJson,
                                           Map<String, String> input,
                                           Boolean clearFlag,
                                           boolean isHeader) {
        if (Boolean.TRUE.equals(clearFlag)) {
            return new String[]{null, encodeStringList(Collections.<String>emptyList())};
        }
        Map<String, String> existingMap;
        try {
            existingMap = decryptSecretMap(existingEncrypted);
        } catch (IllegalStateException e) {
            if (input == null) {
                return new String[]{existingEncrypted, existingKeysJson};
            }
            for (String value : input.values()) {
                if (value == null || value.trim().isEmpty()) {
                    throw new IllegalArgumentException(
                            (isHeader ? "原有请求头" : "原有查询参数") + "无法使用当前密钥解密，请重新填写完整值或清空后保存");
                }
            }
            existingMap = Collections.emptyMap();
        }
        Map<String, String> merged = mergeSecretMap(existingMap, input, clearFlag, isHeader, false);
        return new String[]{encryptSecretMap(merged), encodeStringList(new ArrayList<>(merged.keySet()))};
    }

    private static Map<String, String> mergeSecretMap(Map<String, String> existing,
                                                      Map<String, String> input,
                                                      Boolean clearFlag,
                                                      boolean isHeader,
                                                      boolean isCreate) {
        if (Boolean.TRUE.equals(clearFlag)) {
            return new LinkedHashMap<>();
        }
        if (input == null) {
            return isCreate ? new LinkedHashMap<String, String>() : new LinkedHashMap<>(existing);
        }
        if (input.size() > MAX_MAP_ENTRIES) {
            throw new IllegalArgumentException((isHeader ? "Header" : "Query") + " 参数数量不能超过 " + MAX_MAP_ENTRIES);
        }
        Map<String, String> existingLookup = new HashMap<>();
        if (existing != null) {
            for (Map.Entry<String, String> entry : existing.entrySet()) {
                String norm = isHeader ? entry.getKey().toLowerCase(Locale.ROOT) : entry.getKey();
                existingLookup.put(norm, entry.getValue());
            }
        }
        Map<String, String> merged = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, String> entry : input.entrySet()) {
            String key = isHeader ? validateHeaderKey(entry.getKey()) : validateQueryKey(entry.getKey());
            String norm = isHeader ? key.toLowerCase(Locale.ROOT) : key;
            if (!seen.add(norm)) {
                throw new IllegalArgumentException((isHeader ? "Header" : "Query") + " 存在重复键：" + key);
            }
            String value = entry.getValue();
            if (value == null) {
                if (!isCreate && existingLookup.containsKey(norm)) {
                    merged.put(key, existingLookup.get(norm));
                } else {
                    throw new IllegalArgumentException((isHeader ? "Header" : "Query") + " 值不能为空：" + key);
                }
            } else {
                String trimmed = value.trim();
                if (trimmed.isEmpty()) {
                    throw new IllegalArgumentException((isHeader ? "Header" : "Query") + " 值不能为空：" + key);
                }
                if (trimmed.length() > MAX_VALUE_LENGTH || containsHeaderUnsafeControl(trimmed)) {
                    throw new IllegalArgumentException((isHeader ? "Header" : "Query") + " 值包含非法控制字符或超长：" + key);
                }
                merged.put(key, trimmed);
            }
        }
        return merged;
    }

    // ---- Internal helpers ----

    private SettingsRow loadOrSeedSettings() {
        SettingsRow row = repository.findSettings();
        if (row != null) {
            return row;
        }
        SettingsRow initial = new SettingsRow("0", "system", 0L);
        repository.seedSettingsIfAbsent(initial);
        SettingsRow after = repository.findSettings();
        return after != null ? after : initial;
    }

    private void bumpRevision(String updatedBy) {
        SettingsRow current = loadOrSeedSettings();
        long now = System.currentTimeMillis();
        String revision = nextRevision(current.getRevision(), now);
        repository.upsertSettings(new SettingsRow(revision, updatedBy, now));
    }

    private static String nextRevision(String previous, long now) {
        long candidate = now;
        if (previous != null) {
            try {
                long prevNum = Long.parseLong(previous.trim());
                if (prevNum >= candidate) {
                    candidate = prevNum + 1L;
                }
            } catch (NumberFormatException ignored) {
                // Non-numeric revision replaced with monotonic epoch ms.
            }
        }
        return String.valueOf(candidate);
    }

    private ServerRow requireServer(String id) {
        ServerRow row = id == null ? null : repository.findServerById(id.trim());
        if (row == null) {
            throw new NotFoundException("MCP 服务不存在");
        }
        return row;
    }

    private RoleRow requireRole(String id) {
        RoleRow row = id == null ? null : repository.findRoleById(id.trim());
        if (row == null) {
            throw new NotFoundException("MCP 角色不存在");
        }
        return row;
    }

    private RoleAdminView findRoleView(String roleId) {
        for (RoleAdminView view : listRoles()) {
            if (roleId.equals(view.getId())) {
                return view;
            }
        }
        throw new NotFoundException("MCP 角色不存在");
    }

    private Map<String, Integer> countRolesByServer() {
        Map<String, Integer> counts = new HashMap<>();
        for (RoleServerRow link : repository.listAllRoleServers()) {
            Integer prev = counts.get(link.getServerId());
            counts.put(link.getServerId(), prev == null ? 1 : prev.intValue() + 1);
        }
        return counts;
    }

    private ServerAdminView toServerAdminView(ServerRow row, int roleCount) {
        List<String> headerKeys = decodeStringList(row.getHeaderKeysJson());
        List<String> queryKeys = decodeStringList(row.getQueryKeysJson());
        boolean hasSecrets = !headerKeys.isEmpty() || !queryKeys.isEmpty();
        return new ServerAdminView(
                row.getId(),
                row.getName(),
                row.getDisplayName(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.getProtocolType(),
                row.getEndpoint(),
                row.getAuthMode(),
                headerKeys,
                queryKeys,
                hasSecrets,
                decodeBindings(row.getHubTokenBindingsJson()),
                row.getTimeoutSeconds(),
                row.isEnabled(),
                roleCount,
                row.getCreatedAt(),
                row.getUpdatedAt()
        );
    }

    private ClientServerView toClientServerView(ServerRow row, List<String> rawRoles) {
        Map<String, String> headers = decryptSecretMap(row.getEncryptedHeaders());
        Map<String, String> query = decryptSecretMap(row.getEncryptedQuery());
        List<HubTokenBinding> bindings = AUTH_HUB_TOKEN.equals(row.getAuthMode())
                ? decodeBindings(row.getHubTokenBindingsJson())
                : Collections.<HubTokenBinding>emptyList();
        return new ClientServerView(
                row.getName(),
                row.getDisplayName(),
                row.getDescription() == null ? "" : row.getDescription(),
                row.getProtocolType(),
                row.getEndpoint(),
                row.getAuthMode(),
                headers,
                query,
                bindings,
                row.getTimeoutSeconds(),
                normalizeClientRoleNames(rawRoles)
        );
    }

    private static List<String> normalizeClientRoleNames(List<String> rawRoles) {
        if (rawRoles == null || rawRoles.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> sorted = new TreeSet<>(Comparator.naturalOrder());
        for (String role : rawRoles) {
            String normalized = trimToEmpty(role).toLowerCase(Locale.ROOT);
            if (!normalized.isEmpty()) {
                sorted.add(normalized);
            }
        }
        return sorted.isEmpty() ? Collections.<String>emptyList() : new ArrayList<>(sorted);
    }

    private String encodeStringList(List<String> values) {
        try {
            return json.writeValueAsString(values == null ? Collections.emptyList() : values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize MCP key list", e);
        }
    }

    private List<String> decodeStringList(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            List<String> parsed = json.readValue(raw, new TypeReference<List<String>>() {});
            return parsed == null ? Collections.<String>emptyList() : parsed;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private String encodeBindings(List<HubTokenBinding> bindings) {
        try {
            return json.writeValueAsString(bindings == null ? Collections.emptyList() : bindings);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize MCP hub token bindings", e);
        }
    }

    private List<HubTokenBinding> decodeBindings(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            List<HubTokenBinding> parsed = json.readValue(raw, new TypeReference<List<HubTokenBinding>>() {});
            return parsed == null ? Collections.<HubTokenBinding>emptyList() : parsed;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private static void removeHeaderIgnoreCase(Map<String, String> headers, String targetKey) {
        String existingKey = null;
        for (String key : headers.keySet()) {
            if (key.equalsIgnoreCase(targetKey)) {
                existingKey = key;
                break;
            }
        }
        if (existingKey != null) {
            headers.remove(existingKey);
        }
    }

    private static void addEncodedSecrets(Set<String> target, Iterable<String> values) {
        for (String value : values) {
            addEncodedSecret(target, value);
        }
    }

    private static void addEncodedSecret(Set<String> target, String value) {
        if (value == null || value.trim().length() < 4) {
            return;
        }
        try {
            String encoded = URLEncoder.encode(value.trim(), "UTF-8");
            if (!encoded.equals(value.trim())) {
                target.add(encoded);
            }
        } catch (Exception ignored) {
            // UTF-8 is always supported.
        }
    }

    private static boolean containsWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsHeaderUnsafeControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || (c < 0x20 && c != '\t') || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    public static class ConflictException extends RuntimeException {
        public ConflictException(String message) {
            super(message);
        }
    }
}
