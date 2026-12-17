package com.tpcoworkhub.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.dto.ClientReleaseDto.ClientReleaseCheckResponse;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.ClientReleaseService;
import com.tpcoworkhub.service.ClientReleaseService.DownloadTarget;
import com.tpcoworkhub.service.ClientReleaseStorageService;
import com.tpcoworkhub.service.UsersService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Authenticated desktop client endpoints for update discovery and resumable Range package downloads. */
@RestController
@RequestMapping("/tpcoworkapi/client-releases")
public class ClientReleaseController {

    private static final Logger log = LoggerFactory.getLogger(ClientReleaseController.class);
    private static final int STREAM_BUFFER_SIZE = 65536;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final UsersService users;
    private final ClientReleaseService releaseService;

    public ClientReleaseController(UsersService users, ClientReleaseService releaseService) {
        this.users = users;
        this.releaseService = releaseService;
    }

    @GetMapping("/check")
    public ResponseEntity<Result<ClientReleaseCheckResponse>> checkUpdate(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @RequestParam(value = "platform", required = false) String platform,
            @RequestParam(value = "arch", required = false) String arch,
            @RequestParam(value = "currentVersion", required = false) String currentVersion) {
        Users current = requireUser(principal);
        try {
            ClientReleaseCheckResponse check = releaseService.checkUpdate(platform, arch, currentVersion, current.getId());
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Result.success(check));
        } catch (ClientReleaseStorageService.StorageException e) {
            HttpStatus status = HttpStatus.resolve(e.getStatusCode());
            return error(status != null ? status : HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/{id}/download")
    public void downloadRelease(
            @RequestAttribute(AuthInterceptor.AUTH_USER_ATTR) AuthUser principal,
            @PathVariable String id,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        Users current = resolveUserOrWriteUnauthorized(principal, response);
        if (current == null) {
            return;
        }

        DownloadTarget target;
        try {
            target = releaseService.resolveDownloadForUser(id, current.getId());
        } catch (ClientReleaseService.ForbiddenException e) {
            writeJsonError(response, HttpStatus.FORBIDDEN, e.getMessage());
            return;
        } catch (ClientReleaseService.NotFoundException e) {
            writeJsonError(response, HttpStatus.NOT_FOUND, e.getMessage());
            return;
        }

        long fileSize = target.getFileSize();
        long start = 0L;
        long end = fileSize - 1L;
        boolean isPartial = false;

        if (rangeHeader != null && !rangeHeader.trim().isEmpty()) {
            ByteRange parsed = parseSingleByteRange(rangeHeader.trim(), fileSize);
            if (parsed == null) {
                response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
                response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + fileSize);
                writeJsonError(response, HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE, "请求的文件范围无效");
                return;
            }
            start = parsed.start;
            end = parsed.end;
            isPartial = true;
        } else if (fileSize == 0L) {
            end = -1L;
        }

        long contentLength = end >= start ? (end - start + 1L) : 0L;
        String fileName = target.getRelease().getFileName();

        response.setStatus(isPartial ? HttpServletResponse.SC_PARTIAL_CONTENT : HttpServletResponse.SC_OK);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, buildContentDisposition(fileName));
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        if (isPartial) {
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + fileSize);
        }
        response.setContentLengthLong(contentLength);

        if (contentLength <= 0L) {
            return;
        }

        try (RandomAccessFile raf = new RandomAccessFile(target.getFilePath().toFile(), "r")) {
            raf.seek(start);
            OutputStream out = response.getOutputStream();
            byte[] buffer = new byte[STREAM_BUFFER_SIZE];
            long remaining = contentLength;
            while (remaining > 0L) {
                int toRead = (int) Math.min(buffer.length, remaining);
                int read = raf.read(buffer, 0, toRead);
                if (read == -1) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
            out.flush();
        } catch (IOException e) {
            if (isClientDisconnect(e)) {
                log.debug("Client aborted download for release {}: {}", id, e.getMessage());
                return;
            }
            throw e;
        }
    }

    /** Parses a single RFC 7233 byte range (`bytes=start-end`, `bytes=start-`, `bytes=-suffix`). */
    static ByteRange parseSingleByteRange(String header, long fileSize) {
        if (header == null || fileSize <= 0L) {
            return null;
        }
        if (!header.regionMatches(true, 0, "bytes=", 0, 6)) {
            return null;
        }
        String spec = header.substring(6).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) {
            return null;
        }
        int dash = spec.indexOf('-');
        if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) {
            return null;
        }
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();
        try {
            if (startPart.isEmpty()) {
                if (endPart.isEmpty()) {
                    return null;
                }
                long suffixLength = Long.parseLong(endPart);
                if (suffixLength <= 0L) {
                    return null;
                }
                long len = Math.min(suffixLength, fileSize);
                return new ByteRange(fileSize - len, fileSize - 1L);
            }
            long start = Long.parseLong(startPart);
            if (start < 0L || start >= fileSize) {
                return null;
            }
            if (endPart.isEmpty()) {
                return new ByteRange(start, fileSize - 1L);
            }
            long end = Long.parseLong(endPart);
            if (end < start) {
                return null;
            }
            return new ByteRange(start, Math.min(end, fileSize - 1L));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static final class ByteRange {
        final long start;
        final long end;

        ByteRange(long start, long end) {
            this.start = start;
            this.end = end;
        }
    }

    private Users requireUser(AuthUser principal) {
        if (principal == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        Users current = users.getById(principal.getId());
        if (current == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return current;
    }

    private Users resolveUserOrWriteUnauthorized(AuthUser principal, HttpServletResponse response) throws IOException {
        if (principal == null) {
            writeJsonError(response, HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
            return null;
        }
        Users current = users.getById(principal.getId());
        if (current == null) {
            writeJsonError(response, HttpStatus.UNAUTHORIZED, "未登录或登录已过期");
            return null;
        }
        return current;
    }

    private static String buildContentDisposition(String fileName) {
        String safeAscii = fileName == null ? "installer.bin" : fileName.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safeAscii.isEmpty()) {
            safeAscii = "installer.bin";
        }
        try {
            String encoded = URLEncoder.encode(safeAscii, StandardCharsets.UTF_8.name()).replace("+", "%20");
            return "attachment; filename=\"" + safeAscii + "\"; filename*=UTF-8''" + encoded;
        } catch (IOException e) {
            return "attachment; filename=\"" + safeAscii + "\"";
        }
    }

    private static boolean isClientDisconnect(IOException e) {
        String name = e.getClass().getSimpleName();
        if ("ClientAbortException".equals(name)) {
            return true;
        }
        String msg = e.getMessage();
        return msg != null && (msg.contains("Broken pipe") || msg.contains("Connection reset"));
    }

    private static void writeJsonError(HttpServletResponse response, HttpStatus status, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(MAPPER.writeValueAsString(Result.error(status.value(), message)));
    }

    private static <T> ResponseEntity<Result<T>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(Result.<T>error(status.value(), message));
    }
}
