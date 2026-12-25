package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.FeedbackAttachment;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import com.tpcoworkhub.mapper.FeedbackAttachmentMapper;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.FeedbackAttachmentService;
import com.tpcoworkhub.service.FeedbackManifestSummaryService;
import com.tpcoworkhub.service.FeedbackStorageService;
import com.tpcoworkhub.service.ServerDiagnosticEventService;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/tpcoworkapi/feedback")
public class FeedbackController {
    private static final Logger log = LoggerFactory.getLogger(FeedbackController.class);
    private static final int MAX_IMAGE_BYTES = FeedbackStorageService.MAX_IMAGE_BYTES;
    private static final int MAX_IMAGE_DATA_LENGTH = 2_800_000;
    private static final int MAX_ATTACHMENT_DATA_LENGTH = 12_000_000;
    private static final int MAX_LEGACY_LOG_BASE64_LENGTH = 1_400_000;
    private static final int MAX_LEGACY_LOG_BYTES = 1024 * 1024;
    static final int MAX_ISSUE_IMAGES = 5;

    public static final String LOG_STATUS_NOT_REQUESTED = "not_requested";
    public static final String LOG_STATUS_PENDING = "pending";
    public static final String LOG_STATUS_UPLOADED = "uploaded";
    public static final String LOG_STATUS_FAILED = "failed";
    private static final Set<String> VALID_LOG_STATUSES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            LOG_STATUS_NOT_REQUESTED, LOG_STATUS_PENDING, LOG_STATUS_UPLOADED, LOG_STATUS_FAILED)));

    @Autowired private FeedbackMapper feedbackMapper;
    @Autowired(required = false) private FeedbackAttachmentMapper attachmentMapper;
    @Autowired(required = false) private FeedbackAttachmentService attachmentService;
    @Autowired(required = false) private UsersService usersService;
    @Autowired(required = false) private CoworkClientSessionMapper sessionMapper;
    @Autowired(required = false) private FallbackModelService fallbackModelService;
    @Autowired(required = false) private FeedbackStorageService storageService;
    @Autowired(required = false) private FeedbackManifestSummaryService manifestSummaryService;
    @Autowired(required = false) private ServerDiagnosticEventService diagnosticEventService;
    @Autowired private ObjectMapper objectMapper;

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @Data public static class FeedbackRequest {
        private String username, content, appVersion, platform;
        private List<String> images;
        private Boolean includeLogs;
    }

    @Data public static class Submission {
        private String requestId, content, solution, contact, appVersion, platform, arch, osVersion, deviceId, logArchive;
        private Boolean includeLogs, includeSession;
        private List<String> images;
    }

    @Data public static class IssueAttachments {
        private List<String> images;
        private String logArchive;
    }

    @Value public static class IssueSummary { String id, content, status; Long createdAt; }
    @Value public static class IssuePage { List<IssueSummary> items; long total; }
    @Value public static class UploadResult {
        String id, logStatus; Long logSizeBytes; int imageCount; boolean hasSessionLog; int errorCount;
    }

    @GetMapping("/issues")
    public Result<IssuePage> listIssues(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                        @RequestParam(defaultValue = "1") int page,
                                        HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        Users current = requireExistingUser(principal);
        if (page < 1 || page > 10000) return Result.error(400, "页码无效");
        Page<Feedback> results = feedbackMapper.selectPage(new Page<>(page, 20), Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getContent, Feedback::getStatus, Feedback::getCreatedAt)
                .eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue")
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

    /** Binary multipart upload for <= 10 MiB diagnostic ZIPs and <= 5 screenshots (<= 2 MiB each). */
    @PostMapping(value = "/issues/{id}/attachments/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Result<UploadResult>> uploadIssueAttachments(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestParam(value = "logArchive", required = false) MultipartFile logArchive,
            @RequestParam(value = "images", required = false) List<MultipartFile> images,
            @RequestParam(value = "includeLogs", required = false) Boolean includeLogs,
            @RequestParam(value = "includeSession", required = false) Boolean includeSession,
            @RequestParam(value = "logStatus", required = false) String logStatus,
            @RequestParam(value = "logError", required = false) String logError) {
        Users current = requireExistingUser(principal);
        if (storageService == null || (attachmentService == null && attachmentMapper == null)) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Result.error(500, "附件存储服务不可用"));
        }
        Feedback existing = feedbackMapper.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUserId, Feedback::getFeedbackType, Feedback::getIncludeLogs,
                        Feedback::getLogStatus, Feedback::getLogError, Feedback::getLogSizeBytes,
                        Feedback::getHasSessionLog, Feedback::getErrorCount, Feedback::getWarnCount,
                        Feedback::getImageCount, Feedback::getServerContextJson)
                .eq(Feedback::getId, id).eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue"));
        if (existing == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Result.error(404, "上报不存在"));

        String normStatus = blankToNull(logStatus);
        if (normStatus != null && !VALID_LOG_STATUSES.contains(normStatus)) {
            return ResponseEntity.badRequest().body(Result.error(400, "日志状态无效"));
        }
        String cleanErr = truncate(blankToNull(logError), 500);
        boolean hasImages = images != null && !images.isEmpty();
        if (hasImages && images.size() > MAX_ISSUE_IMAGES) {
            return ResponseEntity.badRequest().body(Result.error(400, "截图最多5张，每张不超过2 MB"));
        }

        List<String> createdPaths = new ArrayList<>();
        boolean committed = false;
        String effStatus = existing.getLogStatus(), effErr = existing.getLogError(), summaryJson = null;
        Long effSize = existing.getLogSizeBytes(), effInc = existing.getIncludeLogs();
        boolean effSession = Boolean.TRUE.equals(existing.getHasSessionLog());
        int effErrors = orZero(existing.getErrorCount()), effWarns = orZero(existing.getWarnCount()), effImages = orZero(existing.getImageCount());

        try {
            long now = System.currentTimeMillis();
            FeedbackAttachment newLog = null;
            if (logArchive != null) {
                if (logArchive.isEmpty()) throw new FeedbackStorageService.AttachmentException(400, "日志压缩包无效");
                String attId = UUID.randomUUID().toString();
                FeedbackStorageService.StoredFile stored;
                try (InputStream in = logArchive.getInputStream()) {
                    stored = storageService.storeLogArchive(id, attId, in);
                }
                createdPaths.add(stored.getStoragePath());
                newLog = buildAttachment(attId, id, FeedbackStorageService.KIND_LOG_ARCHIVE,
                        FeedbackStorageService.sanitizeFilename(logArchive.getOriginalFilename(), "diagnostics.zip"), stored, now);
                effStatus = LOG_STATUS_UPLOADED;
                effErr = null;
                effSize = stored.getByteSize();
                effInc = 1L;
                if (manifestSummaryService != null) {
                    FeedbackManifestSummaryService.DiagnosticsSummary s =
                            manifestSummaryService.parseSummary(stored.getAbsolutePath(), existing.getServerContextJson());
                    summaryJson = objectMapper.writeValueAsString(s);
                    effErrors = s.getErrorSummary().getErrorCount();
                    effWarns = s.getErrorSummary().getWarnCount();
                    effSession = s.isHasSession();
                } else {
                    effSession = Boolean.TRUE.equals(includeSession);
                }
            } else if (normStatus != null || cleanErr != null || includeLogs != null) {
                if (normStatus != null) {
                    effStatus = normStatus;
                    effErr = LOG_STATUS_NOT_REQUESTED.equals(normStatus) ? null : cleanErr;
                    if (LOG_STATUS_FAILED.equals(normStatus) && (effInc == null || effInc == 0L)) effInc = 1L;
                    else if (LOG_STATUS_NOT_REQUESTED.equals(normStatus)) effInc = 0L;
                } else if (cleanErr != null) {
                    effErr = cleanErr;
                }
                if (includeLogs != null) {
                    effInc = Boolean.TRUE.equals(includeLogs) ? 1L : 0L;
                    if (!Boolean.TRUE.equals(includeLogs) && normStatus == null && effSize == null) effStatus = LOG_STATUS_NOT_REQUESTED;
                }
            }

            List<FeedbackAttachment> newImages = new ArrayList<>();
            if (hasImages) {
                for (int i = 0; i < images.size(); i++) {
                    MultipartFile f = images.get(i);
                    if (f == null || f.isEmpty()) throw new FeedbackStorageService.AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
                    String attId = UUID.randomUUID().toString();
                    FeedbackStorageService.StoredFile stored;
                    try (InputStream in = f.getInputStream()) { stored = storageService.storeImage(id, attId, in); }
                    createdPaths.add(stored.getStoragePath());
                    String name = FeedbackStorageService.sanitizeFilename(f.getOriginalFilename(), "screenshot-" + (i + 1) + "." + stored.getExtension());
                    newImages.add(buildAttachment(attId, id, FeedbackStorageService.KIND_IMAGE, name, stored, now));
                }
                effImages = newImages.size();
            }

            LambdaUpdateWrapper<Feedback> update = Wrappers.<Feedback>lambdaUpdate()
                    .eq(Feedback::getId, id).eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue");
            boolean hasUpdate = false;
            if (newLog != null) {
                update.set(Feedback::getLogArchive, null).set(Feedback::getIncludeLogs, effInc)
                        .set(Feedback::getLogStatus, effStatus).set(Feedback::getLogError, null)
                        .set(Feedback::getLogSizeBytes, effSize).set(Feedback::getHasSessionLog, effSession)
                        .set(Feedback::getErrorCount, effErrors).set(Feedback::getWarnCount, effWarns);
                if (summaryJson != null) update.set(Feedback::getDiagnosticsSummaryJson, summaryJson);
                hasUpdate = true;
            } else if (normStatus != null || cleanErr != null || includeLogs != null) {
                update.set(Feedback::getIncludeLogs, effInc).set(Feedback::getLogStatus, effStatus).set(Feedback::getLogError, effErr);
                hasUpdate = true;
            }
            if (hasImages) {
                update.set(Feedback::getImagesJson, "[]").set(Feedback::getImageCount, effImages);
                hasUpdate = true;
            }

            resolveAttachmentService().replaceAttachments(id, newLog, hasImages, newImages, hasUpdate ? update : null);
            committed = true;
            return ResponseEntity.ok(Result.success(new UploadResult(
                    id, effStatus == null ? LOG_STATUS_NOT_REQUESTED : effStatus, effSize, effImages, effSession, effErrors)));
        } catch (FeedbackStorageService.AttachmentException error) {
            HttpStatus status = HttpStatus.resolve(error.getStatusCode());
            return ResponseEntity.status(status == null ? HttpStatus.BAD_REQUEST : status)
                    .body(Result.error(error.getStatusCode(), error.getMessage()));
        } catch (IOException error) {
            log.warn("Failed to persist feedback attachments for issue {}: {}", id, error.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Result.error(500, "保存附件失败"));
        } finally {
            if (!committed) cleanupFiles(createdPaths);
        }
    }

    /** Backward-compatible JSON attachment endpoint updating only explicitly supplied fields. */
    @PutMapping("/issues/{id}/attachments")
    public Result<String> attachIssueEvidence(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                              @PathVariable String id, @RequestBody IssueAttachments attachments)
            throws JsonProcessingException {
        Users current = requireExistingUser(principal);
        if (attachments == null) return Result.error(400, "请提供附件内容");
        boolean hasImages = attachments.getImages() != null, hasArchive = attachments.getLogArchive() != null;
        List<String> images = hasImages ? attachments.getImages() : Collections.emptyList();
        String archive = attachments.getLogArchive();
        String validationError = attachmentError(images, archive);
        if (validationError != null) return Result.error(400, validationError);
        if (!hasImages && !hasArchive) {
            long exists = feedbackMapper.selectCount(Wrappers.<Feedback>lambdaQuery()
                    .eq(Feedback::getId, id).eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue"));
            return exists == 0 ? Result.error(404, "上报不存在") : Result.success(id);
        }
        boolean diskMode = storageService != null && (attachmentService != null || attachmentMapper != null);
        Feedback existing = null;
        if (diskMode) {
            existing = feedbackMapper.selectOne(Wrappers.<Feedback>lambdaQuery()
                    .select(Feedback::getId, Feedback::getServerContextJson)
                    .eq(Feedback::getId, id).eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue"));
            if (existing == null) return Result.error(404, "上报不存在");
        }

        List<String> createdPaths = new ArrayList<>();
        boolean committed = false;
        try {
            LambdaUpdateWrapper<Feedback> update = Wrappers.<Feedback>lambdaUpdate()
                    .eq(Feedback::getId, id).eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue");
            long now = System.currentTimeMillis();
            List<FeedbackAttachment> newImgs = new ArrayList<>();
            FeedbackAttachment newLog = null;
            if (hasImages) {
                if (diskMode) {
                    for (int i = 0; i < images.size(); i++) {
                        String attId = UUID.randomUUID().toString();
                        FeedbackStorageService.StoredFile stored = storageService.storeImageBytes(id, attId, decodeDataUrlImage(images.get(i)));
                        createdPaths.add(stored.getStoragePath());
                        newImgs.add(buildAttachment(attId, id, FeedbackStorageService.KIND_IMAGE,
                                "screenshot-" + (i + 1) + "." + stored.getExtension(), stored, now));
                    }
                    update.set(Feedback::getImagesJson, "[]").set(Feedback::getImageCount, newImgs.size());
                } else {
                    update.set(Feedback::getImagesJson, objectMapper.writeValueAsString(images)).set(Feedback::getImageCount, images.size());
                }
            }
            if (hasArchive) {
                byte[] decoded = decodeLogArchive(archive);
                if (decoded == null) return Result.error(400, "日志压缩包无效");
                String serverCtx = existing == null ? null : existing.getServerContextJson();
                FeedbackManifestSummaryService.DiagnosticsSummary summary = null;
                if (diskMode) {
                    String attId = UUID.randomUUID().toString();
                    FeedbackStorageService.StoredFile stored = storageService.storeLogArchiveBytes(id, attId, decoded);
                    createdPaths.add(stored.getStoragePath());
                    newLog = buildAttachment(attId, id, FeedbackStorageService.KIND_LOG_ARCHIVE, "diagnostics.zip", stored, now);
                    update.set(Feedback::getLogArchive, null).set(Feedback::getLogSizeBytes, stored.getByteSize());
                    if (manifestSummaryService != null) summary = manifestSummaryService.parseSummary(stored.getAbsolutePath(), serverCtx);
                } else {
                    update.set(Feedback::getLogArchive, archive).set(Feedback::getLogSizeBytes, (long) decoded.length);
                    if (manifestSummaryService != null) summary = manifestSummaryService.parseSummaryFromBytes(decoded, serverCtx);
                }
                update.set(Feedback::getIncludeLogs, 1L).set(Feedback::getLogStatus, LOG_STATUS_UPLOADED).set(Feedback::getLogError, null);
                if (summary != null) {
                    update.set(Feedback::getDiagnosticsSummaryJson, objectMapper.writeValueAsString(summary))
                            .set(Feedback::getErrorCount, summary.getErrorSummary().getErrorCount())
                            .set(Feedback::getWarnCount, summary.getErrorSummary().getWarnCount())
                            .set(Feedback::getHasSessionLog, summary.isHasSession());
                }
            }
            int updated = diskMode
                    ? resolveAttachmentService().replaceAttachments(id, newLog, hasImages, newImgs, update)
                    : feedbackMapper.update(null, update);
            if (updated == 0 && existing == null && feedbackMapper.selectCount(Wrappers.<Feedback>lambdaQuery()
                    .eq(Feedback::getId, id).eq(Feedback::getUserId, current.getId()).eq(Feedback::getFeedbackType, "issue")) == 0) {
                return Result.error(404, "上报不存在");
            }
            committed = true;
            return Result.success(id);
        } catch (FeedbackStorageService.AttachmentException error) {
            return Result.error(error.getStatusCode(), error.getMessage());
        } catch (IOException error) {
            log.warn("Failed to save legacy JSON attachments for issue {}: {}", id, error.getMessage());
            return Result.error(500, "保存附件失败");
        } finally {
            if (!committed) cleanupFiles(createdPaths);
        }
    }

    @PostMapping("/feature-requests")
    public Result<String> submitFeature(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                        @RequestBody Submission submission,
                                        HttpServletRequest request) throws JsonProcessingException {
        return submit(principal, submission, "feature", request);
    }

    private Result<String> submit(AuthUser principal, Submission submission, String type,
                                  HttpServletRequest request) throws JsonProcessingException {
        Users current = requireExistingUser(principal);
        if (submission == null) return Result.error(400, "请填写有效的描述");
        String content = blankToNull(submission.getContent()), solution = blankToNull(submission.getSolution());
        String contact = blankToNull(submission.getContact());
        boolean feature = "feature".equals(type);
        if (content == null || content.length() > (feature ? 2000 : 4000)) return Result.error(400, "请填写有效的描述");
        if (feature && (solution == null || solution.length() > 2000)) return Result.error(400, "请填写期望的解决方案");
        if (contact != null && contact.length() > 250) return Result.error(400, "联系方式不能超过250字");
        List<String> images = submission.getImages() == null ? Collections.emptyList() : submission.getImages();
        String archive = submission.getLogArchive();
        if (feature && (!images.isEmpty() || archive != null)) return Result.error(400, "产品需求不支持附件");
        String validationError = attachmentError(images, archive);
        if (validationError != null) return Result.error(400, validationError);
        UUID requestId;
        try { requestId = UUID.fromString(submission.getRequestId()); } catch (IllegalArgumentException | NullPointerException e) {
            return Result.error(400, "无效的提交编号");
        }

        String rawUa = request == null ? null : request.getHeader("User-Agent");
        String appVersion = ClientPresenceService.normalizeVersion(ClientPresenceService.firstNonBlank(
                submission.getAppVersion(), header(request, ClientPresenceService.HEADER_VERSION),
                header(request, ClientPresenceService.HEADER_APP_VERSION), ClientPresenceService.extractVersionFromUserAgent(rawUa)));
        String resolvedPlatform = ClientPresenceService.normalizePlatform(
                ClientPresenceService.firstNonBlank(submission.getPlatform(), header(request, ClientPresenceService.HEADER_PLATFORM)),
                header(request, ClientPresenceService.HEADER_SEC_CH_UA_PLATFORM), rawUa);
        String deviceId = truncate(blankToNull(ClientPresenceService.firstNonBlank(
                submission.getDeviceId(), header(request, ClientPresenceService.HEADER_DEVICE_ID))), 128);

        Feedback feedback = new Feedback();
        feedback.setId(UUID.nameUUIDFromBytes((current.getId() + ":" + type + ":" + requestId).getBytes(StandardCharsets.UTF_8)).toString());
        feedback.setUserId(current.getId());
        feedback.setUsername(current.getUsername());
        feedback.setFeedbackType(type);
        feedback.setStatus("new");
        feedback.setContent(content);
        feedback.setSolution(feature ? solution : null);
        feedback.setContact(contact);
        feedback.setAppVersion(appVersion);
        feedback.setPlatform("unknown".equals(resolvedPlatform) ? null : resolvedPlatform);
        feedback.setDeviceId(deviceId);
        feedback.setArch(ClientPresenceService.normalizeArch(ClientPresenceService.firstNonBlank(
                submission.getArch(), header(request, ClientPresenceService.HEADER_ARCH), ClientPresenceService.extractArchFromUserAgent(rawUa))));
        feedback.setOsVersion(truncate(blankToNull(submission.getOsVersion()), 128));
        feedback.setClientIp(ClientPresenceService.extractClientIp(request));
        feedback.setUserAgent(truncate(blankToNull(rawUa), 512));
        feedback.setImagesJson(objectMapper.writeValueAsString(images));
        feedback.setImageCount(images.size());
        feedback.setLogArchive(archive);
        feedback.setErrorCount(0);
        feedback.setWarnCount(0);
        feedback.setHasSessionLog(false);

        String serverCtx = feature ? null : captureServerContextJson(current.getId(), deviceId);
        feedback.setServerContextJson(serverCtx);
        if (archive != null) {
            byte[] decoded = decodeLogArchive(archive);
            feedback.setIncludeLogs(1L);
            feedback.setLogStatus(LOG_STATUS_UPLOADED);
            feedback.setLogSizeBytes(decoded == null ? null : (long) decoded.length);
            if (decoded != null && manifestSummaryService != null) {
                try {
                    FeedbackManifestSummaryService.DiagnosticsSummary s = manifestSummaryService.parseSummaryFromBytes(decoded, serverCtx);
                    feedback.setDiagnosticsSummaryJson(objectMapper.writeValueAsString(s));
                    feedback.setErrorCount(s.getErrorSummary().getErrorCount());
                    feedback.setWarnCount(s.getErrorSummary().getWarnCount());
                    feedback.setHasSessionLog(s.isHasSession());
                } catch (FeedbackStorageService.AttachmentException error) {
                    return Result.error(error.getStatusCode(), error.getMessage());
                } catch (IOException ignored) { /* preserve submission if optional summary fails */ }
            }
        } else if (!feature && Boolean.TRUE.equals(submission.getIncludeLogs())) {
            feedback.setIncludeLogs(1L);
            feedback.setLogStatus(LOG_STATUS_PENDING);
        } else {
            feedback.setIncludeLogs(0L);
            feedback.setLogStatus(LOG_STATUS_NOT_REQUESTED);
        }
        feedback.setCreatedAt(System.currentTimeMillis());
        try {
            feedbackMapper.insert(feedback);
        } catch (DuplicateKeyException duplicate) {
            if (feedbackMapper.selectById(feedback.getId()) == null) throw duplicate;
        }
        return Result.success(feedback.getId());
    }

    /** Legacy endpoint, now gated by AuthInterceptor and DB user lookup. */
    @PostMapping
    public Result<Void> submit(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                               @RequestBody FeedbackRequest request,
                               HttpServletRequest httpRequest) throws JsonProcessingException {
        Users current = requireExistingUser(principal);
        if (request == null) return Result.error(400, "反馈内容不能为空");
        String content = request.getContent() == null ? "" : request.getContent().trim();
        if (content.isEmpty()) return Result.error(400, "反馈内容不能为空");
        if (content.length() > 300) return Result.error(400, "反馈内容不能超过300字");
        List<String> images = request.getImages() == null ? Collections.emptyList() : request.getImages();
        if (images.size() > 4) return Result.error(400, "最多上传4张图片");
        if (images.stream().anyMatch(image -> !isFeedbackImage(image))) return Result.error(400, "截图仅支持 PNG、JPEG 或 WebP");

        String rawUa = header(httpRequest, "User-Agent");
        String resolvedPlatform = ClientPresenceService.normalizePlatform(
                ClientPresenceService.firstNonBlank(request.getPlatform(), header(httpRequest, ClientPresenceService.HEADER_PLATFORM)),
                header(httpRequest, ClientPresenceService.HEADER_SEC_CH_UA_PLATFORM), rawUa);
        Feedback feedback = new Feedback();
        feedback.setUserId(current.getId());
        feedback.setUsername(current.getUsername());
        feedback.setFeedbackType("issue");
        feedback.setStatus("new");
        feedback.setContent(content);
        feedback.setImagesJson(objectMapper.writeValueAsString(images));
        feedback.setImageCount(images.size());
        feedback.setIncludeLogs(Boolean.TRUE.equals(request.getIncludeLogs()) ? 1L : 0L);
        feedback.setLogStatus(LOG_STATUS_NOT_REQUESTED);
        feedback.setErrorCount(0);
        feedback.setWarnCount(0);
        feedback.setHasSessionLog(false);
        feedback.setAppVersion(ClientPresenceService.normalizeVersion(ClientPresenceService.firstNonBlank(
                request.getAppVersion(), header(httpRequest, ClientPresenceService.HEADER_VERSION),
                ClientPresenceService.extractVersionFromUserAgent(rawUa))));
        feedback.setPlatform("unknown".equals(resolvedPlatform) ? null : resolvedPlatform);
        feedback.setClientIp(ClientPresenceService.extractClientIp(httpRequest));
        feedback.setUserAgent(truncate(blankToNull(rawUa), 512));
        feedback.setCreatedAt(System.currentTimeMillis());
        feedbackMapper.insert(feedback);
        return Result.success();
    }

    private FeedbackAttachmentService resolveAttachmentService() {
        return attachmentService != null ? attachmentService
                : new FeedbackAttachmentService(feedbackMapper, attachmentMapper, storageService);
    }

    private Users requireExistingUser(AuthUser principal) {
        if (usersService == null) {
            Users fallback = new Users();
            fallback.setId(principal.getId());
            fallback.setUsername(principal.getUsername());
            fallback.setRole(principal.getRole());
            return fallback;
        }
        Users current = usersService.getById(principal.getId());
        if (current == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
        return current;
    }

    private String captureServerContextJson(String userId, String deviceId) {
        if (sessionMapper == null && fallbackModelService == null && diagnosticEventService == null) return null;
        long now = System.currentTimeMillis();
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("capturedAt", now);
        if (sessionMapper != null) {
            try {
                CoworkClientSession s = deviceId != null ? sessionMapper.selectOne(Wrappers.<CoworkClientSession>lambdaQuery()
                        .eq(CoworkClientSession::getUserId, userId).eq(CoworkClientSession::getDeviceId, deviceId)) : null;
                if (s == null) {
                    List<CoworkClientSession> recent = sessionMapper.selectList(Wrappers.<CoworkClientSession>lambdaQuery()
                            .eq(CoworkClientSession::getUserId, userId).orderByDesc(CoworkClientSession::getLastSeenAt).last("LIMIT 1"));
                    if (recent != null && !recent.isEmpty()) s = recent.get(0);
                }
                if (s != null) {
                    Map<String, Object> sm = new LinkedHashMap<>();
                    sm.put("deviceId", s.getDeviceId()); sm.put("source", s.getSource()); sm.put("status", s.getStatus());
                    sm.put("appVersion", s.getAppVersion()); sm.put("platform", s.getPlatform()); sm.put("arch", s.getArch());
                    sm.put("clientIp", s.getClientIp()); sm.put("onlineSince", s.getOnlineSince()); sm.put("lastSeenAt", s.getLastSeenAt());
                    ctx.put("session", sm);
                }
            } catch (RuntimeException e) { log.debug("Session snapshot failed: {}", e.getMessage()); }
        }
        if (fallbackModelService != null) {
            try {
                FallbackModelService.Settings fb = fallbackModelService.settings();
                if (fb != null) {
                    Map<String, Object> fm = new LinkedHashMap<>();
                    fm.put("enabled", fb.isEnabled()); fm.put("revision", fb.getRevision());
                    fm.put("providerName", fb.getProviderName()); fm.put("defaultModel", fb.getDefaultModel());
                    ctx.put("fallback", fm);
                }
            } catch (RuntimeException e) { log.debug("Fallback snapshot failed: {}", e.getMessage()); }
        }
        List<ServerDiagnosticEventService.DiagnosticEvent> snapshotEvents = null;
        if (diagnosticEventService != null) {
            try {
                List<ServerDiagnosticEventService.DiagnosticEvent> recent = diagnosticEventService.findRecentForFeedback(
                        userId, deviceId, now - ServerDiagnosticEventService.FEEDBACK_WINDOW_BEFORE_MS, now,
                        ServerDiagnosticEventService.MAX_SNAPSHOT_EVENTS);
                if (recent != null && !recent.isEmpty()) {
                    snapshotEvents = new ArrayList<>(recent);
                    ctx.put("recentEvents", snapshotEvents);
                }
            } catch (RuntimeException e) { log.debug("Diagnostic events snapshot failed: {}", e.getMessage()); }
        }
        try {
            String serialized = objectMapper.writeValueAsString(ctx);
            while (snapshotEvents != null && !snapshotEvents.isEmpty()
                    && serialized.getBytes(StandardCharsets.UTF_8).length > 48_000) {
                snapshotEvents.remove(snapshotEvents.size() - 1);
                if (snapshotEvents.isEmpty()) ctx.remove("recentEvents");
                serialized = objectMapper.writeValueAsString(ctx);
            }
            return serialized;
        } catch (JsonProcessingException e) { return null; }
    }

    private FeedbackAttachment buildAttachment(String id, String feedbackId, String kind, String filename,
                                               FeedbackStorageService.StoredFile stored, long createdAt) {
        FeedbackAttachment att = new FeedbackAttachment();
        att.setId(id); att.setFeedbackId(feedbackId); att.setKind(kind); att.setFilename(filename);
        att.setContentType(stored.getContentType()); att.setByteSize(stored.getByteSize());
        att.setSha256(stored.getSha256()); att.setStoragePath(stored.getStoragePath()); att.setCreatedAt(createdAt);
        return att;
    }

    private void cleanupFiles(List<String> paths) {
        if (storageService != null && paths != null) {
            for (String path : paths) storageService.deleteQuietly(path);
        }
    }

    private static String attachmentError(List<String> images, String archive) {
        if (images.size() > MAX_ISSUE_IMAGES || images.stream().anyMatch(i -> i == null || i.length() > MAX_IMAGE_DATA_LENGTH)) {
            return "截图最多5张，每张不超过2 MB";
        }
        if (images.stream().mapToInt(String::length).sum() + (archive == null ? 0L : archive.length()) > MAX_ATTACHMENT_DATA_LENGTH) {
            return "附件总大小超过限制";
        }
        if (images.stream().anyMatch(i -> !isFeedbackImage(i))) return "截图仅支持 PNG、JPEG 或 WebP";
        if (archive != null && decodeLogArchive(archive) == null) return "日志压缩包无效";
        return null;
    }

    static byte[] decodeLogArchive(String archive) {
        if (archive == null || archive.length() > MAX_LEGACY_LOG_BASE64_LENGTH) return null;
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(archive); } catch (IllegalArgumentException e) { return null; }
        if (bytes.length < 22 || bytes.length > MAX_LEGACY_LOG_BYTES
                || bytes[0] != 'P' || bytes[1] != 'K' || bytes[2] != 3 || bytes[3] != 4) return null;
        Path temp = null;
        try {
            temp = Files.createTempFile("feedback-inline-zip-", ".zip");
            Files.write(temp, bytes);
            new FeedbackStorageService(temp.getParent()).validateZipFile(temp);
            return bytes;
        } catch (RuntimeException | IOException e) {
            return null;
        } finally {
            if (temp != null) { try { Files.deleteIfExists(temp); } catch (IOException ignored) { /* best-effort */ } }
        }
    }

    static byte[] decodeDataUrlImage(String image) {
        if (image == null || image.length() > MAX_IMAGE_DATA_LENGTH) return null;
        int comma = image.indexOf(',');
        if (comma < 0) return null;
        String type = image.substring(0, comma);
        if (!"data:image/png;base64".equals(type) && !"data:image/jpeg;base64".equals(type) && !"data:image/webp;base64".equals(type)) return null;
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(image.substring(comma + 1)); } catch (IllegalArgumentException e) { return null; }
        if (bytes.length < 12 || bytes.length > MAX_IMAGE_BYTES) return null;
        FeedbackStorageService.ImageFormat fmt = FeedbackStorageService.detectImageFormat(bytes);
        if (fmt == null || !type.equals("data:" + fmt.getContentType() + ";base64")) return null;
        return bytes;
    }

    static boolean isFeedbackImage(String image) { return decodeDataUrlImage(image) != null; }
    private static int orZero(Integer v) { return v == null ? 0 : v; }
    private static String header(HttpServletRequest req, String name) { return req == null ? null : req.getHeader(name); }
    private static String blankToNull(String v) { String t = v == null ? "" : v.trim(); return t.isEmpty() ? null : t; }
    private static String truncate(String v, int max) { return v == null || v.length() <= max ? v : v.substring(0, max); }
}
