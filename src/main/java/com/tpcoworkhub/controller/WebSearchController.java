package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.dto.WebSearchDto.ClientConfigResponse;
import com.tpcoworkhub.dto.WebSearchDto.ErrorResponse;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import com.tpcoworkhub.service.WebSearchSettingsService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated desktop client endpoint delivering web search provider configuration into memory. */
@RestController
@RequestMapping("/tpcoworkapi/web-search")
public class WebSearchController {
    public static final String NO_STORE_CACHE_CONTROL = "no-store, no-cache, must-revalidate";
    public static final String PRAGMA_NO_CACHE = "no-cache";

    private final UsersService users;
    private final WebSearchSettingsService settingsService;

    public WebSearchController(UsersService users, WebSearchSettingsService settingsService) {
        this.users = users;
        this.settingsService = settingsService;
    }

    @GetMapping("/config")
    public ResponseEntity<?> config(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        Users current = principal == null ? null : users.getById(principal.getId());
        if (current == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.CACHE_CONTROL, NO_STORE_CACHE_CONTROL)
                    .header(HttpHeaders.PRAGMA, PRAGMA_NO_CACHE)
                    .body(new ErrorResponse("UNAUTHORIZED", "登录状态已失效，请重新登录后再试。"));
        }
        ClientConfigResponse response = settingsService.getClientConfig();
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE_CACHE_CONTROL)
                .header(HttpHeaders.PRAGMA, PRAGMA_NO_CACHE)
                .body(response);
    }
}
