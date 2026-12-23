package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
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

    @Autowired(required = false)
    private UsersService usersService;

    /**
     * 公开热门技能榜单（匿名可读，绝不混入私有或未过审技能）
     */
    @GetMapping("/popular")
    public Result<SkillsService.PopularSkillsResponse> popular(
            @RequestParam(value = "limit", required = false) String limit) {
        return Result.success(skillsService.listPopularSkills(parsePopularLimit(limit)));
    }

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
     * 新增skill（仅接受受控元数据字段，禁止覆盖审核、安全扫描及内置标志等受保护字段）
     */
    @PostMapping
    public Result<Skills> add(@RequestBody SkillMetadataRequest input, HttpServletRequest request) {
        AuthUser user = currentUser(request);
        if (input == null) {
            return Result.error(400, "请求体不能为空");
        }
        if (input.getOwnerUserId() != null && !user.getId().equals(input.getOwnerUserId())) {
            return Result.error(403, "无权为该用户创建技能");
        }
        String displayName = trimToNull(input.getDisplayName() != null ? input.getDisplayName() : input.getName());
        if (displayName == null) {
            return Result.error(400, "名称不能为空");
        }
        if (displayName.length() > 128) {
            return Result.error(400, "名称不能超过 128 个字符");
        }
        String summary = trimToNull(input.getSummary() != null ? input.getSummary() : input.getDescription());
        if (summary != null && summary.length() > 512) {
            return Result.error(400, "简介不能超过 512 个字符");
        }
        String category = trimToNull(input.getCategory());
        if (category != null && category.length() > 128) {
            return Result.error(400, "分类不能超过 128 个字符");
        }
        String tags = trimToNull(input.getTags());
        if (tags != null && tags.length() > 128) {
            return Result.error(400, "标签总长度不能超过 128 个字符");
        }
        String visibility;
        try {
            visibility = normalizeVisibility(input.getVisibility(), "private");
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }

        long now = System.currentTimeMillis();
        Skills entity = new Skills();
        entity.setOwnerUserId(user.getId());
        entity.setName(displayName);
        entity.setDisplayName(displayName);
        entity.setSummary(summary);
        entity.setDescription(summary);
        entity.setCategory(category == null ? "general" : category);
        entity.setTags(tags);
        entity.setVisibility(visibility);
        entity.setApprovalStatus("pending");
        entity.setFeatured(0L);
        entity.setIsBuiltin(0L);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        boolean success = skillsService.addSkill(entity);
        if (success) {
            return Result.success(entity);
        }
        return Result.error("新增失败");
    }

    /**
     * 修改skill（仅允许更新受控元数据白名单字段，完整保留数据库中的审核与安全状态字段）
     */
    @PutMapping
    public Result<Void> update(@RequestBody SkillMetadataRequest input, HttpServletRequest request) {
        AuthUser user = currentUser(request);
        if (input == null || trimToNull(input.getId()) == null) {
            return Result.error(400, "id 不能为空");
        }
        Skills existing = skillsService.getById(input.getId());
        boolean isAdmin = isCurrentAdmin(user);
        if (existing == null || existing.getDeletedAt() != null
                || (!user.getId().equals(existing.getOwnerUserId()) && !isAdmin)) {
            return Result.error(403, "无权修改该技能");
        }

        Skills patch = new Skills();
        patch.setId(existing.getId());
        if (input.getDisplayName() != null || input.getName() != null) {
            String displayName = trimToNull(input.getDisplayName() != null ? input.getDisplayName() : input.getName());
            if (displayName == null || displayName.length() > 128) {
                return Result.error(400, "名称不能为空且不能超过 128 个字符");
            }
            patch.setDisplayName(displayName);
            patch.setName(displayName);
        }
        if (input.getSummary() != null || input.getDescription() != null) {
            String summary = trimToNull(input.getSummary() != null ? input.getSummary() : input.getDescription());
            if (summary != null && summary.length() > 512) {
                return Result.error(400, "简介不能超过 512 个字符");
            }
            patch.setSummary(summary == null ? "" : summary);
            patch.setDescription(summary == null ? "" : summary);
        }
        if (input.getCategory() != null) {
            String category = trimToNull(input.getCategory());
            if (category == null || category.length() > 128) {
                return Result.error(400, "分类不能为空且不能超过 128 个字符");
            }
            patch.setCategory(category);
        }
        if (input.getTags() != null) {
            String tags = input.getTags().trim();
            if (tags.length() > 128) {
                return Result.error(400, "标签总长度不能超过 128 个字符");
            }
            patch.setTags(tags);
        }
        if (input.getVisibility() != null) {
            String visibility;
            try {
                visibility = normalizeVisibility(input.getVisibility(), null);
            } catch (IllegalArgumentException e) {
                return Result.error(400, e.getMessage());
            }
            patch.setVisibility(visibility);
            if (!isAdmin && "public".equals(visibility) && !"public".equalsIgnoreCase(existing.getVisibility())) {
                patch.setApprovalStatus("pending");
                patch.setRejectionReason("");
            }
        }
        patch.setUpdatedAt(System.currentTimeMillis());

        boolean success = skillsService.updateSkill(patch);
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

    private boolean isCurrentAdmin(AuthUser user) {
        if (user == null || user.getId() == null || usersService == null) {
            return false;
        }
        Users dbUser = usersService.getById(user.getId());
        return dbUser != null && "admin".equalsIgnoreCase(dbUser.getRole());
    }

    private static String normalizeVisibility(String raw, String defaultValue) {
        String trimmed = trimToNull(raw);
        if (trimmed == null) {
            if (defaultValue != null) {
                return defaultValue;
            }
            throw new IllegalArgumentException("visibility 仅支持 public 或 private");
        }
        if ("public".equalsIgnoreCase(trimmed)) {
            return "public";
        }
        if ("private".equalsIgnoreCase(trimmed)) {
            return "private";
        }
        throw new IllegalArgumentException("visibility 仅支持 public 或 private");
    }

    static int parsePopularLimit(String rawLimit) {
        if (rawLimit == null) {
            return SkillsService.DEFAULT_POPULAR_LIMIT;
        }
        String trimmed = rawLimit.trim();
        if (trimmed.isEmpty()) {
            return SkillsService.DEFAULT_POPULAR_LIMIT;
        }
        try {
            int parsed = Integer.parseInt(trimmed);
            if (parsed <= 0) {
                return SkillsService.DEFAULT_POPULAR_LIMIT;
            }
            return Math.min(parsed, SkillsService.MAX_POPULAR_LIMIT);
        } catch (NumberFormatException e) {
            return SkillsService.DEFAULT_POPULAR_LIMIT;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private AuthUser currentUser(HttpServletRequest request) {
        return (AuthUser) request.getAttribute(AuthInterceptor.AUTH_USER_ATTR);
    }

    /** Allowlisted metadata payload for legacy CRUD endpoints; drops privileged fields such as approvalStatus/featured/isBuiltin. */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SkillMetadataRequest {
        private String id;
        private String ownerUserId;
        private String displayName;
        private String name;
        private String summary;
        private String description;
        private String category;
        private String tags;
        private String visibility;
    }
}
