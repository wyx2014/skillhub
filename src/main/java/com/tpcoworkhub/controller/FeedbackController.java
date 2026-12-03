package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.ClientPresenceService;
import lombok.Data;
import lombok.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/tpcoworkapi/feedback")
public class FeedbackController {
    private static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_IMAGE_DATA_LENGTH = 2_800_000;
    private static final int MAX_ATTACHMENT_DATA_LENGTH = 12_000_000;
    static final int MAX_ISSUE_IMAGES = 5;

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

    @Data
    public static class Submission {
        private String requestId;
        private String content;
        private String solution;
        private String contact;
        private String appVersion;
        private String platform;
        private List<String> images;
        private String logArchive;
    }

    @Data
    public static class IssueAttachments {
        private List<String> images;
        private String logArchive;
    }

    @Value
    public static class IssueSummary {
        String id;
        String content;
        String status;
        Long createdAt;
    }

    @Value
    public static class IssuePage {
        List<IssueSummary> items;
        long total;
    }

    @GetMapping("/issues")
    public Result<IssuePage> listIssues(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                        @RequestParam(defaultValue = "1") int page,
                                        javax.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        if (page < 1 || page > 10000) return Result.error(400, "页码无效");
        Page<Feedback> results = feedbackMapper.selectPage(new Page<>(page, 20), Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getContent, Feedback::getStatus, Feedback::getCreatedAt)
                .eq(Feedback::getUserId, principal.getId())
                .eq(Feedback::getFeedbackType, "issue")
                .orderByDesc(Feedback::getCreatedAt, Feedback::getId));
        List<IssueSummary> rows = results.getRecords().stream()
                .map(row -> new IssueSummary(row.getId(), row.getContent(), row.getStatus(), row.getCreatedAt()))
                .collect(Collectors.toList());
        return Result.success(new IssuePage(rows, results.getTotal()));
    }

    @PostMapping("/issues")
    public Result<String> submitIssue(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                      @RequestBody Submission submission,
                                      HttpServletRequest request) throws JsonProcessingException {
        return submit(principal, submission, "issue", request);
    }

    @PutMapping("/issues/{id}/attachments")
    public Result<String> attachIssueEvidence(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                              @PathVariable String id, @RequestBody IssueAttachments attachments)
            throws JsonProcessingException {
        List<String> images = attachments.getImages() == null ? Collections.emptyList() : attachments.getImages();
        String archive = attachments.getLogArchive();
        String validationError = attachmentError(images, archive);
        if (validationError != null) return Result.error(400, validationError);

        int updated = feedbackMapper.update(null, Wrappers.<Feedback>lambdaUpdate()
                .eq(Feedback::getId, id)
                .eq(Feedback::getUserId, principal.getId())
                .eq(Feedback::getFeedbackType, "issue")
                .set(Feedback::getImagesJson, objectMapper.writeValueAsString(images))
                .set(Feedback::getLogArchive, archive)
                .set(Feedback::getIncludeLogs, archive == null ? 0L : 1L));
        if (updated == 0 && feedbackMapper.selectCount(Wrappers.<Feedback>lambdaQuery()
                .eq(Feedback::getId, id).eq(Feedback::getUserId, principal.getId()).eq(Feedback::getFeedbackType, "issue")) == 0) {
            return Result.error(404, "上报不存在");
        }
        return Result.success(id);
    }

    @PostMapping("/feature-requests")
    public Result<String> submitFeature(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                        @RequestBody Submission submission,
                                        HttpServletRequest request) throws JsonProcessingException {
        return submit(principal, submission, "feature", request);
    }

    private Result<String> submit(AuthUser principal, Submission submission, String type,
                                  HttpServletRequest request) throws JsonProcessingException {
        String content = blankToNull(submission.getContent());
        String solution = blankToNull(submission.getSolution());
        String contact = blankToNull(submission.getContact());
        boolean feature = "feature".equals(type);
        if (content == null || content.length() > (feature ? 2000 : 4000)) {
            return Result.error(400, "请填写有效的描述");
        }
        if (feature && (solution == null || solution.length() > 2000)) {
            return Result.error(400, "请填写期望的解决方案");
        }
        if (contact != null && contact.length() > 250) return Result.error(400, "联系方式不能超过250字");
        List<String> images = submission.getImages() == null ? Collections.emptyList() : submission.getImages();
        String archive = submission.getLogArchive();
        if (feature && (!images.isEmpty() || archive != null)) return Result.error(400, "产品需求不支持附件");
        String validationError = attachmentError(images, archive);
        if (validationError != null) return Result.error(400, validationError);
        UUID requestId;
        try {
            requestId = UUID.fromString(submission.getRequestId());
        } catch (IllegalArgumentException | NullPointerException error) {
            return Result.error(400, "无效的提交编号");
        }
        String rawUserAgent = request == null ? null : request.getHeader("User-Agent");
        String appVersion = ClientPresenceService.normalizeVersion(ClientPresenceService.firstNonBlank(
                submission.getAppVersion(),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_VERSION),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_APP_VERSION),
                ClientPresenceService.extractVersionFromUserAgent(rawUserAgent)));
        String resolvedPlatform = ClientPresenceService.normalizePlatform(
                ClientPresenceService.firstNonBlank(
                        submission.getPlatform(),
                        request == null ? null : request.getHeader(ClientPresenceService.HEADER_PLATFORM)),
                request == null ? null : request.getHeader(ClientPresenceService.HEADER_SEC_CH_UA_PLATFORM),
                rawUserAgent);
        String platform = "unknown".equals(resolvedPlatform) ? null : resolvedPlatform;

        String identity = principal.getId() + ":" + type + ":" + requestId;
        Feedback feedback = new Feedback();
        feedback.setId(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString());
        feedback.setUserId(principal.getId());
        feedback.setUsername(principal.getUsername());
        feedback.setFeedbackType(type);
        feedback.setStatus("new");
        feedback.setContent(content);
        feedback.setSolution(feature ? solution : null);
        feedback.setContact(contact);
        feedback.setAppVersion(appVersion);
        feedback.setPlatform(platform);
        feedback.setImagesJson(objectMapper.writeValueAsString(images));
        feedback.setLogArchive(archive);
        feedback.setIncludeLogs(archive == null ? 0L : 1L);
        feedback.setCreatedAt(System.currentTimeMillis());
        try {
            feedbackMapper.insert(feedback);
        } catch (DuplicateKeyException duplicate) {
            // The user may retry after the service saved the first submission.
            if (feedbackMapper.selectById(feedback.getId()) == null) throw duplicate;
        }
        return Result.success(feedback.getId());
    }

    private static String attachmentError(List<String> images, String archive) {
        if (images.size() > MAX_ISSUE_IMAGES
                || images.stream().anyMatch(image -> image == null || image.length() > MAX_IMAGE_DATA_LENGTH)) {
            return "截图最多5张，每张不超过2 MB";
        }
        if (images.stream().mapToInt(String::length).sum() + (archive == null ? 0L : archive.length()) > MAX_ATTACHMENT_DATA_LENGTH) {
            return "附件总大小超过限制";
        }
        if (images.stream().anyMatch(image -> !isFeedbackImage(image))) return "截图仅支持 PNG、JPEG 或 WebP";
        if (archive != null && decodeLogArchive(archive) == null) return "日志压缩包无效";
        return null;
    }

    static byte[] decodeLogArchive(String archive) {
        if (archive == null || archive.length() > 1_400_000) return null;
        try {
            byte[] bytes = Base64.getDecoder().decode(archive);
            int end = bytes.length - 22;
            if (end < 30 || bytes.length > 1024 * 1024 || bytes[0] != 'P' || bytes[1] != 'K'
                    || bytes[2] != 3 || bytes[3] != 4 || bytes[end] != 'P' || bytes[end + 1] != 'K'
                    || bytes[end + 2] != 5 || bytes[end + 3] != 6) return null;
            return bytes;
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    static boolean isFeedbackImage(String image) {
        if (image == null || image.length() > MAX_IMAGE_DATA_LENGTH) return false;
        int comma = image.indexOf(',');
        if (comma < 0) return false;
        String type = image.substring(0, comma);
        if (!"data:image/png;base64".equals(type) && !"data:image/jpeg;base64".equals(type)
                && !"data:image/webp;base64".equals(type)) return false;
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(image.substring(comma + 1));
        } catch (IllegalArgumentException error) {
            return false;
        }
        if (bytes.length < 12 || bytes.length > MAX_IMAGE_BYTES) return false;
        switch (type) {
            case "data:image/png;base64":
                return (bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                        && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10;
            case "data:image/jpeg;base64":
                return (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
            default:
                return "RIFF".equals(new String(bytes, 0, 4, StandardCharsets.US_ASCII))
                        && "WEBP".equals(new String(bytes, 8, 4, StandardCharsets.US_ASCII));
        }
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
