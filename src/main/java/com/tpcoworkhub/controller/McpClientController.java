package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.dto.McpDto.MyServersResponse;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.McpManagementService;
import com.tpcoworkhub.service.UsersService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Authenticated desktop client endpoint returning the caller's authorized MCP servers.
 */
@RestController
@RequestMapping("/tpcoworkapi/mcp")
public class McpClientController {

    private final UsersService users;
    private final McpManagementService mcpService;

    public McpClientController(UsersService users, McpManagementService mcpService) {
        this.users = users;
        this.mcpService = mcpService;
    }

    @GetMapping("/my-servers")
    public ResponseEntity<Result<MyServersResponse>> myServers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        Users current = principal == null ? null : users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(mcpService.myServers(current)));
    }
}
