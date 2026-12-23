package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.dto.WebSearchDto.ErrorResponse;
import com.tpcoworkhub.dto.WebSearchDto.SearchRequest;
import com.tpcoworkhub.dto.WebSearchDto.SearchResponse;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import com.tpcoworkhub.service.WebSearchProxyService;
import com.tpcoworkhub.service.WebSearchProxyService.WebSearchException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated desktop client endpoint proxying web search without exposing provider details. */
@RestController
@RequestMapping("/tpcoworkapi/web-search")
public class WebSearchController {
    private final UsersService users;
    private final WebSearchProxyService proxyService;

    public WebSearchController(UsersService users, WebSearchProxyService proxyService) {
        this.users = users;
        this.proxyService = proxyService;
    }

    @PostMapping
    public ResponseEntity<SearchResponse> search(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) SearchRequest request) {
        Users current = principal == null ? null : users.getById(principal.getId());
        if (current == null) {
            throw new WebSearchException(HttpStatus.UNAUTHORIZED,
                    "UNAUTHORIZED", "登录状态已失效，请重新登录后再试。");
        }
        SearchResponse response = proxyService.search(current.getId(), request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    @ExceptionHandler(WebSearchException.class)
    public ResponseEntity<ErrorResponse> handleWebSearchError(WebSearchException error) {
        return ResponseEntity.status(error.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(new ErrorResponse(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException error) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .cacheControl(CacheControl.noStore())
                .body(new ErrorResponse("INVALID_REQUEST", "搜索内容不能为空。"));
    }
}
