package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Manages chunked installer uploads, constant-memory streaming assembly with SHA-256 verification,
 * path-traversal isolation, and lazy cleanup of stale (>24h) incomplete uploads.
 */
@Service
public class ClientReleaseStorageService {

    private static final Logger log = LoggerFactory.getLogger(ClientReleaseStorageService.class);

    public static final String PLATFORM_WINDOWS = "windows";
    public static final String PLATFORM_LINUX = "linux";
    public static final String PLATFORM_MACOS = "macos";
    public static final String ARCH_X64 = "x64";
    public static final String ARCH_ARM64 = "arm64";

    public static final long DEFAULT_MAX_FILE_BYTES = 1073741824L;
    public static final long DEFAULT_CHUNK_SIZE_BYTES = 5242880L;
    public static final long DEFAULT_STALE_UPLOAD_TTL_MS = 24L * 60L * 60L * 1000L;

    private static final String UPLOADS_DIR = ".uploads";
    private static final String META_FILE = "meta.json";
    private static final int STREAM_BUFFER_SIZE = 65536;
    private static final int MAX_FILENAME_LENGTH = 200;
    private static final Pattern SAFE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final Path rootDir;
    private final long maxFileBytes;
    private final long chunkSizeBytes;
    private final long staleUploadTtlMs;
    private final Clock clock;
    private final ObjectMapper objectMapper;

    @Autowired
    public ClientReleaseStorageService(
            @Value("${tpcoworkhub.releases.storage-dir:./data/release-packages}") String storageDir,
            @Value("${tpcoworkhub.releases.max-file-bytes:1073741824}") long maxFileBytes,
            @Value("${tpcoworkhub.releases.chunk-size-bytes:5242880}") long chunkSizeBytes) {
        this(Paths.get(storageDir), maxFileBytes, chunkSizeBytes, DEFAULT_STALE_UPLOAD_TTL_MS, Clock.systemUTC());
    }

    public ClientReleaseStorageService(Path rootDir, long maxFileBytes, long chunkSizeBytes) {
        this(rootDir, maxFileBytes, chunkSizeBytes, DEFAULT_STALE_UPLOAD_TTL_MS, Clock.systemUTC());
    }

    public ClientReleaseStorageService(
            Path rootDir,
            long maxFileBytes,
            long chunkSizeBytes,
            long staleUploadTtlMs,
            Clock clock) {
        if (maxFileBytes <= 0L) {
            throw new IllegalArgumentException("max-file-bytes must be positive");
        }
        if (chunkSizeBytes <= 0L) {
            throw new IllegalArgumentException("chunk-size-bytes must be positive");
        }
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.maxFileBytes = maxFileBytes;
        this.chunkSizeBytes = chunkSizeBytes;
        this.staleUploadTtlMs = Math.max(1000L, staleUploadTtlMs);
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.objectMapper = new ObjectMapper();
    }

