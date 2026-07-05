package com.prompthub.controller;

import com.prompthub.auth.TokenService;
import com.prompthub.common.Result;
import com.prompthub.entity.Users;
import com.prompthub.service.UsersService;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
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

    @Data
    @AllArgsConstructor
    public static class LoginResponse {
        private String token;
        private Users user;
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@RequestBody LoginRequest request) {
        Users user = usersService.login(request.getUsername(), request.getPasswordHash());
        if (user != null) {
            user.setPasswordHash(null);
            return Result.success(new LoginResponse(tokenService.issue(user), user));
        }
        return Result.error(401, "用户名或密码错误");
    }
}
