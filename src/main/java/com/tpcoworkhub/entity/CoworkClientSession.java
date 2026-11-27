package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("cowork_client_sessions")
public class CoworkClientSession {
    @TableId(type = IdType.INPUT)
    private String id;
    private String userId;
    private String username;
    private String deviceId;
    private String source;
    private String status;
    private String appVersion;
    private String platform;
    private String arch;
    private String clientIp;
    private String userAgent;
    private Long onlineSince;
    private Long lastSeenAt;
    private Long offlineAt;
    private Long createdAt;
    private Long updatedAt;
}
