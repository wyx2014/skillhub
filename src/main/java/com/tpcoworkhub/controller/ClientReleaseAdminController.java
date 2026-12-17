package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.dto.ClientReleaseDto.ChunkUploadResponse;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseAdminDetail;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleasePageView;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleasePublishRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseUpdateRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseUserPageView;
import com.tpcoworkhub.dto.ClientReleaseDto.UploadCompleteRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.UploadInitRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.UploadInitResponse;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.ClientReleaseService;
import com.tpcoworkhub.service.ClientReleaseStorageService;
import com.tpcoworkhub.service.UsersService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/** Admin endpoints for chunked installer uploads, release lifecycle, and gray-rollout targeting. */
@RestController
@RequestMapping("/tpcoworkapi/admin/client-releases")
public class ClientReleaseAdminController {

    private static final Logger log = LoggerFactory.getLogger(ClientReleaseAdminController.class);

    private final UsersService users;
    private final ClientReleaseService releaseService;

    public ClientReleaseAdminController(UsersService users, ClientReleaseService releaseService) {
        this.users = users;
        this.releaseService = releaseService;
    }

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @PostMapping("/uploads/init")
    public ResponseEntity<Result<UploadInitResponse>> initUpload(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestBody(required = false) UploadInitRequest request) {
        Users admin = requireAdmin(principal);
        try {
            return ok(releaseService.initUpload(request, admin.getUsername()));
        } catch (ClientReleaseStorageService.StorageException e) {
            return error(resolveStatus(e.getStatusCode()), e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IOException e) {
            log.error("Failed to initialize release upload", e);
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "初始化安装包上传失败");
        }
    }

    @PutMapping("/uploads/{uploadId}/chunks/{index}")
    public ResponseEntity<Result<ChunkUploadResponse>> uploadChunk(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String uploadId,
            @PathVariable int index,
            HttpServletRequest request) {
        requireAdmin(principal);
        try {
            long contentLength = request.getContentLengthLong();
            return ok(releaseService.uploadChunk(uploadId, index, request.getInputStream(), contentLength));
        } catch (ClientReleaseStorageService.StorageException e) {
            return error(resolveStatus(e.getStatusCode()), e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IOException e) {
            log.error("Failed to write upload chunk {} for {}", Integer.valueOf(index), uploadId, e);
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "写入上传分片失败");
        }
    }

    @PostMapping("/uploads/{uploadId}/complete")
    public ResponseEntity<Result<ReleaseAdminDetail>> completeUpload(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String uploadId,
            @RequestBody(required = false) UploadCompleteRequest request) {
        Users admin = requireAdmin(principal);
        try {
            return ok(releaseService.completeUpload(uploadId, request, admin.getUsername()));
        } catch (ClientReleaseStorageService.StorageException e) {
            return error(resolveStatus(e.getStatusCode()), e.getMessage());
        } catch (ClientReleaseService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IOException e) {
            log.error("Failed to assemble release upload {}", uploadId, e);
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "合并安装包文件失败");
        }
    }

    @GetMapping
    public ResponseEntity<Result<ReleasePageView>> listReleases(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(value = "platform", required = false) String platform,
            @RequestParam(value = "arch", required = false) String arch,
            @RequestParam(value = "page", required = false, defaultValue = "1") Integer page,
            @RequestParam(value = "size", required = false) Integer size,
            @RequestParam(value = "pageSize", required = false) Integer pageSize) {
        requireAdmin(principal);
        try {
            Integer effectiveSize = size != null ? size : pageSize;
            return ok(releaseService.listReleases(platform, arch, page, effectiveSize));
        } catch (ClientReleaseStorageService.StorageException e) {
            return error(resolveStatus(e.getStatusCode()), e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/users")
    public ResponseEntity<Result<ReleaseUserPageView>> listUsers(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(value = "q", required = false, defaultValue = "") String q,
            @RequestParam(value = "page", required = false, defaultValue = "1") Integer page,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "size", required = false) Integer size) {
        requireAdmin(principal);
        Integer effectiveSize = pageSize != null ? pageSize : size;
        return ok(releaseService.listUsersPage(q, page, effectiveSize));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Result<ReleaseAdminDetail>> getRelease(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        requireAdmin(principal);
        try {
            return ok(releaseService.getReleaseDetail(id));
        } catch (ClientReleaseService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<Result<ReleaseAdminDetail>> updateRelease(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) ReleaseUpdateRequest request) {
        requireAdmin(principal);
        try {
            return ok(releaseService.updateRelease(id, request));
        } catch (ClientReleaseService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/{id}/publish")
    public ResponseEntity<Result<ReleaseAdminDetail>> publishRelease(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestBody(required = false) ReleasePublishRequest request) {
        requireAdmin(principal);
        try {
            return ok(releaseService.publishRelease(id, request));
        } catch (ClientReleaseService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (ClientReleaseService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (ClientReleaseStorageService.StorageException e) {
            return error(resolveStatus(e.getStatusCode()), e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/{id}/withdraw")
    public ResponseEntity<Result<ReleaseAdminDetail>> withdrawRelease(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        requireAdmin(principal);
        try {
            return ok(releaseService.withdrawRelease(id));
        } catch (ClientReleaseService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Result<Void>> deleteRelease(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id) {
        requireAdmin(principal);
        try {
            releaseService.deleteRelease(id);
            return ok(null);
        } catch (ClientReleaseService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (ClientReleaseService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    private Users requireAdmin(AuthUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        Users current = users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!"admin".equalsIgnoreCase(current.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return current;
    }

    private static HttpStatus resolveStatus(int statusCode) {
        HttpStatus resolved = HttpStatus.resolve(statusCode);
        return resolved != null ? resolved : HttpStatus.BAD_REQUEST;
    }

    private static <T> ResponseEntity<Result<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(data));
    }

    private static <T> ResponseEntity<Result<T>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Result.<T>error(status.value(), message));
    }
}
