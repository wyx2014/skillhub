package com.tpcoworkhub.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.mapper.FeedbackMapper;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;

@RestController
@RequestMapping("/tpcoworkapi/feedback")
public class FeedbackController {

    @Autowired
    private FeedbackMapper feedbackMapper;

    @Autowired
    private ObjectMapper objectMapper;

    @Data
    public static class FeedbackRequest {
        private String username;
        private String content;
        private List<String> images;
        private Boolean includeLogs;
        private String appVersion;
        private String platform;
    }

    @PostMapping
    public Result<Void> submit(@RequestBody FeedbackRequest request) throws JsonProcessingException {
        if (request == null) {
            return Result.error(400, "反馈内容不能为空");
        }
        String content = request.getContent() == null ? "" : request.getContent().trim();
        if (content.isEmpty()) {
            return Result.error(400, "反馈内容不能为空");
        }
        if (content.length() > 300) {
            return Result.error(400, "反馈内容不能超过300字");
        }
        List<String> images = request.getImages() == null ? Collections.emptyList() : request.getImages();
        if (images.size() > 4) {
            return Result.error(400, "最多上传4张图片");
        }

        Feedback feedback = new Feedback();
        feedback.setUsername(blankToNull(request.getUsername()));
        feedback.setContent(content);
        feedback.setImagesJson(objectMapper.writeValueAsString(images));
        feedback.setIncludeLogs(Boolean.TRUE.equals(request.getIncludeLogs()) ? 1L : 0L);
        feedback.setAppVersion(blankToNull(request.getAppVersion()));
        feedback.setPlatform(blankToNull(request.getPlatform()));
        feedback.setCreatedAt(System.currentTimeMillis());
        feedbackMapper.insert(feedback);
        return Result.success();
    }

    private String blankToNull(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
