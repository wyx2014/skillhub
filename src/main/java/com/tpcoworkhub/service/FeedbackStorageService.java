package com.tpcoworkhub.service;

import lombok.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Enumeration;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Streams feedback attachments (diagnostic ZIP bundles and screenshots) to disk with
 * SHA-256 digests, path-traversal protection, magic-byte validation, and Zip Bomb limits.
 */
@Service
public class FeedbackStorageService {
    public static final String KIND_LOG_ARCHIVE = "log_archive";
    public static final String KIND_IMAGE = "image";
    public static final long MAX_LOG_ARCHIVE_BYTES = 50L * 1024L * 1024L;
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ZIP_ENTRIES = 200;
    public static final long MAX_ZIP_UNCOMPRESSED_BYTES = 256L * 1024L * 1024L;

    private static final int STREAM_BUFFER_SIZE = 8192;
    private static final ZoneId STORAGE_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final Path rootDir;

    @Autowired
    public FeedbackStorageService(
            @org.springframework.beans.factory.annotation.Value("${tpcoworkhub.feedback.storage-dir:./data/feedback-uploads}") String storageDir) {
        this(Paths.get(storageDir));
    }

    public FeedbackStorageService(Path rootDir) {
        this.rootDir = rootDir.toAbsolutePath().normalize();
    }

    public Path getRootDir() {
        return rootDir;
    }

    @Value
    public static class StoredFile {
        String storagePath;
        Path absolutePath;
        long byteSize;
        String sha256;
        String contentType;
        String extension;
    }

    @Value
    public static class ImageFormat {
        String contentType;
        String extension;
    }

    public static class AttachmentException extends RuntimeException {
        private final int statusCode;

        public AttachmentException(int statusCode, String message) {
            super(message);
            this.statusCode = statusCode;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }

    /**
     * Streams a ZIP log archive to disk without buffering the full payload in heap,
     * then validates ZIP structure, entry count, safe entry paths, and decompressed size.
     */
    public StoredFile storeLogArchive(String feedbackId, String attachmentId, InputStream input) throws IOException {
        if (input == null) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
        String relativePath = buildRelativePath(feedbackId, attachmentId, "zip");
        Path targetPath = resolveSafePath(relativePath);
        Files.createDirectories(targetPath.getParent());
        Path tempPath = resolveSafePath(relativePath + ".tmp");

        long byteSize = 0L;
        MessageDigest digest = sha256Digest();
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        try {
            try (OutputStream out = Files.newOutputStream(tempPath)) {
                int read;
                while ((read = input.read(buffer)) != -1) {
                    byteSize += read;
                    if (byteSize > MAX_LOG_ARCHIVE_BYTES) {
                        throw new AttachmentException(413, "诊断包不能超过 50 MB");
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            if (byteSize < 22L) {
                throw new AttachmentException(400, "日志压缩包无效");
            }
            validateZipFile(tempPath);
            Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            return new StoredFile(relativePath, targetPath, byteSize, toHex(digest.digest()), "application/zip", "zip");
        } catch (RuntimeException | IOException error) {
            deletePathQuietly(tempPath);
            throw error;
        }
    }

    public StoredFile storeLogArchiveBytes(String feedbackId, String attachmentId, byte[] bytes) throws IOException {
        if (bytes == null) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
        return storeLogArchive(feedbackId, attachmentId, new ByteArrayInputStream(bytes));
    }

    /**
     * Validates PNG/JPEG/WebP magic bytes and 2 MiB limit, then writes the screenshot to disk.
     */
    public StoredFile storeImage(String feedbackId, String attachmentId, InputStream input) throws IOException {
        if (input == null) {
            throw new AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
        }
        byte[] bytes = readBounded(input, MAX_IMAGE_BYTES);
        if (bytes == null) {
            throw new AttachmentException(400, "截图最多5张，每张不超过2 MB");
        }
        return storeImageBytes(feedbackId, attachmentId, bytes);
    }

    public StoredFile storeImageBytes(String feedbackId, String attachmentId, byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 12 || bytes.length > MAX_IMAGE_BYTES) {
            throw new AttachmentException(400, "截图最多5张，每张不超过2 MB");
        }
        ImageFormat format = detectImageFormat(bytes);
        if (format == null) {
            throw new AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
        }
        String relativePath = buildRelativePath(feedbackId, attachmentId, format.getExtension());
        Path targetPath = resolveSafePath(relativePath);
        Files.createDirectories(targetPath.getParent());
        Path tempPath = resolveSafePath(relativePath + ".tmp");

        MessageDigest digest = sha256Digest();
        digest.update(bytes);
        try {
            Files.write(tempPath, bytes);
            Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            return new StoredFile(relativePath, targetPath, bytes.length, toHex(digest.digest()),
                    format.getContentType(), format.getExtension());
        } catch (RuntimeException | IOException error) {
            deletePathQuietly(tempPath);
            throw error;
        }
    }

    /**
     * Validates an on-disk ZIP file with streaming decompression (supporting ZIP comments & ZIP64)
     * while enforcing entry count, path traversal, and uncompressed Zip Bomb limits.
     */
    public void validateZipFile(Path zipPath) throws IOException {
        if (zipPath == null || !Files.isRegularFile(zipPath)) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
        long fileSize = Files.size(zipPath);
        if (fileSize < 22L) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
        if (fileSize > MAX_LOG_ARCHIVE_BYTES) {
            throw new AttachmentException(413, "诊断包不能超过 50 MB");
        }

        byte[] header = new byte[4];
        try (InputStream in = Files.newInputStream(zipPath)) {
            if (in.read(header) != 4
                    || header[0] != 'P' || header[1] != 'K'
                    || header[2] != 3 || header[3] != 4) {
                throw new AttachmentException(400, "日志压缩包无效");
            }
        }

        byte[] scratch = new byte[STREAM_BUFFER_SIZE];
        int entryCount = 0;
        long totalUncompressed = 0L;
        try (ZipFile zipFile = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                entryCount++;
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw new AttachmentException(400, "日志压缩包内文件数量超过限制");
                }
                if (!isSafeZipEntryPath(entry.getName())) {
                    throw new AttachmentException(400, "日志压缩包包含非法路径");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                try (InputStream entryStream = new BufferedInputStream(zipFile.getInputStream(entry), STREAM_BUFFER_SIZE)) {
                    int read;
                    while ((read = entryStream.read(scratch)) != -1) {
                        totalUncompressed += read;
                        if (totalUncompressed > MAX_ZIP_UNCOMPRESSED_BYTES) {
                            throw new AttachmentException(400, "日志压缩包解压后超过限制");
                        }
                    }
                }
            }
        } catch (AttachmentException error) {
            throw error;
        } catch (ZipException | IllegalArgumentException error) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
        if (entryCount == 0) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
    }

    /**
     * Resolves a stored relative path safely inside rootDir and rejects traversal attempts.
     */
    public Path resolveSafePath(String storagePath) {
        if (storagePath == null) {
            throw new AttachmentException(400, "附件路径无效");
        }
        String cleaned = storagePath.trim();
        if (cleaned.isEmpty() || cleaned.indexOf('\0') >= 0 || cleaned.indexOf('\\') >= 0
                || cleaned.startsWith("/") || cleaned.contains("..")) {
            throw new AttachmentException(400, "附件路径无效");
        }
        Path resolved = rootDir.resolve(cleaned).normalize();
        if (!resolved.startsWith(rootDir) || resolved.equals(rootDir)) {
            throw new AttachmentException(400, "附件路径无效");
        }
        return resolved;
    }

    public void deleteQuietly(String storagePath) {
        if (storagePath == null || storagePath.trim().isEmpty()) {
            return;
        }
        try {
            deletePathQuietly(resolveSafePath(storagePath));
        } catch (RuntimeException ignored) {
            // Ignore malformed paths during best-effort cleanup.
        }
    }

    public static boolean isSafeZipEntryPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return false;
        }
        if (rawPath.indexOf('\0') >= 0 || rawPath.indexOf('\\') >= 0 || rawPath.indexOf(':') >= 0) {
            return false;
        }
        if (rawPath.startsWith("/")) {
            return false;
        }
        String normalized = rawPath.endsWith("/") ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        if (normalized.isEmpty()) {
            return false;
        }
        String[] segments = normalized.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    public static ImageFormat detectImageFormat(byte[] bytes) {
        if (bytes == null || bytes.length < 12) {
            return null;
        }
        if ((bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10) {
            return new ImageFormat("image/png", "png");
        }
        if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return new ImageFormat("image/jpeg", "jpg");
        }
        if ("RIFF".equals(new String(bytes, 0, 4, StandardCharsets.US_ASCII))
                && "WEBP".equals(new String(bytes, 8, 4, StandardCharsets.US_ASCII))) {
            return new ImageFormat("image/webp", "webp");
        }
        return null;
    }

