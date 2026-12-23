package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.dto.WebSearchDto.AdminSettingsUpdate;
import com.tpcoworkhub.dto.WebSearchDto.AdminSettingsView;
import com.tpcoworkhub.dto.WebSearchDto.ErrorResponse;
import com.tpcoworkhub.dto.WebSearchDto.TestRequest;
import com.tpcoworkhub.dto.WebSearchDto.TestResponse;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import com.tpcoworkhub.service.WebSearchProxyService;
import com.tpcoworkhub.service.WebSearchSettingsService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Admin endpoints for configuring web search providers and running connectivity probes. */
@RestController
@RequestMapping("/tpcoworkapi/admin/web-search")
public class WebSearchAdminController {
    private final UsersService users;
    private final WebSearchSettingsService settingsService;
    private final WebSearchProxyService proxyService;

    public WebSearchAdminController(UsersService users,
                                    WebSearchSettingsService settingsService,
                                    WebSearchProxyService proxyService) {
        this.users = users;
        this.settingsService = settingsService;
        this.proxyService = proxyService;
    }

    @GetMapping
    public ResponseEntity<AdminSettingsView> read(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.getAdminSettings());
    }

    @PutMapping
    public ResponseEntity<AdminSettingsView> save(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody AdminSettingsUpdate input) {
        Users admin = requireAdmin(principal);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(settingsService.saveSettings(input, admin.getUsername()));
    }

    @PostMapping("/test")
    public ResponseEntity<TestResponse> test(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody TestRequest input) {
        requireAdmin(principal);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(proxyService.testConnectivity(input));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorResponse> handleStatusError(ResponseStatusException error) {
        String code = error.getStatus() == HttpStatus.FORBIDDEN ? "FORBIDDEN"
                : error.getStatus() == HttpStatus.UNAUTHORIZED ? "UNAUTHORIZED"
                : "INVALID_REQUEST";
        String message = error.getReason() == null ? "请求无法处理，请检查配置。" : error.getReason();
        return ResponseEntity.status(error.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(new ErrorResponse(code, message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException error) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .cacheControl(CacheControl.noStore())
                .body(new ErrorResponse("INVALID_REQUEST", "请求格式无效，请检查填写内容。"));
    }

    private Users requireAdmin(AuthUser principal) {
        Users user = principal == null ? null : users.getById(principal.getId());
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "登录状态已失效，请重新登录后再试。");
        }
        if (!"admin".equalsIgnoreCase(user.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限访问此功能。");
        }
        return user;
    }
}
