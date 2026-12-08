package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.dto.McpDto;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.NewApiClientConfigService;
import com.tpcoworkhub.service.ClientModelConfiguration;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.McpManagementService;
import com.tpcoworkhub.service.SkillAuthPolicyService;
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
    private final SkillAuthPolicyService skillAuthPolicy;
    private final McpManagementService mcpService;

    public ClientConfigController(UsersService users, NewApiClientConfigService configs, FallbackModelService fallback) {
        this(users, configs, fallback, null, null, null);
    }

    public ClientConfigController(UsersService users, NewApiClientConfigService configs,
                                  FallbackModelService fallback, ClientPresenceService presence) {
        this(users, configs, fallback, presence, null, null);
    }

    public ClientConfigController(UsersService users, NewApiClientConfigService configs,
                                  FallbackModelService fallback,
                                  ClientPresenceService presence,
                                  SkillAuthPolicyService skillAuthPolicy) {
        this(users, configs, fallback, presence, skillAuthPolicy, null);
    }

    @Autowired
    public ClientConfigController(UsersService users, NewApiClientConfigService configs,
                                  FallbackModelService fallback,
                                  @Autowired(required = false) ClientPresenceService presence,
                                  @Autowired(required = false) SkillAuthPolicyService skillAuthPolicy,
                                  @Autowired(required = false) McpManagementService mcpService) {
        this.users = users;
        this.configs = configs;
        this.fallback = fallback;
        this.presence = presence;
        this.skillAuthPolicy = skillAuthPolicy;
        this.mcpService = mcpService;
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
        ClientModelConfiguration configuration = backup == null ? configs.configuration(user) : backup;
        if (configuration != null) {
            if (skillAuthPolicy != null) {
                configuration.setSkillAuth(skillAuthPolicy.clientView());
            }
            if (mcpService != null) {
                McpDto.ClientConfigHint mcpHint = mcpService.clientConfigHint();
                configuration.setMcpManaged(mcpHint.isManaged());
                configuration.setMcpRevision(mcpHint.getRevision());
            }
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(configuration);
    }
}
