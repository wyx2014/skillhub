package com.tpcoworkhub.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class FeedbackStorageServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void storesValidZipWithCommentAndComputesDigestWithoutTraversal() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            zos.setComment("TP Cowork v2 diagnostics archive");
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write("{\"schemaVersion\":2}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        byte[] zipBytes = out.toByteArray();

        FeedbackStorageService.StoredFile stored = storage.storeLogArchiveBytes("issue-1", "att-1", zipBytes);
        assertEquals(zipBytes.length, stored.getByteSize());
        assertEquals(64, stored.getSha256().length());
        assertEquals("application/zip", stored.getContentType());
        assertTrue(Files.isRegularFile(stored.getAbsolutePath()));
        assertTrue(stored.getAbsolutePath().startsWith(tempDir.toAbsolutePath().normalize()));
        assertEquals(stored.getAbsolutePath(), storage.resolveSafePath(stored.getStoragePath()));
    }

    @Test
    void rejectsOversizedArchiveWith413AndCleansUpTempFile() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        final long oversize = FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES + 1024L;
        InputStream stream = new InputStream() {
            long remaining = oversize;

            @Override
            public int read() {
                if (remaining <= 0) return -1;
                remaining--;
                return 'A';
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (remaining <= 0) return -1;
                int count = (int) Math.min(len, remaining);
                for (int i = 0; i < count; i++) b[off + i] = 'A';
                remaining -= count;
                return count;
            }
        };

        FeedbackStorageService.AttachmentException ex = assertThrows(
                FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchive("issue-big", "att-big", stream)
        );
        assertEquals(413, ex.getStatusCode());
        long lingering = Files.walk(tempDir).filter(Files::isRegularFile).count();
        assertEquals(0L, lingering);
    }

    @Test
    void rejectsZipWithPathTraversalAndTooManyEntriesAndZipBomb() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);

        // Path traversal entry
        ByteArrayOutputStream traversal = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(traversal)) {
            zos.putNextEntry(new ZipEntry("../escape.txt"));
            zos.write("bad".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        FeedbackStorageService.AttachmentException exTraversal = assertThrows(
                FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchiveBytes("issue-2", "att-t", traversal.toByteArray())
        );
        assertEquals(400, exTraversal.getStatusCode());

        // > 200 entries
        ByteArrayOutputStream many = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(many)) {
            for (int i = 0; i < FeedbackStorageService.MAX_ZIP_ENTRIES + 1; i++) {
                zos.putNextEntry(new ZipEntry("logs/f-" + i + ".log"));
                zos.write("x".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        FeedbackStorageService.AttachmentException exMany = assertThrows(
                FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchiveBytes("issue-3", "att-m", many.toByteArray())
        );
        assertEquals(400, exMany.getStatusCode());

        // Zip bomb (> 256 MiB uncompressed zeros compresses to ~260 KB)
        ByteArrayOutputStream bomb = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bomb)) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            zos.putNextEntry(new ZipEntry("logs/bomb.jsonl"));
            byte[] zeros = new byte[1024 * 1024];
            for (int mb = 0; mb < 257; mb++) {
                zos.write(zeros);
            }
            zos.closeEntry();
        }
        FeedbackStorageService.AttachmentException exBomb = assertThrows(
                FeedbackStorageService.AttachmentException.class,
                () -> storage.storeLogArchiveBytes("issue-4", "att-b", bomb.toByteArray())
        );
        assertEquals(400, exBomb.getStatusCode());
    }

    @Test
    void validatesImageMagicBytesAndRejectsSpoofedOrOversizedImages() throws Exception {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);

        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
        FeedbackStorageService.StoredFile storedPng = storage.storeImageBytes("issue-img", "img-1", png);
        assertEquals("image/png", storedPng.getContentType());
        assertEquals("png", storedPng.getExtension());

        byte[] jpeg = new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0, 1};
        FeedbackStorageService.StoredFile storedJpg = storage.storeImageBytes("issue-img", "img-2", jpeg);
        assertEquals("image/jpeg", storedJpg.getContentType());
        assertEquals("jpg", storedJpg.getExtension());

        byte[] webp = "RIFF\0\0\0\0WEBPxxxx".getBytes(StandardCharsets.US_ASCII);
        FeedbackStorageService.StoredFile storedWebp = storage.storeImageBytes("issue-img", "img-3", webp);
        assertEquals("image/webp", storedWebp.getContentType());
        assertEquals("webp", storedWebp.getExtension());

        byte[] spoofed = "<svg xmlns='http://www.w3.org/2000/svg'></svg>".getBytes(StandardCharsets.UTF_8);
        assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeImageBytes("issue-img", "img-bad", spoofed));

        byte[] huge = new byte[FeedbackStorageService.MAX_IMAGE_BYTES + 10];
        System.arraycopy(png, 0, huge, 0, png.length);
        assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> storage.storeImage("issue-img", "img-huge", new ByteArrayInputStream(huge)));
    }

    @Test
    void resolveSafePathBlocksTraversalAndAbsolutePaths() throws IOException {
        FeedbackStorageService storage = new FeedbackStorageService(tempDir);
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath("../outside.zip"));
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath("/etc/passwd"));
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath("a\\b.zip"));
        assertThrows(FeedbackStorageService.AttachmentException.class, () -> storage.resolveSafePath(""));
        assertFalse(FeedbackStorageService.isSafeZipEntryPath("/etc/passwd"));
        assertFalse(FeedbackStorageService.isSafeZipEntryPath("logs/../secret.txt"));
        assertTrue(FeedbackStorageService.isSafeZipEntryPath("logs/host.jsonl"));
    }
}
