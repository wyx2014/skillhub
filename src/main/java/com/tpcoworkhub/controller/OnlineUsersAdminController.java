package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.OnlineUsersArchiveService;
import com.tpcoworkhub.service.UsersService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;

@RestController
@RequestMapping("/tpcoworkapi/admin/online-users")
public class OnlineUsersAdminController {
    private final ClientPresenceService presence;
    private final UsersService users;
    private final OnlineUsersArchiveService archive;

    public OnlineUsersAdminController(ClientPresenceService presence, UsersService users) {
        this(presence, users, null);
    }

    @Autowired
    public OnlineUsersAdminController(ClientPresenceService presence,
                                      UsersService users,
                                      @Autowired(required = false) OnlineUsersArchiveService archive) {
        this.presence = presence;
        this.users = users;
        this.archive = archive;
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @GetMapping
    public Result<ClientPresenceService.OnlineDashboard> dashboard(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "") String platform,
            @RequestParam(defaultValue = "") String version) {
        requireAdmin(principal);
        if (search.trim().length() > 200 || platform.trim().length() > 64 || version.trim().length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return Result.success(presence.dashboard(search, platform, version));
    }

    @GetMapping("/history")
    public ResponseEntity<Result<OnlineUsersArchiveService.HistoryResponse>> history(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate) {
        requireAdmin(principal);
        requireArchiveService();
        try {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(Result.success(archive.getHistory(startDate, endDate)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(Result.error(400, e.getMessage()));
        }
    }

    @GetMapping("/daily-users")
    public ResponseEntity<Result<OnlineUsersArchiveService.DailyUsersResponse>> dailyUsers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(required = false) String date,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "") String department,
            @RequestParam(defaultValue = "") String platform,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        requireAdmin(principal);
        requireArchiveService();
        try {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(Result.success(archive.getDailyUsers(date, search, department, platform, page, pageSize)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(Result.error(400, e.getMessage()));
        }
    }

    @GetMapping("/export")
    public ResponseEntity<?> export(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(defaultValue = "") String type,
            @RequestParam(required = false) String startDate,
            @RequestParam(required = false) String endDate,
            @RequestParam(required = false) String date,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "") String department,
            @RequestParam(defaultValue = "") String platform) {
        requireAdmin(principal);
        requireArchiveService();
        try {
            OnlineUsersArchiveService.CsvExportResult csv = archive.exportCsv(
                    type, startDate, endDate, date, search, department, platform);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            OnlineUsersArchiveService.buildContentDisposition(csv.getAsciiFilename(), csv.getUtf8Filename()))
                    .header("X-Content-Type-Options", "nosniff")
                    .body(csv.getContent());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Result.error(400, e.getMessage()));
        }
    }

    private void requireAdmin(AuthUser principal) {
        Users current = users.getById(principal.getId());
        if (current == null || !"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private void requireArchiveService() {
        if (archive == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "归档服务暂不可用");
        }
    }
}
