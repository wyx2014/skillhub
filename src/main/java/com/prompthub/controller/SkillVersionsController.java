package com.prompthub.controller;

import com.prompthub.auth.AuthInterceptor;
import com.prompthub.auth.AuthUser;
import com.prompthub.common.Result;
import com.prompthub.service.SkillsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;

@RestController
@RequestMapping("/api/skill-versions")
public class SkillVersionsController {

    @Autowired
    private SkillsService skillsService;

    @GetMapping("/files")
    public Result<SkillsService.FileContent> file(
            @RequestParam String versionId,
            @RequestParam String path,
            HttpServletRequest request) {
        try {
            AuthUser user = (AuthUser) request.getAttribute(AuthInterceptor.AUTH_USER_ATTR);
            return Result.success(skillsService.fileContent(user, versionId, path));
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error(404, e.getMessage());
        }
    }
}
