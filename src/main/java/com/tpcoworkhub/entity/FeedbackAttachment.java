package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("feedback_attachments")
public class FeedbackAttachment {

    @TableId(type = IdType.INPUT)
    private String id;

    private String feedbackId;

    private String kind;

    private String filename;

    private String contentType;

    private Long byteSize;

    private String sha256;

    private String storagePath;

    private Long createdAt;
}
