package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.service.IService;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.SkillVersionFile;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.security.ScanReport;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface SkillsService extends IService<Skills> {

    int DEFAULT_POPULAR_LIMIT = 10;
    int MAX_POPULAR_LIMIT = 50;

    /**
     * Lists top publicly approved, non-deleted, versioned skills ordered by download_count DESC, updated_at DESC, id ASC.
     * Shared across all callers (anonymous, regular, admin) from a short-lived Top-50 cache.
     */
    PopularSkillsResponse listPopularSkills(int limit);

    /** Evicts the shared popular skills snapshot cache (and again after transaction commit when active). */
    void invalidatePopularCache();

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

    /** Resolves canonical skillName (stored -> SKILL.md frontmatter name -> slug) and caches it on the entity. */
    String resolveSkillName(Skills skill);

    /** Approves a skill for public listing after re-verifying admin role, scan risk, and public name/slug uniqueness. */
    void approveSkill(AuthUser user, String skillId, boolean acknowledgeRisk);

    // ------------------------------------------------------------ 版本管理

    /**
     * 撤回（软删除）一个版本。仅作者和管理员可操作；不能撤回仅剩的版本。
     * 若撤回的是当前版本，则自动切换到剩余版本中版本号最高的一个。版本号永久占用，不可复用。
     */
    VersionChange withdrawVersion(AuthUser user, String versionId);

    /** 将指定历史版本设为当前版本（回滚）。仅作者和管理员可操作。 */
    VersionChange setCurrentVersion(AuthUser user, String versionId);

    /** 按文件 sha256 对比同一技能的两个版本。 */
    VersionDiff diffVersions(AuthUser user, String fromVersionId, String toVersionId);

    // ------------------------------------------------------------ 安全扫描

    /** 读取版本的安全扫描报告；若尚未扫描或规则已升级，则先扫描并保存。 */
    ScanReport scanReport(AuthUser user, String versionId);

    /** 强制重新扫描一个版本。仅作者和管理员可操作。 */
    ScanReport rescanVersion(AuthUser user, String versionId);

    /** 重新扫描所有未撤回的版本，返回扫描的版本数。仅管理员可操作。 */
    int rescanAll(AuthUser user);

    /** 内部使用（无权限校验）：确保版本已用当前规则扫描，返回最新的版本记录。 */
    SkillVersion ensureScanned(String versionId);

    @Data
    @AllArgsConstructor
    class VersionChange {
        private String skillId;
        private String currentVersionId;
        private String currentVersion;
        private String approvalStatus;
    }

    @Data
    @AllArgsConstructor
    class VersionRef {
        private String id;
        private String version;
    }

    @Data
    @AllArgsConstructor
    class FileChange {
        private String path;
        private Long fromSize;
        private Long toSize;
    }

    @Data
    @AllArgsConstructor
    class VersionDiff {
        private VersionRef from;
        private VersionRef to;
        private List<FileMeta> added;
        private List<FileMeta> removed;
        private List<FileChange> modified;
        private Integer unchangedCount;
    }

    @Data
    class PublishRequest {
        private String skillId;
        private String ownerHandle;
        private String slug;
        private String displayName;
        private String summary;
        private String version;
        private String changelog;
        private String visibility;
        private String category;
        private String tags;
        private String approvalStatus;
        private boolean preserveExistingFiles;
    }

    @Data
    @AllArgsConstructor
    class PublishResult {
        private String status;
        private String skillId;
        private String versionId;
        private String fingerprint;
        private Integer fileCount;
        private String safetyLevel;
        private Integer safetyScore;
        private String skillName;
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

    @Data
    @AllArgsConstructor
    class PopularSkillsResponse {
        private List<PopularSkillItem> items;
    }

    @JsonPropertyOrder({
            "_id", "id", "slug", "skillName", "displayName", "summary", "description",
            "categories", "tags", "version", "latestVersionId", "downloadCount",
            "safetyLevel", "visibility", "approvalStatus", "updatedAt", "ownerHandle"
    })
    class PopularSkillItem {
        private final String id;
        private final String slug;
        private final String skillName;
        private final String displayName;
        private final String summary;
        private final String description;
        private final List<String> categories;
        private final List<String> tags;
        private final String version;
        private final String latestVersionId;
        private final long downloadCount;
        private final String safetyLevel;
        private final String visibility;
        private final String approvalStatus;
        private final Long updatedAt;
        private final String ownerHandle;

        public PopularSkillItem(
                String id,
                String slug,
                String skillName,
                String displayName,
                String summary,
                String description,
                List<String> categories,
                List<String> tags,
                String version,
                String latestVersionId,
                long downloadCount,
                String safetyLevel,
                String visibility,
                String approvalStatus,
                Long updatedAt,
                String ownerHandle) {
            this.id = id;
            this.slug = slug;
            this.skillName = skillName;
            this.displayName = displayName;
            this.summary = summary;
            this.description = description;
            this.categories = categories;
            this.tags = tags;
            this.version = version;
            this.latestVersionId = latestVersionId;
            this.downloadCount = downloadCount;
            this.safetyLevel = safetyLevel;
            this.visibility = visibility;
            this.approvalStatus = approvalStatus;
            this.updatedAt = updatedAt;
            this.ownerHandle = ownerHandle;
        }

        @JsonProperty("_id")
        public String getUnderscoreId() {
            return id;
        }

        @JsonProperty("id")
        public String getId() {
            return id;
        }

        public String getSlug() {
            return slug;
        }

        public String getSkillName() {
            return skillName;
        }

        public String getDisplayName() {
            return displayName;
        }

        public String getSummary() {
            return summary;
        }

        public String getDescription() {
            return description;
        }

        public List<String> getCategories() {
            return categories;
        }

        public List<String> getTags() {
            return tags;
        }

        public String getVersion() {
            return version;
        }

        public String getLatestVersionId() {
            return latestVersionId;
        }

        public long getDownloadCount() {
            return downloadCount;
        }

        public String getSafetyLevel() {
            return safetyLevel;
        }

        public String getVisibility() {
            return visibility;
        }

        public String getApprovalStatus() {
            return approvalStatus;
        }

        public Long getUpdatedAt() {
            return updatedAt;
        }

        public String getOwnerHandle() {
            return ownerHandle;
        }
    }
}
