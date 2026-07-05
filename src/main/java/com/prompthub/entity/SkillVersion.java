package com.prompthub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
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

    private Long deletedAt;
}
