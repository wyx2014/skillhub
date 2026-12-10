package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.dto.McpDto.ProbeResult;
import com.tpcoworkhub.dto.McpDto.RoleAdminView;
import com.tpcoworkhub.dto.McpDto.RoleMembersBatchRequest;
import com.tpcoworkhub.dto.McpDto.RoleMembersMutationResult;
import com.tpcoworkhub.dto.McpDto.RoleServersUpdateRequest;
import com.tpcoworkhub.dto.McpDto.RoleUpsertRequest;
import com.tpcoworkhub.dto.McpDto.RoleUserPageView;
import com.tpcoworkhub.dto.McpDto.RoleUsersUpdateRequest;
import com.tpcoworkhub.dto.McpDto.RoleUsersView;
import com.tpcoworkhub.dto.McpDto.ServerAdminView;
import com.tpcoworkhub.dto.McpDto.ServerUpsertRequest;
import com.tpcoworkhub.dto.McpDto.SettingsView;
import com.tpcoworkhub.dto.McpDto.UserDirectoryItem;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.McpManagementService;
import com.tpcoworkhub.service.UsersService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.util.List;

/**
 * Admin endpoints for MCP server management, role permissions, and connectivity testing.
 */
@RestController
@RequestMapping("/tpcoworkapi/admin/mcp")
public class McpAdminController {

    private final UsersService users;
    private final McpManagementService mcpService;

    public McpAdminController(UsersService users, McpManagementService mcpService) {
        this.users = users;
        this.mcpService = mcpService;
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping("/settings")
    public ResponseEntity<Result<SettingsView>> getSettings(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return ok(mcpService.getSettings());
    }

    @GetMapping("/servers")
    public ResponseEntity<Result<List<ServerAdminView>>> listServers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return ok(mcpService.listServers());
    }

