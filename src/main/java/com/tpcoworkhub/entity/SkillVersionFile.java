package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("skill_version_files")
public class SkillVersionFile {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String versionId;

    private String path;

    private Long size;

    private String sha256;

    private String contentType;

    private String content;

    private Long createdAt;
}
