package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.FallbackChatRelay;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.UsersService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/tpcoworkapi")
public class FallbackModelController {
    private final UsersService users;
    private final FallbackModelService fallback;
    private final FallbackChatRelay relay;

    public FallbackModelController(UsersService users, FallbackModelService fallback, FallbackChatRelay relay) {
        this.users = users;
        this.fallback = fallback;
        this.relay = relay;
    }

    @GetMapping("/admin/model-fallback")
    public ResponseEntity<FallbackModelService.Settings> read(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(fallback.settings());
    }

    @PutMapping("/admin/model-fallback")
    public ResponseEntity<FallbackModelService.Settings> save(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody FallbackModelService.Update input) {
        requireAdmin(principal);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(fallback.save(input));
    }

    @PostMapping("/admin/model-fallback/models")
    public ResponseEntity<Map<String, List<String>>> discover(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody FallbackModelService.DiscoveryInput input) {
        requireAdmin(principal);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Collections.singletonMap("models", relay.listModels(input)));
    }

    @GetMapping("/model-fallback/status")
    public ResponseEntity<Map<String, String>> status(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireUser(principal);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Collections.singletonMap("revision", fallback.activeRevision()));
    }

    private Users requireUser(AuthUser principal) {
        Users user = users.getById(principal.getId());
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return user;
    }

    private void requireAdmin(AuthUser principal) {
        if (!"admin".equalsIgnoreCase(requireUser(principal).getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