    public static String sanitizeFilename(String rawName, String fallback) {
        if (rawName == null) {
            return fallback;
        }
        String trimmed = rawName.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        StringBuilder cleaned = new StringBuilder();
        for (int i = 0; i < base.length() && cleaned.length() < 120; i++) {
            char c = base.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
                cleaned.append(c);
            } else {
                cleaned.append('_');
            }
        }
        String result = cleaned.toString().replaceAll("^\\.+", "");
        return result.isEmpty() ? fallback : result;
    }

    private String buildRelativePath(String feedbackId, String attachmentId, String extension) {
        String safeFeedbackId = requireSafeSegment(feedbackId);
        String safeAttachmentId = requireSafeSegment(attachmentId);
        String safeExt = requireSafeSegment(extension).toLowerCase(Locale.ROOT);
        ZonedDateTime now = Instant.now().atZone(STORAGE_ZONE);
        String year = String.format(Locale.ROOT, "%04d", now.getYear());
        String month = String.format(Locale.ROOT, "%02d", now.getMonthValue());
        return year + "/" + month + "/" + safeFeedbackId + "/" + safeAttachmentId + "." + safeExt;
    }

    private static String requireSafeSegment(String segment) {
        if (segment == null) {
            throw new AttachmentException(400, "附件路径无效");
        }
        String trimmed = segment.trim();
        if (!SAFE_SEGMENT.matcher(trimmed).matches() || ".".equals(trimmed) || "..".equals(trimmed)
                || trimmed.contains("..")) {
            throw new AttachmentException(400, "附件路径无效");
        }
        return trimmed;
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[STREAM_BUFFER_SIZE];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static void deletePathQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup of temp or replaced files.
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", error);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = HEX[value >>> 4];
            out[i * 2 + 1] = HEX[value & 0x0f];
        }
        return new String(out);
    }
}
