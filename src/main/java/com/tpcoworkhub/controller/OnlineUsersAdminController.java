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

import javax.servlet.http.HttpServletResponse;

@RestController
@RequestMapping("/tpcoworkapi/admin/online-users")
@RequiredArgsConstructor
public class OnlineUsersAdminController {
    private final ClientPresenceService presence;
    private final UsersService users;

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public Result<ClientPresenceService.OnlineDashboard> dashboard(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "") String platform,
            @RequestParam(defaultValue = "") String version) {
        requireAdmin(principal);
        if (search.trim().length() > 200 || platform.trim().length() > 64 || version.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return Result.success(presence.dashboard(search, platform, version));
    }

    private void requireAdmin(AuthUser principal) {
        Users current = users.getById(principal.getId());
        if (current == null || !"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
