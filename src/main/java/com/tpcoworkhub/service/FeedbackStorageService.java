package com.tpcoworkhub.service;

import lombok.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Streams feedback attachments (ZIP <= 10 MiB, images <= 2 MiB) to disk with SHA-256 digests,
 * path-traversal protection, magic-byte validation, Zip Bomb limits, and total disk quota control.
 */
@Service
public class FeedbackStorageService {
    private static final Logger log = LoggerFactory.getLogger(FeedbackStorageService.class);

    public static final String KIND_LOG_ARCHIVE = "log_archive";
    public static final String KIND_IMAGE = "image";
    public static final long MAX_LOG_ARCHIVE_BYTES = 10L * 1024L * 1024L;
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ZIP_ENTRIES = 200;
    public static final long MAX_ZIP_UNCOMPRESSED_BYTES = 64L * 1024L * 1024L;
    public static final long DEFAULT_MAX_STORAGE_BYTES = 2L * 1024L * 1024L * 1024L;

    private static final int BUFFER_SIZE = 8192;
    private static final ZoneId STORAGE_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final Path rootDir;
    private final long maxStorageBytes;
    private final Object quotaLock = new Object();

    @Autowired
    public FeedbackStorageService(
            @org.springframework.beans.factory.annotation.Value("${tpcoworkhub.feedback.storage-dir:./data/feedback-uploads}") String storageDir,
            @org.springframework.beans.factory.annotation.Value("${tpcoworkhub.feedback.max-storage-bytes:2147483648}") long maxStorageBytes) {
        this(Paths.get(storageDir), maxStorageBytes);
    }

    public FeedbackStorageService(Path rootDir) {
        this(rootDir, DEFAULT_MAX_STORAGE_BYTES);
    }

    public FeedbackStorageService(Path rootDir, long maxStorageBytes) {
        if (maxStorageBytes <= 0L) throw new IllegalArgumentException("max-storage-bytes must be positive");
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.maxStorageBytes = maxStorageBytes;
    }

    public Path getRootDir() { return rootDir; }
    public long getMaxStorageBytes() { return maxStorageBytes; }

    @Value public static class StoredFile {
        String storagePath; Path absolutePath; long byteSize; String sha256; String contentType; String extension;
    }

    @Value public static class ImageFormat { String contentType; String extension; }

    public static class AttachmentException extends RuntimeException {
        private final int statusCode;
        public AttachmentException(int statusCode, String message) { super(message); this.statusCode = statusCode; }
        public int getStatusCode() { return statusCode; }
    }

