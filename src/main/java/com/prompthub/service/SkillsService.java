package com.prompthub.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.service.IService;
import com.prompthub.auth.AuthUser;
import com.prompthub.entity.SkillVersion;
import com.prompthub.entity.SkillVersionFile;
import com.prompthub.entity.Skills;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface SkillsService extends IService<Skills> {

    /**
     * 分页查询skills
     * @param ownerUserId 所有者用户ID
     * @param pageNum 页码
     * @param pageSize 每页大小
     * @return 分页结果
     */
    IPage<Skills> pageByOwnerUserId(String ownerUserId, Integer pageNum, Integer pageSize);

    /**
     * 新增skill
     * @param skills skill实体
     * @return 新增结果
     */
    boolean addSkill(Skills skills);

    /**
     * 修改skill
     * @param skills skill实体
     * @return 修改结果
     */
    boolean updateSkill(Skills skills);

    PublishResult publish(AuthUser user, PublishRequest request, MultipartFile[] files);

    SkillDetail detail(AuthUser user, String id);

    List<SkillVersion> versions(AuthUser user, String skillId);

    FileContent fileContent(AuthUser user, String versionId, String path);

    boolean softDelete(AuthUser user, String id);
    
    void repairSummaries();

    @Data
    class PublishRequest {
        private String slug;
        private String displayName;
        private String version;
        private String changelog;
        private String visibility;
        private String category;
        private String tags;
        private String approvalStatus;
    }

    @Data
    @AllArgsConstructor
    class PublishResult {
        private String status;
        private String skillId;
        private String versionId;
        private String fingerprint;
        private Integer fileCount;
    }

    @Data
    @AllArgsConstructor
    class SkillDetail {
        private Skills skill;
        private SkillVersion latestVersion;
        private List<FileMeta> files;
    }

    @Data
    @AllArgsConstructor
    class FileMeta {
        private String path;
        private Long size;
        private String sha256;
        private String contentType;
    }

    @Data
    @AllArgsConstructor
    class FileContent {
        private String path;
        private Long size;
        private String sha256;
        private String contentType;
        private String content;
    }
}
