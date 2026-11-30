package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("skills")
public class Skills {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String ownerUserId;

    private String slug;

    private String skillName;

    private String displayName;

    private String summary;

    private String latestVersionId;

    private String visibility;

    private String name;

    private String description;

    private String content;

    private String mcpConfig;

    private String protocolType;

    private String version;

    private String author;

    private String tags;

    private Long isFavorite;

    private String sourceUrl;

    private String sourceId;

    private String sourceLabel;

    private String sourceBranch;

    private String sourceDirectory;

    private String canonicalSkillPath;

    private String localRepoPath;

    private String directoryFingerprint;

    private String iconUrl;

    private String iconEmoji;

    private String iconBackground;

    private String category;

    private Long isBuiltin;

    private String registrySlug;

    private String contentUrl;

    private String installedContentHash;

    private String installedVersion;

    private Long installedAt;

    private Long updatedFromStoreAt;

    private String prerequisites;

    private String compatibility;

    private String originalTags;

    private String safetyLevel;

    private Long safetyScore;

    private String safetyReport;

    private Long safetyScannedAt;

    private Long currentVersion;

    private Long versionTrackingEnabled;

    private Long createdAt;

    private Long updatedAt;

    private Long deletedAt;

    private String approvalStatus;

    private String rejectionReason;

    private Long starCount;

    private Long downloadCount;

    private Long viewCount;

    private Double trendingScore;

    private Long featured;
}
