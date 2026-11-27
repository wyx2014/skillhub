package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.UsersService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/tpcoworkapi/admin/feedback")
@RequiredArgsConstructor
public class FeedbackAdminController {
    private final FeedbackMapper feedback;
    private final UsersService users;
    private final ObjectMapper json;

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public Result<FeedbackPage> list(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                     @RequestParam String type, @RequestParam(defaultValue = "") String status,
                                     @RequestParam(defaultValue = "") String search,
                                     @RequestParam(defaultValue = "1") int page) {
        requireAdmin(principal);
        String query = search.trim();
        if (!"issue".equals(type) && !"feature".equals(type) || !status.isEmpty() && !validStatus(status)
                || query.length() > 200 || page < 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Page<Feedback> results = feedback.selectPage(new Page<>(page, 20), Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getId, Feedback::getUsername, Feedback::getFeedbackType, Feedback::getContent,
                        Feedback::getStatus, Feedback::getCreatedAt)
                .eq(Feedback::getFeedbackType, type)
                .eq(!status.isEmpty(), Feedback::getStatus, status)
                .and(!query.isEmpty(), filter -> filter.like(Feedback::getContent, query).or().like(Feedback::getUsername, query))
                .orderByDesc(Feedback::getCreatedAt, Feedback::getId));
        List<Summary> rows = results.getRecords().stream().map(row -> new Summary(row.getId(), row.getUsername(),
                row.getContent().substring(0, Math.min(row.getContent().length(), 180)), row.getStatus(),
                row.getCreatedAt())).collect(Collectors.toList());
        return Result.success(new FeedbackPage(rows, results.getTotal()));
    }

    @GetMapping("/{id}")
    public Result<Detail> detail(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal, @PathVariable String id) {
        requireAdmin(principal);
        Feedback row = feedback.selectById(id);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Result.success(new Detail(new Summary(row.getId(), row.getUsername(), row.getContent(), row.getStatus(),
                row.getCreatedAt()), row.getSolution(), row.getContact(), row.getAppVersion(), row.getPlatform(),
                images(row), row.getLogArchive() != null));
    }

    @GetMapping("/{id}/logs")
    public ResponseEntity<byte[]> downloadLogs(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                               @PathVariable String id) {
        requireAdmin(principal);
        Feedback row = feedback.selectOne(Wrappers.<Feedback>lambdaQuery()
                .select(Feedback::getLogArchive).eq(Feedback::getId, id));
        byte[] logs = row == null ? null : FeedbackController.decodeLogArchive(row.getLogArchive());
        if (logs == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"feedback-logs.zip\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(logs);
    }

    @PutMapping("/{id}/status")
    public Result<Void> updateStatus(@RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
                                     @PathVariable String id, @RequestBody StatusUpdate change) {
        requireAdmin(principal);
        if (!validStatus(change.getStatus())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        int updated = feedback.update(null, Wrappers.<Feedback>lambdaUpdate()
                .eq(Feedback::getId, id).set(Feedback::getStatus, change.getStatus()));
        if (updated == 0 && feedback.selectById(id) == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Result.success();
    }

    private void requireAdmin(AuthUser principal) {
        Users current = users.getById(principal.getId());
        if (current == null || !"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private List<String> images(Feedback row) {
        if (row.getImagesJson() == null) return Collections.emptyList();
        try {
            List<String> images = json.readValue(row.getImagesJson(), new TypeReference<List<String>>() {});
            return images == null ? Collections.emptyList() : images.stream().limit(FeedbackController.MAX_ISSUE_IMAGES)
                    .filter(FeedbackController::isFeedbackImage).collect(Collectors.toList());
        } catch (JsonProcessingException error) {
            return Collections.emptyList();
        }
    }

    private static boolean validStatus(String status) {
        return "new".equals(status) || "in_progress".equals(status) || "closed".equals(status);
    }

    @Value public static class Summary {
        String id;
        String username;
        String content;
        String status;
        Long createdAt;
    }
    @Value public static class FeedbackPage {
        List<Summary> items;
        long total;
    }
    @Value public static class Detail {
        Summary entry;
        String solution;
        String contact;
        String appVersion;
        String platform;
        List<String> images;
        boolean hasLogs;
    }
    @Data public static class StatusUpdate {
        private String status;
    }
}
