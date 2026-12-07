package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.tpcoworkhub.common.SkillAuthManifest;
import lombok.Data;

@Data
@TableName("skill_versions")
public class SkillVersion {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String skillId;

    private String version;

    private String changelog;

    private String fingerprint;

    private String readmePath;

    private String createdBy;

    private Long createdAt;

    /** Set when the author/admin withdraws the version. The version number stays reserved. */
    private Long deletedAt;

    /** Security scan result: safe / warning / danger. Null until scanned. */
    private String safetyLevel;

    private Integer safetyScore;

    /** Full {@link com.tpcoworkhub.security.ScanReport} as JSON; served via the scan endpoint, not version lists. */
    @JsonIgnore
    private String safetyReport;

    private String scannerVersion;

    private Long scannedAt;

    /** Normalized canonical JSON of SKILL.md metadata.auth; exposed via {@link #authManifest}. */
    @JsonIgnore
    private String authManifestJson;

    /** Version-bound token auth approval state: none | pending | approved | revoked. */
    private String authGrantStatus;

    private String authApprovedBy;

    private Long authApprovedAt;

    /** Parsed auth manifest object for REST serialization; populated on read. */
    @TableField(exist = false)
    private SkillAuthManifest authManifest;

    /** HMAC-SHA256 attestation present only when version authGrantStatus and parent skill are approved. */
    @TableField(exist = false)
    private String authAttestation;
}
