package com.tpcoworkhub.controller;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Authenticated desktop client endpoint for verifying installed skill version fingerprints and auth grants.
 */
@RestController
@RequestMapping("/tpcoworkapi/skill-auth")
public class SkillAuthController {
    private final UsersService users;
    private final SkillsService skillsService;

    public SkillAuthController(UsersService users, SkillsService skillsService) {
        this.users = users;
        this.skillsService = skillsService;
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @PostMapping("/verify")
    public ResponseEntity<Result<Map<String, Object>>> verify(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) VerifyRequest input) {
        Users current = principal == null ? null : users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (input == null || input.getVersions() == null) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(Result.<Map<String, Object>>error(400, "versions 不能为空"));
        }
        try {
            Map<String, SkillsService.VerifyVersionResult> results =
                    skillsService.verifySkillAuthVersions(principal, input.getVersions());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(Result.success(Collections.<String, Object>singletonMap("results", results)));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore())
                    .body(Result.<Map<String, Object>>error(401, e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(Result.<Map<String, Object>>error(400, e.getMessage()));
        }
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class VerifyRequest {
        private List<SkillsService.VerifyVersionItem> versions;
    }
}
