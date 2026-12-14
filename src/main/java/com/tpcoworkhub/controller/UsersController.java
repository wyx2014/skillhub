package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.LoginResponse;
import com.tpcoworkhub.auth.LoginPasswordEncryption;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/tpcoworkapi/users")
public class UsersController {

    @Autowired
    private UsersService usersService;

    @Autowired
    private TokenService tokenService;

    @Value("${tpcoworkhub.auth.desktop-sso-url:}")
    private String desktopSsoUrl = "";

    @GetMapping("/desktop-auth-config")
    public ResponseEntity<Result<Map<String, String>>> desktopAuthConfig() {
        String resolved = normalizeDesktopSsoUrl(desktopSsoUrl);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(Collections.singletonMap("desktopSsoUrl", resolved)));
    }

    /**
     * Normalizes optional external desktop SSO portal override.
     * Blank or "auto" defers to frontend hostname matching; "off" or "local" forces local login;
     * otherwise only http(s) URLs with a host and without embedded credentials are accepted.
     */
    static String normalizeDesktopSsoUrl(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim();
        if (value.isEmpty() || "auto".equalsIgnoreCase(value)) {
            return "";
        }
        if ("off".equalsIgnoreCase(value) || "local".equalsIgnoreCase(value)) {
            return value.toLowerCase(Locale.ROOT);
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x1F || ch == 0x7F) {
                return "";
            }
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
                return "";
            }
            if (uri.getHost() == null || uri.getHost().isEmpty() || uri.getRawUserInfo() != null) {
                return "";
            }
            return value;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    @Data
    public static class LoginRequest {
        private String username;
        private String passwordHash;
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@RequestBody LoginRequest request,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        String password = request.getPasswordHash();
        // Existing desktop clients without Basic authentication retain their original login contract.
        if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            if (!LoginPasswordEncryption.BASIC_AUTH.equals(authorization)) {
                return Result.error(401, "用户名或密码错误");
            }
            try {
                password = LoginPasswordEncryption.decrypt(password);
            } catch (IllegalArgumentException e) {
                return Result.error(401, "用户名或密码错误");
            }
        }
        Users user = usersService.login(request.getUsername(), password);
        if (user != null) {
            return Result.success(tokenService.issueSession(user));
        }
        return Result.error(401, "用户名或密码错误");
    }

    @Data
    public static class RefreshRequest {
        private String refreshToken;
    }

    @PostMapping("/refresh")
    public Result<LoginResponse> refresh(@RequestBody RefreshRequest request) {
        AuthUser principal = tokenService.verifyRefresh(request.getRefreshToken());
        Users user = principal != null ? usersService.getById(principal.getId()) : null;
        if (user == null) {
            return Result.error(401, "刷新凭证无效或已过期");
        }
        return Result.success(tokenService.issueSession(user));
    }
}