    public Path getRootDir() {
        return rootDir;
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public long getChunkSizeBytes() {
        return chunkSizeBytes;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UploadSession {
        private String uploadId;
        private String platform;
        private String arch;
        private String fileName;
        private long expectedFileSize;
        private long chunkSize;
        private int totalChunks;
        private String createdBy;
        private long createdAt;
    }

    @Data
    @AllArgsConstructor
    public static class AssembledPackage {
        private String storagePath;
        private Path absolutePath;
        private long fileSize;
        private String sha256;
    }

    public static class StorageException extends RuntimeException {
        private final int statusCode;

        public StorageException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }

    public static String normalizePlatform(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new StorageException(400, "platform 不能为空");
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (PLATFORM_WINDOWS.equals(lower) || PLATFORM_LINUX.equals(lower) || PLATFORM_MACOS.equals(lower)) {
            return lower;
        }
        throw new StorageException(400, "不支持的目标平台，仅允许 windows、linux 或 macos");
    }

    public static String normalizeArch(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return ARCH_X64;
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (ARCH_X64.equals(lower) || ARCH_ARM64.equals(lower)) {
            return lower;
        }
        throw new StorageException(400, "不支持的架构类型，仅允许 x64 或 arm64");
    }

    /**
     * Rejects path traversal attempts and enforces platform-specific installer extensions:
     * windows -> .exe, linux -> .deb, macos -> .dmg/.zip.
     */
    public static String sanitizeAndValidateFileName(String platform, String rawFileName) {
        String normalizedPlatform = normalizePlatform(platform);
        if (rawFileName == null || rawFileName.trim().isEmpty()) {
            throw new StorageException(400, "文件名不能为空");
        }
        String trimmed = rawFileName.trim();
        if (trimmed.indexOf('\0') >= 0
                || trimmed.indexOf('/') >= 0
                || trimmed.indexOf('\\') >= 0
                || trimmed.indexOf(':') >= 0
                || trimmed.indexOf('\r') >= 0
                || trimmed.indexOf('\n') >= 0
                || trimmed.contains("..")
                || trimmed.startsWith(".")) {
            throw new StorageException(400, "文件名包含非法路径或特殊字符");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < trimmed.length() && sb.length() < MAX_FILENAME_LENGTH; i++) {
            char c = trimmed.charAt(i);
            boolean safe = (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.'
                    || c == '_'
                    || c == '-';
            sb.append(safe ? c : '_');
        }
        String cleaned = sb.toString().replaceAll("_{2,}", "_").replaceAll("^\\.+", "");
        if (cleaned.isEmpty() || cleaned.contains("..")) {
            throw new StorageException(400, "文件名无效");
        }
        int dot = cleaned.lastIndexOf('.');
        if (dot <= 0 || dot == cleaned.length() - 1) {
            throw new StorageException(400, "文件名缺少有效扩展名");
        }
        String ext = cleaned.substring(dot).toLowerCase(Locale.ROOT);
        boolean allowed;
        if (PLATFORM_WINDOWS.equals(normalizedPlatform)) {
            allowed = ".exe".equals(ext);
        } else if (PLATFORM_LINUX.equals(normalizedPlatform)) {
            allowed = ".deb".equals(ext);
        } else {
            allowed = ".dmg".equals(ext) || ".zip".equals(ext);
        }
        if (!allowed) {
            throw new StorageException(400, "安装包扩展名与所选平台不匹配");
        }
        return cleaned.substring(0, dot) + ext;
    }

    public UploadSession initUpload(String platform, String arch, String rawFileName, long fileSize, String createdBy)
            throws IOException {
        cleanupStaleUploads();
        String normalizedPlatform = normalizePlatform(platform);
        String normalizedArch = normalizeArch(arch);
        String safeFileName = sanitizeAndValidateFileName(normalizedPlatform, rawFileName);
        if (fileSize <= 0L) {
            throw new StorageException(400, "文件大小必须大于 0");
        }
        if (fileSize > maxFileBytes) {
            throw new StorageException(413, "安装包大小超过上限");
        }
        long chunkCountLong = (fileSize + chunkSizeBytes - 1L) / chunkSizeBytes;
        if (chunkCountLong <= 0L || chunkCountLong > 10000L) {
            throw new StorageException(400, "分片数量超出允许范围");
        }
        int totalChunks = (int) chunkCountLong;
        String uploadId = UUID.randomUUID().toString();
        Path uploadDir = resolveUploadDir(uploadId);
        Files.createDirectories(uploadDir);

        UploadSession session = new UploadSession(
                uploadId,
                normalizedPlatform,
                normalizedArch,
                safeFileName,
                fileSize,
                chunkSizeBytes,
                totalChunks,
                createdBy,
                clock.millis());
        byte[] metaBytes = objectMapper.writeValueAsBytes(session);
        Path metaTmp = uploadDir.resolve(META_FILE + ".tmp");
        Path metaPath = uploadDir.resolve(META_FILE);
        Files.write(metaTmp, metaBytes);
        Files.move(metaTmp, metaPath, StandardCopyOption.REPLACE_EXISTING);
        return session;
    }

    public UploadSession loadUploadSession(String uploadId) throws IOException {
        Path uploadDir = resolveUploadDir(uploadId);
        Path metaPath = uploadDir.resolve(META_FILE);
        if (!Files.isRegularFile(metaPath)) {
            throw new StorageException(404, "上传任务不存在或已过期");
        }
        UploadSession session = objectMapper.readValue(
                new String(Files.readAllBytes(metaPath), StandardCharsets.UTF_8),
                UploadSession.class);
        if (clock.millis() - session.getCreatedAt() > staleUploadTtlMs) {
            deleteDirectoryQuietly(uploadDir);
            throw new StorageException(404, "上传任务不存在或已过期");
        }
        return session;
    }

    public long saveChunk(String uploadId, int index, InputStream input, long declaredContentLength) throws IOException {
        UploadSession session = loadUploadSession(uploadId);
        if (index < 0 || index >= session.getTotalChunks()) {
            throw new StorageException(400, "分片索引超出范围");
        }
        if (declaredContentLength > session.getChunkSize()) {
            throw new StorageException(413, "单个分片大小超过限制");
        }
        if (input == null) {
            throw new StorageException(400, "分片数据不能为空");
        }

        Path uploadDir = resolveUploadDir(uploadId);
        Path chunkPath = uploadDir.resolve(chunkFileName(index));
        Path tempPath = uploadDir.resolve(chunkFileName(index) + ".part");
        long written = 0L;
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(tempPath)) {
                int read;
                while ((read = input.read(buffer)) != -1) {
                    written += read;
                    if (written > session.getChunkSize()) {
                        throw new StorageException(413, "单个分片大小超过限制");
                    }
                    out.write(buffer, 0, read);
                }
            }
            if (written <= 0L) {
                throw new StorageException(400, "分片数据不能为空");
            }
            Files.move(tempPath, chunkPath, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            return written;
        } finally {
            if (!moved) {
                deleteFileQuietly(tempPath);
            }
        }
    }

    public AssembledPackage assembleUpload(String uploadId, String releaseId, Integer expectedTotalChunks)
            throws IOException {
        UploadSession session = loadUploadSession(uploadId);
        if (expectedTotalChunks != null && expectedTotalChunks.intValue() != session.getTotalChunks()) {
            throw new StorageException(400, "分片总数不匹配");
        }
        validateSafeId(releaseId, "发布记录 ID 无效");

        Path uploadDir = resolveUploadDir(uploadId);
        long expectedTotal = 0L;
        for (int i = 0; i < session.getTotalChunks(); i++) {
            Path chunk = uploadDir.resolve(chunkFileName(i));
            if (!Files.isRegularFile(chunk)) {
                throw new StorageException(400, "缺少分片 #" + i + "，请重试上传");
            }
            expectedTotal += Files.size(chunk);
            if (expectedTotal > maxFileBytes) {
                throw new StorageException(413, "合并后安装包大小超过上限");
            }
        }
        if (expectedTotal != session.getExpectedFileSize()) {
            throw new StorageException(400, "合并后文件大小与初始化声明不一致");
        }

        String relPath = session.getPlatform() + "/" + session.getArch() + "/" + releaseId + "/" + session.getFileName();
        Path targetPath = resolveSafePath(relPath);
        Path assemblingPath = resolveSafePath(relPath + ".assembling");
        Files.createDirectories(targetPath.getParent());

        MessageDigest digest = sha256Digest();
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        long mergedSize = 0L;
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(assemblingPath)) {
                for (int i = 0; i < session.getTotalChunks(); i++) {
                    Path chunk = uploadDir.resolve(chunkFileName(i));
                    try (InputStream in = Files.newInputStream(chunk)) {
                        int read;
                        while ((read = in.read(buffer)) != -1) {
                            mergedSize += read;
                            if (mergedSize > maxFileBytes) {
                                throw new StorageException(413, "合并后安装包大小超过上限");
                            }
                            digest.update(buffer, 0, read);
                            out.write(buffer, 0, read);
                        }
                    }
                }
            }
            if (mergedSize != session.getExpectedFileSize()) {
                throw new StorageException(400, "合并后文件大小与初始化声明不一致");
            }
            Files.move(assemblingPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            return new AssembledPackage(relPath, targetPath, mergedSize, toHex(digest.digest()));
        } finally {
            if (!moved) {
                deleteFileQuietly(assemblingPath);
            }
        }
    }

    public Path resolveSafePath(String storagePath) {
        if (storagePath == null) {
            throw new StorageException(400, "安装包存储路径无效");
        }
        String cleaned = storagePath.trim();
        if (cleaned.isEmpty()
                || cleaned.indexOf('\0') >= 0
                || cleaned.indexOf('\\') >= 0
                || cleaned.indexOf(':') >= 0
                || cleaned.startsWith("/")
                || cleaned.contains("..")
                || cleaned.startsWith(UPLOADS_DIR + "/")
                || UPLOADS_DIR.equals(cleaned)) {
            throw new StorageException(400, "安装包存储路径无效");
        }
        Path resolved = rootDir.resolve(cleaned).normalize();
        if (!resolved.startsWith(rootDir) || resolved.equals(rootDir)) {
            throw new StorageException(400, "安装包存储路径无效");
        }
        Path uploadsRoot = rootDir.resolve(UPLOADS_DIR).normalize();
        if (resolved.startsWith(uploadsRoot)) {
            throw new StorageException(400, "安装包存储路径无效");
        }
        return resolved;
    }

    public void deleteUploadSessionQuietly(String uploadId) {
        if (uploadId == null || !SAFE_ID_PATTERN.matcher(uploadId.trim()).matches()) {
            return;
        }
        try {
            deleteDirectoryQuietly(resolveUploadDir(uploadId));
        } catch (RuntimeException ignored) {
            // best-effort cleanup
        }
    }

    public void deletePackageQuietly(String storagePath) {
        if (storagePath == null || storagePath.trim().isEmpty()) {
            return;
        }
        try {
            Path resolved = resolveSafePath(storagePath);
            deleteFileQuietly(resolved);
            pruneEmptyParents(resolved.getParent());
        } catch (RuntimeException ignored) {
            // best-effort cleanup
        }
    }

    public int cleanupStaleUploads() {
        Path uploadsRoot = rootDir.resolve(UPLOADS_DIR).normalize();
        if (!Files.isDirectory(uploadsRoot)) {
            return 0;
        }
        long now = clock.millis();
        int removed = 0;
        List<Path> children;
        try (Stream<Path> list = Files.list(uploadsRoot)) {
            children = list.collect(Collectors.toList());
        } catch (IOException e) {
            log.warn("Failed to scan stale release uploads: {}", e.getMessage());
            return 0;
        }
        for (Path entry : children) {
            if (!Files.isDirectory(entry)) {
                continue;
            }
            long timestamp = readUploadTimestamp(entry);
            if (now - timestamp > staleUploadTtlMs) {
                deleteDirectoryQuietly(entry);
                removed++;
            }
        }
        return removed;
    }

    private long readUploadTimestamp(Path uploadDir) {
        Path meta = uploadDir.resolve(META_FILE);
        if (Files.isRegularFile(meta)) {
            try {
                UploadSession session = objectMapper.readValue(
                        new String(Files.readAllBytes(meta), StandardCharsets.UTF_8),
                        UploadSession.class);
                if (session.getCreatedAt() > 0L) {
                    return session.getCreatedAt();
                }
            } catch (IOException ignored) {
                // fall back to directory modified time
            }
        }
        try {
            return Files.getLastModifiedTime(uploadDir).toMillis();
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private Path resolveUploadDir(String uploadId) {
        String id = validateSafeId(uploadId, "uploadId 无效");
        Path uploadsRoot = rootDir.resolve(UPLOADS_DIR).normalize();
        Path resolved = uploadsRoot.resolve(id).normalize();
        if (!resolved.startsWith(uploadsRoot) || resolved.equals(uploadsRoot)) {
            throw new StorageException(400, "uploadId 无效");
        }
        return resolved;
    }

    private static String validateSafeId(String raw, String errorMessage) {
        String trimmed = raw == null ? "" : raw.trim();
        if (!SAFE_ID_PATTERN.matcher(trimmed).matches() || trimmed.contains("..")) {
            throw new StorageException(400, errorMessage);
        }
        return trimmed;
    }

    private static String chunkFileName(int index) {
        return String.format(Locale.ROOT, "chunk-%06d", index);
    }

    private void pruneEmptyParents(Path dir) {
        for (Path cur = dir; cur != null && cur.startsWith(rootDir) && !cur.equals(rootDir); cur = cur.getParent()) {
            try (Stream<Path> list = Files.list(cur)) {
                if (list.findAny().isPresent()) {
                    break;
                }
            } catch (IOException ignored) {
                break;
            }
            try {
                Files.deleteIfExists(cur);
            } catch (IOException ignored) {
                break;
            }
        }
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList());
            for (Path p : paths) {
                deleteFileQuietly(p);
            }
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    private static void deleteFileQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0f];
        }
        return new String(out);
    }
}
