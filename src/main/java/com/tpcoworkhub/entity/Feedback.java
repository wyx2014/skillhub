package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("feedback")
public class Feedback {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String username;

    private String userId;

    private String feedbackType;

    private String status;

    private String content;

    private String solution;

    private String contact;

    private String imagesJson;

    private String logArchive;

    private Long includeLogs;

    private String appVersion;

    private String platform;

    private Long createdAt;
}
