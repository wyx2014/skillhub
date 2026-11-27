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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/tpcoworkapi/users")
public class UsersController {

    @Autowired
    private UsersService usersService;

    @Autowired
    private TokenService tokenService;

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
