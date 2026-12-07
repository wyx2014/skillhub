package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.dto.SkillAuthPolicyDto;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.SkillAuthPolicyService;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.util.List;

/**
 * Admin endpoints for enterprise Skill Auth target allowlist policy and version auth grant revocation.
 */
@RestController
@RequestMapping("/tpcoworkapi/admin/skill-auth")
public class SkillAuthAdminController {
    private final UsersService users;
    private final SkillAuthPolicyService policyService;
    private final SkillsService skillsService;

    public SkillAuthAdminController(UsersService users, SkillAuthPolicyService policyService,
                                    SkillsService skillsService) {
        this.users = users;
        this.policyService = policyService;
        this.skillsService = skillsService;
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping("/policy")
    public Result<SkillAuthPolicyDto.AdminPolicyResponse> readPolicy(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return Result.success(policyService.getAdminPolicy());
    }

    @PutMapping("/policy")
    public ResponseEntity<Result<SkillAuthPolicyDto.AdminPolicyResponse>> savePolicy(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) SkillAuthPolicyDto.PolicyUpdateRequest input) {
        Users admin = requireAdmin(principal);
        if (input == null || input.getTargets() == null) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(Result.<SkillAuthPolicyDto.AdminPolicyResponse>error(400, "targets 不能为空"));
        }
        try {
            SkillAuthPolicyDto.AdminPolicyResponse saved = policyService.savePolicy(input.getTargets(), admin.getId());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(saved));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(Result.<SkillAuthPolicyDto.AdminPolicyResponse>error(400, e.getMessage()));
        }
    }

    @GetMapping("/versions")
    public Result<List<SkillsService.AuthGrantVersionSummary>> listAuthVersions(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal) {
        requireAdmin(principal);
        return Result.success(skillsService.listAuthGrantVersions(principal));
    }

    @PostMapping("/versions/{versionId}/revoke")
    public ResponseEntity<Result<SkillsService.AuthGrantRevokeResult>> revokeVersionAuthGrant(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String versionId) {
        requireAdmin(principal);
        try {
            SkillsService.AuthGrantRevokeResult result = skillsService.revokeAuthGrant(principal, versionId);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(result));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                    .body(Result.<SkillsService.AuthGrantRevokeResult>error(403, e.getMessage()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(Result.<SkillsService.AuthGrantRevokeResult>error(400, e.getMessage()));
        }
    }

    private Users requireAdmin(AuthUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        Users current = users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return current;
    }
}
