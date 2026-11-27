package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.NewApiClientConfigService;
import com.tpcoworkhub.service.ClientModelConfiguration;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.UsersService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;

@RestController
public class ClientConfigController {
    private final UsersService users;
    private final NewApiClientConfigService configs;
    private final FallbackModelService fallback;
    private final ClientPresenceService presence;

    public ClientConfigController(UsersService users, NewApiClientConfigService configs, FallbackModelService fallback) {
        this(users, configs, fallback, null);
    }

    @Autowired
    public ClientConfigController(UsersService users, NewApiClientConfigService configs,
                                  FallbackModelService fallback, ClientPresenceService presence) {
        this.users = users;
        this.configs = configs;
        this.fallback = fallback;
        this.presence = presence;
    }

    @GetMapping({"/tpcoworkapi/client-config", "/api/v1/client-config"})
    public ResponseEntity<ClientModelConfiguration> configuration(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal, HttpServletRequest request) {
        Users user = users.getById(principal.getId());
        if (user == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore()).build();
        if (presence != null) {
            presence.touchFromClientConfig(user, request);
        }
        ClientModelConfiguration backup = fallback.configuration(user);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(backup == null ? configs.configuration(user) : backup);
    }
}
