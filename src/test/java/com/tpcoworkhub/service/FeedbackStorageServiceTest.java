package com.tpcoworkhub.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;

class FeedbackStorageServiceTest {
    @TempDir Path tempDir;

    @Test
    void storesValidZipWithCommentAndRejectsOversizeWith413AndTempCleanup() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        assertEquals(10L * 1024L * 1024L, FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES);
        assertEquals(64L * 1024L * 1024L, FeedbackStorageService.MAX_ZIP_UNCOMPRESSED_BYTES);

        byte[] zipBytes = buildZip("manifest.json", "{\"schemaVersion\":2}", "TP Cowork v2");
        FeedbackStorageService.StoredFile stored = storage.storeLogArchiveBytes("issue-1", "att-1", zipBytes);
        assertEquals(zipBytes.length, stored.getByteSize());
        assertEquals(64, stored.getSha256().length());
        assertTrue(Files.isRegularFile(stored.getAbsolutePath()));
        assertEquals(stored.getAbsolutePath(), storage.resolveSafePath(stored.getStoragePath()));

        final long oversize = FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES + 1024L;
        InputStream stream = new InputStream() {
            long rem = oversize;
            @Override public int read() { return rem-- <= 0 ? -1 : 'A'; }
            @Override public int read(byte[] b, int off, int len) {
                if (rem <= 0) return -1;
                int n = (int) Math.min(len, rem);
                for (int i = 0; i < n; i++) b[off + i] = 'A';
                rem -= n; return n;
            }
        };
        FeedbackStorageService.AttachmentException ex = assertThrows(
                FeedbackStorageService.AttachmentException.class, () -> storage.storeLogArchive("issue-big", "att-big", stream));
        assertEquals(413, ex.getStatusCode());
        assertEquals(1L, Files.walk(tempDir).filter(Files::isRegularFile).count());
    }

    @Test
    void rejectsTraversal400AndEntryCountOr64MiBUncompressed413() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        assertEquals(400, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchiveBytes("issue-2", "att-t", buildZip("../escape.txt", "bad", null))).getStatusCode());

        ByteArrayOutputStream many = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(many)) {
            for (int i = 0; i <= FeedbackStorageService.MAX_ZIP_ENTRIES; i++) {
                zos.putNextEntry(new ZipEntry("logs/f-" + i + ".log")); zos.write('x'); zos.closeEntry();
            }
        }
        assertEquals(413, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchiveBytes("issue-3", "att-m", many.toByteArray())).getStatusCode());

        ByteArrayOutputStream bomb = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bomb)) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            zos.putNextEntry(new ZipEntry("logs/bomb.jsonl"));
            byte[] zeros = new byte[1024 * 1024];
            for (int mb = 0; mb < 65; mb++) zos.write(zeros);
            zos.closeEntry();
        }
        assertEquals(413, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchiveBytes("issue-4", "att-b", bomb.toByteArray())).getStatusCode());
    }

    @Test
    void validatesImagesAndReturns413WhenOver2MiB() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
        byte[] jpg = new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0, 1};
        byte[] webp = "RIFF\0\0\0\0WEBPxxxx".getBytes(StandardCharsets.US_ASCII);
        assertEquals("image/png", storage.storeImageBytes("i", "1", png).getContentType());
        assertEquals("image/jpeg", storage.storeImageBytes("i", "2", jpg).getContentType());
        assertEquals("image/webp", storage.storeImageBytes("i", "3", webp).getContentType());
        assertEquals(400, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeImageBytes("i", "bad", "<svg/>12345678".getBytes(StandardCharsets.UTF_8))).getStatusCode());
        byte[] huge = new byte[FeedbackStorageService.MAX_IMAGE_BYTES + 10];
        System.arraycopy(png, 0, huge, 0, png.length);
        assertEquals(413, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeImage("i", "huge", new ByteArrayInputStream(huge))).getStatusCode());
        assertEquals(413, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeImageBytes("i", "huge2", huge)).getStatusCode());
    }

    @Test
    void enforcesTotalDiskQuotaByEvictingOldestAndRejectingUnfittableWith507() throws Exception {
        byte[] zip = buildZip("manifest.json", "{\"schemaVersion\":2,\"note\":\"quota\"}", null);
        long quota = zip.length * 2L + 32L;
        FeedbackStorageService storage = new FeedbackStorageService(tempDir, quota);
        FeedbackStorageService.StoredFile first = storage.storeLogArchiveBytes("issue-old", "att-1", zip);
        Files.setLastModifiedTime(first.getAbsolutePath(), FileTime.fromMillis(1_000_000L));
        FeedbackStorageService.StoredFile second = storage.storeLogArchiveBytes("issue-mid", "att-2", zip);
        Files.setLastModifiedTime(second.getAbsolutePath(), FileTime.fromMillis(2_000_000L));
        FeedbackStorageService.StoredFile third = storage.storeLogArchiveBytes("issue-new", "att-3", zip);
        assertFalse(Files.exists(first.getAbsolutePath()));
        assertTrue(Files.isRegularFile(second.getAbsolutePath()) && Files.isRegularFile(third.getAbsolutePath()));
        assertTrue(storage.calculateUsedBytes() <= quota);

        FeedbackStorageService tiny = new FeedbackStorageService(tempDir.resolve("tiny"), zip.length - 1L);
        assertEquals(507, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> tiny.storeLogArchiveBytes("issue-big", "att-x", zip)).getStatusCode());
        assertEquals(0L, tiny.calculateUsedBytes());
    }

    @Test
    void blocksUnsafePaths() {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath("../outside.zip"));
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath("/etc/passwd"));
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath("a\\b.zip"));
        assertFalse(FeedbackStorageService.isSafeZipEntryPath("logs/../secret.txt"));
        assertTrue(FeedbackStorageService.isSafeZipEntryPath("logs/host.jsonl"));
    }

    private static byte[] buildZip(String name, String content, String comment) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            if (comment != null) zos.setComment(comment);
            zos.putNextEntry(new ZipEntry(name)); zos.write(content.getBytes(StandardCharsets.UTF_8)); zos.closeEntry();
        }
        return out.toByteArray();
    }
}
