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

    private String deviceId;

    private String arch;

    private String osVersion;

    private String clientIp;

    private String userAgent;

    private String logStatus;

    private String logError;

    private Long logSizeBytes;

    private Boolean hasSessionLog;

    private Integer errorCount;

    private Integer warnCount;

    private Integer imageCount;

    private String diagnosticsSummaryJson;

    private String serverContextJson;

    private Long createdAt;
}
