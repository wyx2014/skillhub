package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.service.IService;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.SkillAuthManifest;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.SkillVersionFile;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.security.ScanReport;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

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

    /** Resolves canonical skillName (stored -> SKILL.md frontmatter name -> slug) and caches it on the entity. */
    String resolveSkillName(Skills skill);

    /** Approves a skill for public listing after re-verifying admin role, scan risk, and public name/slug uniqueness. */
    void approveSkill(AuthUser user, String skillId, boolean acknowledgeRisk);

    /** Approves a skill and, when {@code approveAuthGrant} is true, approves its latest version's pending hub-token grant. */
    void approveSkill(AuthUser user, String skillId, boolean acknowledgeRisk, boolean approveAuthGrant);

    /** Revokes a version's token auth grant and bumps the skill auth policy revision. Admin-only. */
    AuthGrantRevokeResult revokeAuthGrant(AuthUser user, String versionId);

    /** Builds a signed attestation string iff skill and version are active and approved with an auth manifest. */
    String buildAuthAttestation(Skills skill, SkillVersion version);

    /** Verifies a batch of installed skill versions (max 100) for desktop runtime trust decisions. */
    Map<String, VerifyVersionResult> verifySkillAuthVersions(AuthUser user, List<VerifyVersionItem> versions);

    /** Lists active skill versions that have approved or revoked auth grants for admin governance. */
    List<AuthGrantVersionSummary> listAuthGrantVersions(AuthUser user);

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
    class AuthGrantRevokeResult {
        private String versionId;
        private String skillId;
        private String version;
        private String authGrantStatus;
        private String policyRevision;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class VerifyVersionItem {
        private String versionId;
        private String fingerprint;
    }

    @Data
    @AllArgsConstructor
    class VerifyVersionResult {
        private boolean valid;
        private String authGrantStatus;
        private SkillAuthManifest authManifest;
        private boolean fingerprintMatches;
        private boolean skillApproved;
        private String authAttestation;
    }

    @Data
    @AllArgsConstructor
    class AuthGrantVersionSummary {
        private String versionId;
        private String skillId;
        private String slug;
        private String skillName;
        private String displayName;
        private String ownerHandle;
        private String version;
        private String approvalStatus;
        private String authGrantStatus;
        private SkillAuthManifest authManifest;
        private String authApprovedBy;
        private Long authApprovedAt;
        private Long createdAt;
    }
}
