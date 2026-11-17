package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.LoginResponse;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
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
    public Result<LoginResponse> login(@RequestBody LoginRequest request) {
        Users user = usersService.login(request.getUsername(), request.getPasswordHash());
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
