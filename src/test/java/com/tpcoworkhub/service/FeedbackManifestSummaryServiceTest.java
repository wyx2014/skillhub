package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class FeedbackManifestSummaryServiceTest {
    @TempDir Path tempDir;
    private final FeedbackManifestSummaryService service = new FeedbackManifestSummaryService(new ObjectMapper());

    @Test
    void extractsManifestSummaryTruncationAndSortedTopErrorsWithoutScanningLogs() throws Exception {
        StringBuilder topErrors = new StringBuilder("[");
        for (int i = 1; i <= 25; i++) {
            if (i > 1) topErrors.append(',');
            int count = (i == 25 || i == 24) ? 50 : i;
            topErrors.append(String.format("{\"ts\":\"2026-12-04T22:%02d:00+08:00\",\"level\":\"error\",\"process\":\"host\",\"module\":\"llm\",\"event\":\"err.%d\",\"msg\":\"fail %d\",\"count\":%d}", i, i, i, count));
        }
        topErrors.append("]");
        String manifest = "{\"schemaVersion\":2,\"hasSession\":true,\"sessionId\":\"sess_xyz\",\"truncated\":true,\"omittedLines\":1234,"
                + "\"omittedTimeRange\":{\"from\":\"2026-12-04T00:00:00+08:00\",\"to\":\"2026-12-04T06:00:00+08:00\"},"
                + "\"counts\":{\"totalLines\":520,\"error\":105,\"warn\":8,\"info\":407,\"crashes\":1},"
                + "\"environment\":{\"appVersion\":\"0.1.0-rc.75\",\"dshVersion\":\"0.2.1-rc.3\",\"model\":\"deepseek-chat\",\"proxyConfigured\":true},"
                + "\"topErrors\":" + topErrors + "}";

        Path zipPath = tempDir.resolve("slim-v2.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            writeEntry(zos, "manifest.json", manifest);
            writeEntry(zos, "crashes/crash-1.log", "crash");
            // 2 MiB single-line log file inside 64 MiB cap must be ignored without heap accumulation
            zos.putNextEntry(new ZipEntry("logs/host.jsonl"));
            byte[] chunk = new byte[64 * 1024];
            for (int i = 0; i < chunk.length; i++) chunk[i] = 'x';
            for (int i = 0; i < 32; i++) zos.write(chunk);
            zos.closeEntry();
        }

        FeedbackManifestSummaryService.DiagnosticsSummary s = service.parseSummary(zipPath, "{\"fallback\":{\"enabled\":true}}");
        assertEquals(2, s.getSchemaVersion());
        assertTrue(s.isHasSession() && s.isTruncated());
        assertEquals(1234, s.getOmittedLines());
        assertEquals("2026-12-04T00:00:00+08:00", s.getOmittedTimeRange().get("from"));
        assertEquals("deepseek-chat", s.getEnvironmentSummary().get("model"));
        assertTrue(s.getEnvironmentSummary().get("serverContext") instanceof Map);
        assertEquals(105, s.getErrorSummary().getErrorCount());
        assertEquals(Collections.singletonList("crashes/crash-1.log"), s.getErrorSummary().getCrashFiles());
        assertEquals(FeedbackManifestSummaryService.MAX_TOP_ERRORS, s.getErrorSummary().getTopErrors().size());
        assertEquals("err.25", s.getErrorSummary().getTopErrors().get(0).getEvent());
        assertEquals("err.24", s.getErrorSummary().getTopErrors().get(1).getEvent());
        assertEquals("err.23", s.getErrorSummary().getTopErrors().get(2).getEvent());
    }

    @Test
    void rejectsOversizedSingleLineManifestOver1MiBAndPreservesMultiByteUtf8() throws Exception {
        Path hugeZip = tempDir.resolve("huge-manifest.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(hugeZip))) {
            zos.setLevel(Deflater.BEST_COMPRESSION);
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write("{\"blob\":\"".getBytes(StandardCharsets.UTF_8));
            byte[] block = new byte[64 * 1024];
            for (int i = 0; i < block.length; i++) block[i] = 'a';
            for (int i = 0; i < 64; i++) zos.write(block);
            zos.write("\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        assertEquals(413, assertThrows(FeedbackStorageService.AttachmentException.class,
                () -> service.parseSummary(hugeZip, null)).getStatusCode());

        // Multi-byte UTF-8 crossing > 8 KiB chunk boundaries must not produce U+FFFD
        StringBuilder cn = new StringBuilder();
        for (int i = 0; i < 1200; i++) cn.append("中文诊断日志跨块测试");
        Path utf8Zip = tempDir.resolve("utf8.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(utf8Zip))) {
            writeEntry(zos, "manifest.json", "{\"schemaVersion\":2,\"topErrors\":[{\"ts\":\"2026-12-04T22:00:00+08:00\",\"msg\":\"" + cn + "\",\"count\":1}]}");
        }
        String msg = service.parseSummary(utf8Zip, null).getErrorSummary().getTopErrors().get(0).getMsg();
        assertFalse(msg.contains("\uFFFD"));
        assertTrue(msg.startsWith("中文诊断日志跨块测试"));
    }

    @Test
    void legacyZipWithoutManifestSkipsLineScanning() throws Exception {
        Path legacyZip = tempDir.resolve("legacy.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(legacyZip))) {
            writeEntry(zos, "main/dsh.log", "[ERROR] ignored\n");
            writeEntry(zos, "crashes/crash-1.log", "fatal");
        }
        FeedbackManifestSummaryService.DiagnosticsSummary s = service.parseSummary(legacyZip, null);
        assertEquals(1, s.getSchemaVersion());
        assertEquals(2, s.getFileCount());
        assertEquals(0, s.getErrorSummary().getErrorCount());
        assertEquals(1, s.getErrorSummary().getCrashCount());
    }

    @Test
    void extractsValidatedRequestIdsFromTopErrorsAndIgnoresMalformedValues() throws Exception {
        Path zipPath = tempDir.resolve("with-req-id.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            writeEntry(zos, "manifest.json", "{\"schemaVersion\":2,\"counts\":{\"error\":2,\"warn\":0},"
                    + "\"topErrors\":["
                    + "{\"ts\":\"2026-12-04T22:00:00+08:00\",\"level\":\"error\",\"event\":\"hub.502\",\"msg\":\"fail\",\"count\":2,\"requestId\":\"req_valid_123456\"},"
                    + "{\"ts\":\"2026-12-04T22:01:00+08:00\",\"level\":\"error\",\"event\":\"bad.id\",\"msg\":\"fail\",\"count\":1,\"requestId\":\"bad\\nid\"}"
                    + "]}");
        }
        FeedbackManifestSummaryService.DiagnosticsSummary s = service.parseSummary(zipPath, null);
        assertEquals("req_valid_123456", s.getErrorSummary().getTopErrors().get(0).getRequestId());
        assertNull(s.getErrorSummary().getTopErrors().get(1).getRequestId());
        assertEquals(Collections.singleton("req_valid_123456"), FeedbackManifestSummaryService.extractClientRequestIds(s));
    }

    private static void writeEntry(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name)); zos.write(content.getBytes(StandardCharsets.UTF_8)); zos.closeEntry();
    }
}