    @PostMapping("/servers")
    public ResponseEntity<Result<ServerAdminView>> createServer(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) ServerUpsertRequest input) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.createServer(input, admin.getUsername()));
        } catch (McpManagementService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PutMapping("/servers/{id}")
    public ResponseEntity<Result<ServerAdminView>> updateServer(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) ServerUpsertRequest input) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.updateServer(id, input, admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (McpManagementService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/servers/{id}")
    public ResponseEntity<Result<Void>> deleteServer(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        Users admin = requireAdmin(principal);
        try {
            mcpService.deleteServer(id, admin.getUsername());
            return ok(null);
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @PostMapping("/servers/{id}/test")
    public ResponseEntity<Result<ProbeResult>> testServer(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        requireAdmin(principal);
        String callerToken = extractBearerToken(authorization);
        try {
            return ok(mcpService.testServer(id, callerToken));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @GetMapping("/roles")
    public ResponseEntity<Result<List<RoleAdminView>>> listRoles(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return ok(mcpService.listRoles());
    }

    @PostMapping("/roles")
    public ResponseEntity<Result<RoleAdminView>> createRole(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) RoleUpsertRequest input) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.createRole(input, admin.getUsername()));
        } catch (McpManagementService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PutMapping("/roles/{id}")
    public ResponseEntity<Result<RoleAdminView>> updateRole(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) RoleUpsertRequest input) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.updateRole(id, input, admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (McpManagementService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/roles/{id}")
    public ResponseEntity<Result<Void>> deleteRole(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        Users admin = requireAdmin(principal);
        try {
            mcpService.deleteRole(id, admin.getUsername());
            return ok(null);
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @PutMapping("/roles/{id}/servers")
    public ResponseEntity<Result<RoleAdminView>> replaceRoleServers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) RoleServersUpdateRequest input) {
        Users admin = requireAdmin(principal);
        if (input == null || input.getServerIds() == null) {
            return error(HttpStatus.BAD_REQUEST, "serverIds 不能为空");
        }
        try {
            return ok(mcpService.replaceRoleServers(id, input.getServerIds(), admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/roles/{id}/candidates")
    public ResponseEntity<Result<RoleUserPageView>> listRoleCandidates(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestParam(value = "q", required = false, defaultValue = "") String q,
            @RequestParam(value = "page", required = false, defaultValue = "1") Integer page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "20") Integer pageSize,
            @RequestParam(value = "membership", required = false) String membership,
            @RequestParam(value = "filter", required = false) String filter) {
        requireAdmin(principal);
        String effectiveMembership = resolveMembership(membership, filter, McpManagementService.MEMBERSHIP_UNASSIGNED);
        try {
            return ok(mcpService.pageRoleUsers(id, q, effectiveMembership, page, pageSize));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/roles/{id}/members")
    public ResponseEntity<Result<RoleUserPageView>> listRoleMembers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestParam(value = "q", required = false, defaultValue = "") String q,
            @RequestParam(value = "page", required = false, defaultValue = "1") Integer page,
            @RequestParam(value = "pageSize", required = false, defaultValue = "20") Integer pageSize,
            @RequestParam(value = "membership", required = false) String membership,
            @RequestParam(value = "filter", required = false) String filter) {
        requireAdmin(principal);
        String effectiveMembership = resolveMembership(membership, filter, McpManagementService.MEMBERSHIP_ASSIGNED);
        try {
            return ok(mcpService.pageRoleUsers(id, q, effectiveMembership, page, pageSize));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/roles/{id}/members/batch-add")
    public ResponseEntity<Result<RoleMembersMutationResult>> batchAddRoleMembers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) RoleMembersBatchRequest input) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.batchAddRoleUsers(id, input, admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/roles/{id}/members/batch-remove")
    public ResponseEntity<Result<RoleMembersMutationResult>> batchRemoveRoleMembers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) RoleMembersBatchRequest input) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.batchRemoveRoleUsers(id, input, admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/roles/{id}/members/{userId}")
    public ResponseEntity<Result<RoleMembersMutationResult>> removeRoleMember(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @PathVariable String userId) {
        Users admin = requireAdmin(principal);
        try {
            return ok(mcpService.removeRoleUser(id, userId, admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/roles/{id}/users")
    public ResponseEntity<Result<RoleUsersView>> getRoleUsers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        requireAdmin(principal);
        try {
            return ok(mcpService.getRoleUsers(id));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @PutMapping("/roles/{id}/users")
    public ResponseEntity<Result<RoleUsersView>> replaceRoleUsers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) RoleUsersUpdateRequest input) {
        Users admin = requireAdmin(principal);
        if (input == null || input.getUsernames() == null) {
            return error(HttpStatus.BAD_REQUEST, "usernames 不能为空");
        }
        try {
            return ok(mcpService.replaceRoleUsers(id, input.getUsernames(), admin.getUsername()));
        } catch (McpManagementService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/users")
    public ResponseEntity<Result<List<UserDirectoryItem>>> searchUsers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(value = "q", required = false, defaultValue = "") String q,
            @RequestParam(value = "limit", required = false, defaultValue = "100") Integer limit) {
        requireAdmin(principal);
        return ok(mcpService.searchUsers(q, limit));
    }

    private static String resolveMembership(String membership, String filter, String defaultValue) {
        if (membership != null && !membership.trim().isEmpty()) {
            return membership.trim();
        }
        if (filter != null && !filter.trim().isEmpty()) {
            return filter.trim();
        }
        return defaultValue;
    }

    private Users requireAdmin(AuthUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        Users current = users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return current;
    }

    private static String extractBearerToken(String authorization) {
        if (authorization == null) {
            return null;
        }
        if (authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authorization.substring(7).trim();
            return token.isEmpty() ? null : token;
        }
        return null;
    }

    private static <T> ResponseEntity<Result<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(data));
    }

    private static <T> ResponseEntity<Result<T>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Result.<T>error(status.value(), message));
    }
}
