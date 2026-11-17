package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.NewApiClientConfigService;
import com.tpcoworkhub.service.ClientModelConfiguration;
import com.tpcoworkhub.service.UsersService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class ClientConfigController {
    private final UsersService users;
    private final NewApiClientConfigService configs;

    public ClientConfigController(UsersService users, NewApiClientConfigService configs) {
        this.users = users;
        this.configs = configs;
    }

    @GetMapping({"/tpcoworkapi/client-config", "/api/v1/client-config"})
    public ResponseEntity<ClientModelConfiguration> configuration(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        Users user = users.getById(principal.getId());
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore()).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(configs.configuration(user));
    }
}
