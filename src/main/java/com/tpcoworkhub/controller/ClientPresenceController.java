package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.UsersService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

@RestController
@RequestMapping("/tpcoworkapi/client")
@RequiredArgsConstructor
public class ClientPresenceController {
    private final ClientPresenceService presence;
    private final UsersService users;

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @PostMapping("/heartbeat")
    public Result<ClientPresenceService.HeartbeatAck> heartbeat(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) ClientPresenceService.HeartbeatRequest body,
            HttpServletRequest request) {
        Users current = requireExistingUser(principal);
        try {
            AuthUser resolved = new AuthUser(current.getId(), current.getUsername(), current.getRole());
            return Result.success(presence.heartbeat(resolved, body, request));
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }
    }

    @PostMapping("/offline")
    public Result<Void> offline(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) ClientPresenceService.OfflineRequest body) {
        Users current = requireExistingUser(principal);
        try {
            AuthUser resolved = new AuthUser(current.getId(), current.getUsername(), current.getRole());
            presence.markOffline(resolved, body);
            return Result.success();
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }
    }

    private Users requireExistingUser(AuthUser principal) {
        Users current = users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        return current;
    }
}