    public StoredFile storeLogArchive(String feedbackId, String attachmentId, InputStream input) throws IOException {
        if (input == null) throw new AttachmentException(400, "日志压缩包无效");
        String rel = buildRelativePath(feedbackId, attachmentId, "zip");
        Path target = resolveSafePath(rel), temp = resolveSafePath(rel + ".tmp");
        Files.createDirectories(target.getParent());
        long byteSize = 0L;
        MessageDigest digest = sha256Digest();
        byte[] buf = new byte[BUFFER_SIZE];
        boolean moved = false;
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                int read;
                while ((read = input.read(buf)) != -1) {
                    if ((byteSize += read) > MAX_LOG_ARCHIVE_BYTES) throw new AttachmentException(413, "诊断包不能超过 10 MB");
                    digest.update(buf, 0, read);
                    out.write(buf, 0, read);
                }
            }
            if (byteSize < 22L) throw new AttachmentException(400, "日志压缩包无效");
            validateZipFile(temp);
            moved = commitWithQuota(temp, target, byteSize);
            return new StoredFile(rel, target, byteSize, toHex(digest.digest()), "application/zip", "zip");
        } finally {
            if (!moved) deletePathQuietly(temp);
        }
    }

    public StoredFile storeLogArchiveBytes(String feedbackId, String attachmentId, byte[] bytes) throws IOException {
        if (bytes == null) throw new AttachmentException(400, "日志压缩包无效");
        return storeLogArchive(feedbackId, attachmentId, new ByteArrayInputStream(bytes));
    }

    public StoredFile storeImage(String feedbackId, String attachmentId, InputStream input) throws IOException {
        if (input == null) throw new AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
        byte[] bytes = readBounded(input, MAX_IMAGE_BYTES);
        if (bytes == null) throw new AttachmentException(413, "单张截图不能超过 2 MB");
        return storeImageBytes(feedbackId, attachmentId, bytes);
    }

    public StoredFile storeImageBytes(String feedbackId, String attachmentId, byte[] bytes) throws IOException {
        if (bytes == null || bytes.length < 12) throw new AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
        if (bytes.length > MAX_IMAGE_BYTES) throw new AttachmentException(413, "单张截图不能超过 2 MB");
        ImageFormat fmt = detectImageFormat(bytes);
        if (fmt == null) throw new AttachmentException(400, "截图仅支持 PNG、JPEG 或 WebP");
        String rel = buildRelativePath(feedbackId, attachmentId, fmt.getExtension());
        Path target = resolveSafePath(rel), temp = resolveSafePath(rel + ".tmp");
        Files.createDirectories(target.getParent());
        MessageDigest digest = sha256Digest();
        digest.update(bytes);
        boolean moved = false;
        try {
            Files.write(temp, bytes);
            moved = commitWithQuota(temp, target, bytes.length);
            return new StoredFile(rel, target, bytes.length, toHex(digest.digest()), fmt.getContentType(), fmt.getExtension());
        } finally {
            if (!moved) deletePathQuietly(temp);
        }
    }

    public void validateZipFile(Path zipPath) throws IOException {
        if (zipPath == null || !Files.isRegularFile(zipPath)) throw new AttachmentException(400, "日志压缩包无效");
        long fileSize = Files.size(zipPath);
        if (fileSize < 22L) throw new AttachmentException(400, "日志压缩包无效");
        if (fileSize > MAX_LOG_ARCHIVE_BYTES) throw new AttachmentException(413, "诊断包不能超过 10 MB");
        byte[] header = new byte[4];
        try (InputStream in = Files.newInputStream(zipPath)) {
            if (in.read(header) != 4 || header[0] != 'P' || header[1] != 'K' || header[2] != 3 || header[3] != 4) {
                throw new AttachmentException(400, "日志压缩包无效");
            }
        }
        byte[] scratch = new byte[BUFFER_SIZE];
        int entryCount = 0;
        long totalUncompressed = 0L;
        try (ZipFile zipFile = new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++entryCount > MAX_ZIP_ENTRIES) throw new AttachmentException(413, "日志压缩包内文件数量超过限制");
                if (!isSafeZipEntryPath(entry.getName())) throw new AttachmentException(400, "日志压缩包包含非法路径");
                if (entry.isDirectory()) continue;
                try (InputStream es = new BufferedInputStream(zipFile.getInputStream(entry), BUFFER_SIZE)) {
                    int read;
                    while ((read = es.read(scratch)) != -1) {
                        if ((totalUncompressed += read) > MAX_ZIP_UNCOMPRESSED_BYTES) {
                            throw new AttachmentException(413, "日志压缩包解压后不能超过 64 MB");
                        }
                    }
                }
            }
        } catch (AttachmentException error) {
            throw error;
        } catch (ZipException | IllegalArgumentException error) {
            throw new AttachmentException(400, "日志压缩包无效");
        }
        if (entryCount == 0) throw new AttachmentException(400, "日志压缩包无效");
    }

    public long calculateUsedBytes() throws IOException {
        if (!Files.exists(rootDir)) return 0L;
        long total = 0L;
        for (Path p : listRegularFiles()) {
            try { total += Files.size(p); } catch (IOException ignored) { /* concurrently removed */ }
        }
        return total;
    }

    public Path resolveSafePath(String storagePath) {
        if (storagePath == null) throw new AttachmentException(400, "附件路径无效");
        String cleaned = storagePath.trim();
        if (cleaned.isEmpty() || cleaned.indexOf('\0') >= 0 || cleaned.indexOf('\\') >= 0
                || cleaned.startsWith("/") || cleaned.contains("..")) {
            throw new AttachmentException(400, "附件路径无效");
        }
        Path resolved = rootDir.resolve(cleaned).normalize();
        if (!resolved.startsWith(rootDir) || resolved.equals(rootDir)) throw new AttachmentException(400, "附件路径无效");
        return resolved;
    }

    public void deleteQuietly(String storagePath) {
        if (storagePath == null || storagePath.trim().isEmpty()) return;
        try {
            Path resolved = resolveSafePath(storagePath);
            deletePathQuietly(resolved);
            pruneEmptyParents(resolved.getParent());
        } catch (RuntimeException ignored) { /* best-effort cleanup */ }
    }

    private boolean commitWithQuota(Path temp, Path target, long incomingBytes) throws IOException {
        synchronized (quotaLock) {
            enforceStorageQuota(incomingBytes, target.getParent(), temp);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            return true;
        }
    }

    private void enforceStorageQuota(long incomingBytes, Path protectedDir, Path tempPath) throws IOException {
        if (incomingBytes > maxStorageBytes) {
            log.error("Feedback attachment ({} B) exceeds total quota ({} B)", incomingBytes, maxStorageBytes);
            throw new AttachmentException(507, "反馈附件存储空间已达上限，请联系管理员清理");
        }
        if (!Files.exists(rootDir)) return;
        List<DiskEntry> candidates = new ArrayList<>();
        long used = 0L;
        for (Path p : listRegularFiles()) {
            if (p.equals(tempPath)) continue;
            long size, mod;
            try { size = Files.size(p); mod = Files.getLastModifiedTime(p).toMillis(); } catch (IOException ignored) { continue; }
            used += size;
            if (protectedDir == null || !p.startsWith(protectedDir)) candidates.add(new DiskEntry(p, size, mod));
        }
        if (used + incomingBytes <= maxStorageBytes) return;
        candidates.sort(Comparator.comparingLong((DiskEntry e) -> e.modified).thenComparing(e -> e.path.toString()));
        for (DiskEntry c : candidates) {
            if (used + incomingBytes <= maxStorageBytes) break;
            if (Files.deleteIfExists(c.path)) {
                used -= c.size;
                pruneEmptyParents(c.path.getParent());
                log.warn("Evicted oldest feedback attachment {} ({} B) for quota {} B",
                        rootDir.relativize(c.path), c.size, maxStorageBytes);
            }
        }
        if (used + incomingBytes > maxStorageBytes) {
            log.error("Feedback storage quota exceeded: used={}, incoming={}, max={}", used, incomingBytes, maxStorageBytes);
            throw new AttachmentException(507, "反馈附件存储空间已达上限，请联系管理员清理");
        }
    }

    private List<Path> listRegularFiles() throws IOException {
        List<Path> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(rootDir)) {
            walk.filter(p -> Files.isRegularFile(p) && !p.getFileName().toString().endsWith(".tmp")).forEach(out::add);
        }
        return out;
    }

    private void pruneEmptyParents(Path dir) {
        for (Path cur = dir; cur != null && cur.startsWith(rootDir) && !cur.equals(rootDir); cur = cur.getParent()) {
            try (Stream<Path> list = Files.list(cur)) { if (list.findAny().isPresent()) break; } catch (IOException ignored) { break; }
            try { Files.deleteIfExists(cur); } catch (IOException ignored) { break; }
        }
    }

    private static class DiskEntry {
        final Path path; final long size, modified;
        DiskEntry(Path path, long size, long modified) { this.path = path; this.size = size; this.modified = modified; }
    }

    public static boolean isSafeZipEntryPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.indexOf('\0') >= 0
                || rawPath.indexOf('\\') >= 0 || rawPath.indexOf(':') >= 0 || rawPath.startsWith("/")) return false;
        String norm = rawPath.endsWith("/") ? rawPath.substring(0, rawPath.length() - 1) : rawPath;
        if (norm.isEmpty()) return false;
        for (String seg : norm.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) return false;
        }
        return true;
    }

    public static ImageFormat detectImageFormat(byte[] bytes) {
        if (bytes == null || bytes.length < 12) return null;
        if ((bytes[0] & 0xff) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                && bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10) return new ImageFormat("image/png", "png");
        if ((bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) return new ImageFormat("image/jpeg", "jpg");
        if ("RIFF".equals(new String(bytes, 0, 4, StandardCharsets.US_ASCII))
                && "WEBP".equals(new String(bytes, 8, 4, StandardCharsets.US_ASCII))) return new ImageFormat("image/webp", "webp");
        return null;
    }

    public static String sanitizeFilename(String rawName, String fallback) {
        if (rawName == null) return fallback;
        String trimmed = rawName.trim();
        String base = trimmed.substring(Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\')) + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length() && sb.length() < 120; i++) {
            char c = base.charAt(i);
            sb.append((Character.isLetterOrDigit(c) && c < 128) || c == '.' || c == '_' || c == '-' ? c : '_');
        }
        String res = sb.toString().replaceAll("^\\.+", "");
        return res.isEmpty() ? fallback : res;
    }

    private String buildRelativePath(String feedbackId, String attachmentId, String ext) {
        ZonedDateTime now = Instant.now().atZone(STORAGE_ZONE);
        return String.format(Locale.ROOT, "%04d/%02d/%s/%s.%s", now.getYear(), now.getMonthValue(),
                requireSafeSegment(feedbackId), requireSafeSegment(attachmentId),
                requireSafeSegment(ext).toLowerCase(Locale.ROOT));
    }

    private static String requireSafeSegment(String seg) {
        String trimmed = seg == null ? "" : seg.trim();
        if (!SAFE_SEGMENT.matcher(trimmed).matches() || ".".equals(trimmed) || "..".equals(trimmed) || trimmed.contains("..")) {
            throw new AttachmentException(400, "附件路径无效");
        }
        return trimmed;
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER_SIZE];
        int total = 0, read;
        while ((read = in.read(buf)) != -1) {
            if ((total += read) > maxBytes) return null;
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    private static void deletePathQuietly(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); } catch (IOException ignored) { /* best-effort cleanup */ }
    }

    private static MessageDigest sha256Digest() {
        try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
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
