package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.service.SkillsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletRequest;
import java.util.List;

@RestController
@RequestMapping("/tpcoworkapi/skills")
public class SkillsController {

    @Autowired
    private SkillsService skillsService;

    /**
     * 分页查询skills
     */
    @GetMapping
    public Result<IPage<Skills>> page(
            @RequestParam(required = false) String ownerUserId,
            @RequestParam(defaultValue = "1") Integer pageNum,
            @RequestParam(defaultValue = "10") Integer pageSize,
            HttpServletRequest request) {
        AuthUser user = currentUser(request);
        if (ownerUserId == null || ownerUserId.trim().isEmpty()) {
            ownerUserId = user.getId();
        }
        if (!user.getId().equals(ownerUserId)) {
            return Result.error(403, "无权访问该用户的技能");
        }
        IPage<Skills> page = skillsService.pageByOwnerUserId(ownerUserId, pageNum, pageSize);
        return Result.success(page);
    }

    @GetMapping("/{id}")
    public Result<SkillsService.SkillDetail> detail(@PathVariable String id, HttpServletRequest request) {
        try {
            return Result.success(skillsService.detail(currentUser(request), id));
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error(404, e.getMessage());
        }
    }

    @PostMapping(value = "/publish", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<SkillsService.PublishResult> publish(
            @RequestParam(required = false) String skillId,
            @RequestParam(required = false) String ownerHandle,
            @RequestParam(required = false) String slug,
            @RequestParam String displayName,
            @RequestParam(required = false) String summary,
            @RequestParam(defaultValue = "1.0.0") String version,
            @RequestParam(defaultValue = "") String changelog,
            @RequestParam(required = false) String visibility,
            @RequestParam(defaultValue = "general") String category,
            @RequestParam(defaultValue = "") String tags,
            @RequestParam(defaultValue = "false") boolean preserveExistingFiles,
            @RequestParam("files") MultipartFile[] files,
            HttpServletRequest request) {
        SkillsService.PublishRequest publishRequest = new SkillsService.PublishRequest();
        publishRequest.setSkillId(skillId);
        publishRequest.setOwnerHandle(ownerHandle);
        publishRequest.setSlug(slug);
        publishRequest.setDisplayName(displayName);
        publishRequest.setSummary(summary);
        publishRequest.setVersion(version);
        publishRequest.setChangelog(changelog);
        publishRequest.setVisibility(visibility);
        publishRequest.setCategory(category);
        publishRequest.setTags(tags);
        publishRequest.setPreserveExistingFiles(preserveExistingFiles);
        try {
            return Result.success(skillsService.publish(currentUser(request), publishRequest, files));
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }
    }

    @GetMapping("/{id}/versions")
    public Result<List<com.tpcoworkhub.entity.SkillVersion>> versions(@PathVariable String id, HttpServletRequest request) {
        try {
            return Result.success(skillsService.versions(currentUser(request), id));
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        } catch (IllegalArgumentException e) {
            return Result.error(404, e.getMessage());
        }
    }

    /**
     * 新增skill
     */
    @PostMapping
    public Result<Skills> add(@RequestBody Skills skills, HttpServletRequest request) {
        AuthUser user = currentUser(request);
        if (skills.getOwnerUserId() != null && !user.getId().equals(skills.getOwnerUserId())) {
            return Result.error(403, "无权为该用户创建技能");
        }
        skills.setOwnerUserId(user.getId());
        boolean success = skillsService.addSkill(skills);
        if (success) {
            return Result.success(skills);
        }
        return Result.error("新增失败");
    }

    /**
     * 修改skill
     */
    @PutMapping
    public Result<Void> update(@RequestBody Skills skills, HttpServletRequest request) {
        AuthUser user = currentUser(request);
        Skills existing = skillsService.getById(skills.getId());
        if (existing == null || !user.getId().equals(existing.getOwnerUserId())) {
            return Result.error(403, "无权修改该技能");
        }
        skills.setOwnerUserId(user.getId());
        boolean success = skillsService.updateSkill(skills);
        if (success) {
            return Result.success();
        }
        return Result.error("修改失败");
    }

    /**
     * 删除skill
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable String id, HttpServletRequest request) {
        try {
            if (!skillsService.softDelete(currentUser(request), id)) {
                return Result.error("删除失败");
            }
            return Result.success();
        } catch (SecurityException e) {
            return Result.error(403, e.getMessage());
        }
    }

    private AuthUser currentUser(HttpServletRequest request) {
        return (AuthUser) request.getAttribute(AuthInterceptor.AUTH_USER_ATTR);
    }
}
