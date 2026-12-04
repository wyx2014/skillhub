package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class FeedbackLogParserServiceTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper json = new ObjectMapper();
    private final FeedbackLogParserService parser = new FeedbackLogParserService(json);

    @Test
    void parsesV2DiagnosticsArchiveWithTimelineFilteringSessionTurnsAndEntryPagination() throws Exception {
        Path zipPath = tempDir.resolve("diag-v2.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            writeEntry(zos, "manifest.json",
                    "{\"schemaVersion\":2,\"generatedAt\":\"2026-12-04T17:35:00.000+08:00\",\"windowHours\":24,\"profile\":\"full\",\"redactionVersion\":2,\"hasSession\":true,\"sessionId\":\"sess_abc\"}");
            writeEntry(zos, "environment.json",
                    "{\"app\":{\"name\":\"TP Cowork\",\"version\":\"0.2.3\",\"dshVersion\":\"0.9.0\"},"
                            + "\"os\":{\"platform\":\"darwin\",\"release\":\"24.2.0\",\"arch\":\"arm64\"},"
                            + "\"model\":{\"provider\":\"new-api\",\"activeModel\":\"deepseek-chat\",\"fallbackActive\":false},"
                            + "\"mcp\":{\"servers\":[{\"name\":\"fs\",\"transport\":\"stdio\",\"state\":\"connected\",\"toolCount\":4,\"lastError\":null}]},"
                            + "\"tpcowork\":{\"hubEnv\":\"production\",\"installedSkillCount\":3}}");
            writeEntry(zos, "logs/host.jsonl",
                    "{\"ts\":\"2026-12-04T17:30:01.000+08:00\",\"level\":\"info\",\"process\":\"host\",\"module\":\"boot\",\"event\":\"host.started\",\"msg\":\"Host booted\"}\n"
                            + "{\"ts\":\"2026-12-04T17:30:12.345+08:00\",\"level\":\"error\",\"process\":\"host\",\"module\":\"llm\",\"event\":\"llm.request.failed\",\"msg\":\"LLM stream failed: HTTP 502 Bad Gateway\",\"sessionId\":\"sess_abc\",\"requestId\":\"req_1\",\"durationMs\":12400,\"data\":{\"httpStatus\":502},\"error\":{\"name\":\"LlmError\",\"code\":\"TRANSPORT\",\"message\":\"HTTP 502\",\"stack\":\"LlmError: HTTP 502\\n  at stream.ts:42\"}}\n"
                            + "{\"ts\":\"2026-12-04T17:30:20.000+08:00\",\"level\":\"error\",\"process\":\"host\",\"module\":\"llm\",\"event\":\"llm.request.failed\",\"msg\":\"LLM stream failed: HTTP 502 Bad Gateway\",\"sessionId\":\"sess_abc\",\"requestId\":\"req_2\"}\n");
            writeEntry(zos, "logs/main.jsonl",
                    "{\"ts\":\"2026-12-04T17:30:05.000+08:00\",\"level\":\"warn\",\"process\":\"main\",\"module\":\"network\",\"event\":\"proxy.slow\",\"msg\":\"Proxy handshake slow\"}\n");
            writeEntry(zos, "crashes/crash-2026-12-04.log", "line1\nline2\nline3\nline4\nline5\n");
            writeEntry(zos, "session/session-meta.json", "{\"sessionId\":\"sess_abc\",\"title\":\"Fix gateway 502\"}");
            writeEntry(zos, "session/session.v4.jsonl",
                    "{\"type\":\"session\",\"version\":4,\"id\":\"sess_abc\",\"createdAt\":1791000000000,\"agentPreset\":\"standard\"}\n"
                            + "{\"type\":\"turn/start\",\"data\":{\"turn\":1}}\n"
                            + "{\"type\":\"user/message\",\"data\":{\"content\":[{\"type\":\"text\",\"text\":\"Run check command\"}],\"source\":{\"kind\":\"user\"},\"role\":\"user\"}}\n"
                            + "{\"type\":\"user/message\",\"data\":{\"content\":[{\"type\":\"text\",\"text\":\"Current runtime context...\"}],\"source\":{\"kind\":\"runtime-context\"},\"role\":\"user\"}}\n"
                            + "{\"type\":\"assistant/message\",\"data\":{\"turn\":1,\"step\":1,\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"reasoning\",\"text\":\"Checking with bash\"},{\"type\":\"tool-call\",\"id\":\"call_1\",\"name\":\"bash\",\"arguments\":\"{\\\"command\\\":\\\"ls\\\"}\"}],\"source\":{\"kind\":\"model\",\"provider\":\"new-api\",\"model\":\"deepseek-chat\"}}}}\n"
                            + "{\"type\":\"tool/result\",\"data\":{\"turn\":1,\"step\":1,\"message\":{\"role\":\"tool\",\"toolCallId\":\"call_1\",\"content\":[{\"type\":\"text\",\"text\":\"permission denied\"}],\"isError\":true}}}\n"
                            + "{\"type\":\"llm/retry\",\"data\":{\"turn\":1,\"step\":2,\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"HTTP 502 retrying\"}}\n"
                            + "{\"type\":\"assistant/message\",\"data\":{\"turn\":1,\"step\":2,\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"Command failed with permission denied\"}],\"source\":{\"kind\":\"model\",\"provider\":\"new-api\",\"model\":\"deepseek-chat\"}}}}\n"
                            + "{\"type\":\"turn/end\",\"data\":{\"turn\":1,\"reason\":{\"kind\":\"error\",\"error\":{\"code\":\"TRANSPORT\",\"message\":\"HTTP 502 Bad Gateway\"}}}}\n");
            writeEntry(zos, "session/subagents/sub_1/session.v4.jsonl",
                    "{\"type\":\"session\",\"version\":4,\"id\":\"sub_1\"}\n"
                            + "{\"type\":\"turn/start\",\"data\":{\"turn\":1}}\n"
                            + "{\"type\":\"user/message\",\"data\":{\"content\":[{\"type\":\"text\",\"text\":\"Subtask\"}],\"source\":{\"kind\":\"user\"}}}\n"
                            + "{\"type\":\"turn/end\",\"data\":{\"turn\":1,\"reason\":{\"kind\":\"completed\"}}}\n");
        }

        String serverContext = "{\"fallback\":{\"enabled\":true,\"providerName\":\"Backup\"}}";
        FeedbackLogParserService.DiagnosticsSummary summary = parser.parseSummary(zipPath, serverContext);

        assertEquals(2, summary.getSchemaVersion());
        assertNotNull(summary.getEnvironmentSummary().get("app"));
        assertTrue(summary.getEnvironmentSummary().get("serverContext") instanceof Map);

        assertEquals(2, summary.getErrorSummary().getErrorCount());
        assertEquals(1, summary.getErrorSummary().getWarnCount());
        assertEquals(1, summary.getErrorSummary().getInfoCount());
        assertEquals(1, summary.getErrorSummary().getCrashCount());
        assertEquals(Collections.singletonList("crashes/crash-2026-12-04.log"), summary.getErrorSummary().getCrashFiles());
        assertEquals(1, summary.getErrorSummary().getTopErrors().size());
        assertEquals(2, summary.getErrorSummary().getTopErrors().get(0).getCount());
        assertEquals("llm.request.failed", summary.getErrorSummary().getTopErrors().get(0).getEvent());

        assertTrue(summary.getSessionSummary().isHasSession());
        assertEquals("sess_abc", summary.getSessionSummary().getSessionId());
        assertEquals("Fix gateway 502", summary.getSessionSummary().getTitle());
        assertEquals(1, summary.getSessionSummary().getTurnCount());
        assertEquals(1, summary.getSessionSummary().getFailedTurnCount());
        assertEquals("HTTP 502 Bad Gateway", summary.getSessionSummary().getLastError());
        assertEquals(1, summary.getSessionSummary().getSubagentCount());
        assertTrue(summary.getEntries().size() >= 7);

        // Timeline chronological merge across host.jsonl & main.jsonl
        FeedbackLogParserService.TimelinePage all = parser.queryTimeline(
                zipPath, null, Collections.<String>emptySet(), Collections.<String>emptySet(),
                Collections.<String>emptySet(), "", 1, 100);
        assertEquals(4, all.getTotal());
        assertEquals("boot", all.getItems().get(0).getModule());
        assertEquals("network", all.getItems().get(1).getModule());
        assertEquals("llm", all.getItems().get(2).getModule());

        // Filter by level + module + keyword matching nested error stack
        Set<String> levels = new HashSet<>(Collections.singletonList("error"));
        Set<String> modules = new HashSet<>(Collections.singletonList("llm"));
        FeedbackLogParserService.TimelinePage filtered = parser.queryTimeline(
                zipPath, null, levels, modules, Collections.<String>emptySet(), "stream.ts", 1, 50);
        assertEquals(1, filtered.getTotal());
        assertEquals("req_1", filtered.getItems().get(0).getRequestId());
        assertTrue(filtered.getAvailableModules().contains("network"));
        assertTrue(filtered.getAvailableProcesses().contains("main"));

        // Session transcript
        FeedbackLogParserService.SessionView session = parser.parseSession(zipPath, null);
        assertTrue(session.isHasSession());
        assertEquals(1, session.getTurns().size());
        FeedbackLogParserService.SessionTurn turn = session.getTurns().get(0);
        assertEquals("Run check command", turn.getUserPrompt());
        assertEquals("error", turn.getStatus());
        assertEquals(2, turn.getAssistantMessages().size());
        assertEquals("Checking with bash", turn.getAssistantMessages().get(0).getReasoning());
        assertEquals(1, turn.getToolCalls().size());
        assertTrue(turn.getToolCalls().get(0).isError());
        assertEquals("permission denied", turn.getToolCalls().get(0).getOutput());
        assertEquals(1, turn.getRetries().size());
        assertEquals(1, turn.getErrors().size());
        assertEquals(1, session.getSubagents().size());
        assertEquals("sub_1", session.getSubagents().get(0).getSubagentId());

        // Entry pagination
        FeedbackLogParserService.EntryContent page1 = parser.readEntry(zipPath, null, "crashes/crash-2026-12-04.log", 0, 2);
        assertEquals(5, page1.getTotalLines());
        assertEquals(2, page1.getLines().size());
        assertTrue(page1.isHasMore());
        assertEquals("line1", page1.getLines().get(0));

        FeedbackLogParserService.EntryContent page2 = parser.readEntry(zipPath, null, "crashes/crash-2026-12-04.log", 4, 2);
        assertEquals(1, page2.getLines().size());
        assertFalse(page2.isHasMore());
        assertEquals("line5", page2.getLines().get(0));
    }

    @Test
    void supportsLegacyV1PlainTextLogsAndMultilineStackTraces() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            writeEntry(zos, "main/dsh-2026-11-03.log",
                    "[2026-11-03T10:00:00.000Z] [INFO] [boot] App launched\n"
                            + "[2026-11-03T10:00:05.000Z] [ERROR] [ipc] Failed to connect\n"
                            + "    at connect (ipc.ts:12)\n"
                            + "    at main (index.ts:4)\n");
            writeEntry(zos, "host/dsh-2026-11-03.log",
                    "2026-11-03 18:00:03.000 WARN [mcp] Retrying stdio transport\n");
        }
        byte[] legacyZip = out.toByteArray();

        FeedbackLogParserService.DiagnosticsSummary summary = parser.parseSummaryFromBytes(legacyZip, null);
        assertEquals(1, summary.getSchemaVersion());
        assertEquals(1, summary.getErrorSummary().getErrorCount());
        assertEquals(1, summary.getErrorSummary().getWarnCount());
        assertEquals(1, summary.getErrorSummary().getInfoCount());
        assertFalse(summary.getSessionSummary().isHasSession());

        FeedbackLogParserService.TimelinePage timeline = parser.queryTimeline(
                null, legacyZip, Collections.<String>emptySet(), Collections.<String>emptySet(),
                Collections.<String>emptySet(), "ipc.ts", 1, 100);
        assertEquals(1, timeline.getTotal());
        assertEquals("error", timeline.getItems().get(0).getLevel());
        assertEquals("main", timeline.getItems().get(0).getProcess());
        assertNotNull(timeline.getItems().get(0).getError());
        assertTrue(String.valueOf(timeline.getItems().get(0).getError().get("stack")).contains("connect (ipc.ts:12)"));
    }

    private static void writeEntry(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
