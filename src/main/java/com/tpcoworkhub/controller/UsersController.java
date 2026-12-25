package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.DesktopHandoffCodeService;
import com.tpcoworkhub.auth.LoginPasswordEncryption;
import com.tpcoworkhub.auth.LoginResponse;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.config.RequestTraceFilter;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.util.Optional;

@RestController
@RequestMapping("/tpcoworkapi/users")
public class UsersController {

    @Autowired
    private UsersService usersService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private DesktopHandoffCodeService desktopHandoffCodeService;

    @Data
    public static class LoginRequest {
        private String username;
        private String passwordHash;
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@RequestBody LoginRequest request,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest httpRequest) {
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
            RequestTraceFilter.bindAuthenticatedUser(httpRequest, user.getId());
            return Result.success(tokenService.issueSession(user));
        }
        return Result.error(401, "用户名或密码错误");
    }

    @Data
    public static class RefreshRequest {
        private String refreshToken;
    }

    @PostMapping("/refresh")
    public Result<LoginResponse> refresh(@RequestBody RefreshRequest request, HttpServletRequest httpRequest) {
        AuthUser principal = tokenService.verifyRefresh(request.getRefreshToken());
        Users user = principal != null ? usersService.getById(principal.getId()) : null;
        if (user == null) {
            return Result.error(401, "刷新凭证无效或已过期");
        }
        RequestTraceFilter.bindAuthenticatedUser(httpRequest, user.getId());
        return Result.success(tokenService.issueSession(user));
    }

    public static class DesktopHandoffCodeResponse {
        private final String code;
        private final long expiresIn;

        public DesktopHandoffCodeResponse(String code, long expiresIn) {
            this.code = code;
            this.expiresIn = expiresIn;
        }

        public String getCode() {
            return code;
        }

        public long getExpiresIn() {
            return expiresIn;
        }

        @Override
        public String toString() {
            return "DesktopHandoffCodeResponse{expiresIn=" + expiresIn + "}";
        }
    }

    public static class DesktopHandoffExchangeRequest {
        private String code;

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }

        @Override
        public String toString() {
            return "DesktopHandoffExchangeRequest{redacted}";
        }
    }

    public static class DesktopHandoffExchangeResponse {
        private final String accessToken;

        public DesktopHandoffExchangeResponse(String accessToken) {
            this.accessToken = accessToken;
        }

        public String getAccessToken() {
            return accessToken;
        }

        @Override
        public String toString() {
            return "DesktopHandoffExchangeResponse{redacted}";
        }
    }

    public static class DesktopHandoffStatusResponse {
        private final String status;

        public DesktopHandoffStatusResponse(String status) {
            this.status = status;
        }

        public String getStatus() {
            return status;
        }

        @Override
        public String toString() {
            return "DesktopHandoffStatusResponse{status=" + status + "}";
        }
    }

    /**
     * Issues a short-lived single-use handoff code storing the caller's raw Bearer accessToken verbatim
     * for desktop protocol login (`dsh://auth?code=...`). Protected by AuthInterceptor and DB user check.
     */
    @PostMapping("/desktop-handoff-code")
    public ResponseEntity<Result<DesktopHandoffCodeResponse>> createDesktopHandoffCode(
            @RequestAttribute(value = AuthInterceptor.AUTH_USER_ATTR, required = false) AuthUser principal,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        String accessToken = extractBearerToken(authorization);
        if (accessToken == null) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        AuthUser authenticated = principal != null ? principal : tokenService.verify(accessToken);
        if (authenticated == null) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        Users dbUser = usersService.getById(authenticated.getId());
        if (dbUser == null) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        try {
            DesktopHandoffCodeService.IssuedCode issued =
                    desktopHandoffCodeService.issue(dbUser.getId(), accessToken);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Result.success(new DesktopHandoffCodeResponse(issued.getCode(), issued.getExpiresIn())));
        } catch (DesktopHandoffCodeService.CapacityExceededException e) {
            return noStoreError(HttpStatus.SERVICE_UNAVAILABLE, "当前登录请求过多，请稍后重试");
        }
    }

    /**
     * Exchanges a single-use handoff code for the original raw accessToken.
     * Intentionally excluded from AuthInterceptor because the desktop Host is not signed in yet.
     */
    @PostMapping("/desktop-handoff-exchange")
    public ResponseEntity<Result<DesktopHandoffExchangeResponse>> exchangeDesktopHandoffCode(
            @RequestBody(required = false) DesktopHandoffExchangeRequest request) {
        String code = request == null ? null : request.getCode();
        if (!DesktopHandoffCodeService.isValidCodeFormat(code)) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "授权码无效或已过期");
        }
        Optional<String> accessToken = desktopHandoffCodeService.exchange(code);
        if (!accessToken.isPresent()) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "授权码无效或已过期");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(new DesktopHandoffExchangeResponse(accessToken.get())));
    }

    /**
     * Queries the lifecycle status ("pending", "completed", or "expired") of a handoff code
     * issued by the currently authenticated user. Always returns HTTP 200 for authenticated users
     * so portal polling does not trigger global HTTP error interceptors on expired/unknown codes.
     */
    @GetMapping("/desktop-handoff-status")
    public ResponseEntity<Result<DesktopHandoffStatusResponse>> getDesktopHandoffStatus(
            @RequestAttribute(value = AuthInterceptor.AUTH_USER_ATTR, required = false) AuthUser principal,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "code", required = false) String code) {
        AuthUser authenticated = principal;
        if (authenticated == null) {
            String accessToken = extractBearerToken(authorization);
            if (accessToken != null) {
                authenticated = tokenService.verify(accessToken);
            }
        }
        if (authenticated == null) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        Users dbUser = usersService.getById(authenticated.getId());
        if (dbUser == null) {
            return noStoreError(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        }
        DesktopHandoffCodeService.HandoffStatus status =
                desktopHandoffCodeService.queryStatus(code, dbUser.getId());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(Result.success(new DesktopHandoffStatusResponse(status.getValue())));
    }

    private static String extractBearerToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        String token = authorization.substring(7);
        return token.trim().isEmpty() ? null : token;
    }

    private static <T> ResponseEntity<Result<T>> noStoreError(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(Result.<T>error(status.value(), message));
    }
}
