package com.tpcoworkhub.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.config.FeedbackExceptionHandler;
import com.tpcoworkhub.controller.FeedbackAdminController;
import com.tpcoworkhub.controller.FeedbackController;
import com.tpcoworkhub.entity.*;
import com.tpcoworkhub.mapper.*;
import com.tpcoworkhub.service.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FeedbackContractTest {
    private static final String ROUTE = "/tpcoworkapi/feedback";
    private static final String ADMIN = "/tpcoworkapi/admin/feedback";
    private static final String SUBMISSION = "\"requestId\":\"30c3d4c1-127f-4403-b2a2-d34885f81ef6\",\"content\":\"A task does not open\"";

    @TempDir Path storageDir;
    private FeedbackMapper feedback;
    private FeedbackAttachmentMapper attachments;
    private CoworkClientSessionMapper sessions;
    private FeedbackStorageService storage;
    private MockMvc mvc;

    @BeforeEach
    void mount() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "fb"), Feedback.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "att"), FeedbackAttachment.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, "sess"), CoworkClientSession.class);

        ObjectMapper json = new ObjectMapper();
        feedback = mock(FeedbackMapper.class);
        attachments = mock(FeedbackAttachmentMapper.class);
        sessions = mock(CoworkClientSessionMapper.class);
        UsersService users = mock(UsersService.class);
        storage = new FeedbackStorageService(storageDir);
        FeedbackManifestSummaryService summaryService = new FeedbackManifestSummaryService(json);
        FeedbackAttachmentService attachmentService = new FeedbackAttachmentService(feedback, attachments, storage);

        TokenService tokens = mock(TokenService.class);
        when(tokens.verify("user-session")).thenReturn(new AuthUser("user-id", "alice", "user"));
        when(tokens.verify("admin-session")).thenReturn(new AuthUser("admin-id", "bob", "admin"));
        when(tokens.verify("deleted-session")).thenReturn(new AuthUser("deleted-id", "ghost", "user"));

        Users member = new Users(); member.setId("user-id"); member.setUsername("alice"); member.setRole("user");
        Users admin = new Users(); admin.setId("admin-id"); admin.setUsername("bob"); admin.setRole("admin");
        when(users.getById("user-id")).thenReturn(member);
        when(users.getById("admin-id")).thenReturn(admin);
        when(users.getById("deleted-id")).thenReturn(null);

        AuthInterceptor interceptor = new AuthInterceptor();
        ReflectionTestUtils.setField(interceptor, "tokenService", tokens);
        FeedbackController controller = new FeedbackController();
        ReflectionTestUtils.setField(controller, "feedbackMapper", feedback);
        ReflectionTestUtils.setField(controller, "attachmentMapper", attachments);
        ReflectionTestUtils.setField(controller, "attachmentService", attachmentService);
        ReflectionTestUtils.setField(controller, "usersService", users);
        ReflectionTestUtils.setField(controller, "sessionMapper", sessions);
        ReflectionTestUtils.setField(controller, "fallbackModelService", mock(FallbackModelService.class));
        ReflectionTestUtils.setField(controller, "storageService", storage);
        ReflectionTestUtils.setField(controller, "manifestSummaryService", summaryService);
        ReflectionTestUtils.setField(controller, "objectMapper", json);

        FeedbackAdminController adminController = new FeedbackAdminController(feedback, attachments, users, storage, summaryService, json);
        mvc = MockMvcBuilders.standaloneSetup(controller, adminController)
                .setControllerAdvice(new FeedbackExceptionHandler()).addInterceptors(interceptor).build();
    }

    @Test
    void submissionsAndLegacyEndpointRequireLoginAndCaptureServerContext() throws Exception {
        String issue = "{" + SUBMISSION + ",\"arch\":\"arm64\",\"osVersion\":\"15.2\",\"includeLogs\":true,\"images\":[]}";
        mvc.perform(post(ROUTE + "/issues").contentType(MediaType.APPLICATION_JSON).content(issue)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROUTE + "/issues").header("Authorization", "Bearer deleted-session").contentType(MediaType.APPLICATION_JSON).content(issue)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROUTE).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hi\"}")).andExpect(status().isUnauthorized());

        CoworkClientSession sess = new CoworkClientSession();
        sess.setUserId("user-id"); sess.setDeviceId("dev-1"); sess.setStatus("online");
        when(sessions.selectOne(any())).thenReturn(sess);

        mvc.perform(post(ROUTE + "/issues").header("Authorization", "Bearer user-session")
                        .header("X-Cowork-Device-Id", "dev-1").header("X-Cowork-Version", "v0.2.3")
                        .header("X-Cowork-Platform", "macos").header("X-Forwarded-For", "10.2.3.4, 10.0.0.1")
                        .contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value(200));

        mvc.perform(post(ROUTE).header("Authorization", "Bearer user-session").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"hello\",\"images\":[\"data:image/svg+xml;base64,PHN2Zz4=\"]}"))
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(post(ROUTE).header("Authorization", "Bearer user-session").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"spoof\",\"content\":\"hello\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Feedback> saved = ArgumentCaptor.forClass(Feedback.class);
        verify(feedback, times(2)).insert(saved.capture());
        assertEquals("dev-1", saved.getAllValues().get(0).getDeviceId());
        assertEquals("pending", saved.getAllValues().get(0).getLogStatus());
        assertTrue(saved.getAllValues().get(0).getServerContextJson().contains("dev-1"));
        assertEquals("alice", saved.getAllValues().get(1).getUsername());
    }

    @Test
    void featureRequiresSolutionAndRetriesAreIdempotent() throws Exception {
        mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{" + SUBMISSION + "}")).andExpect(jsonPath("$.code").value(400));
        when(feedback.insert(any(Feedback.class))).thenReturn(1).thenThrow(new DuplicateKeyException("dup"));
        when(feedback.selectById(anyString())).thenReturn(new Feedback());
        String req = "{" + SUBMISSION + ",\"solution\":\"Fix it\"}";
        String first = mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content(req)).andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content(req)).andExpect(content().json(first));
    }

    @Test
    void uploadEnforces10MiBAnd2MiB413GlobalAdviceAndSynchronousDownloadWithoutOnlineLogEndpoints() throws Exception {
        String issueId = "issue-upload-1";
        Feedback row = issueRow(issueId);
        byte[] zipBytes = buildV2SampleZip("comment", 3);
        byte[] pngBytes = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82};
        List<FeedbackAttachment> persisted = new ArrayList<>();
        when(attachments.insert(any(FeedbackAttachment.class))).thenAnswer(inv -> { persisted.add(inv.getArgument(0)); return 1; });
        when(attachments.selectList(any())).thenReturn(Collections.emptyList());
        when(feedback.selectOne(any())).thenReturn(row);
        when(feedback.update(isNull(), any())).thenReturn(1);

        MockMultipartFile logPart = new MockMultipartFile("logArchive", "diag.zip", "application/zip", zipBytes);
        MockMultipartFile imgPart = new MockMultipartFile("images", "screen.png", "image/png", pngBytes);

        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload").file(logPart)).andExpect(status().isUnauthorized());
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload").file(logPart).file(imgPart)
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.logStatus").value("uploaded")).andExpect(jsonPath("$.data.errorCount").value(3))
                .andExpect(jsonPath("$.data.hasSessionLog").value(true)).andExpect(jsonPath("$.data.imageCount").value(1));

        // > 10 MiB ZIP -> HTTP 413
        MockMultipartFile bigZip = new MockMultipartFile("logArchive", "big.zip", "application/zip", new byte[]{1}) {
            @Override public boolean isEmpty() { return false; }
            @Override public long getSize() { return FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES + 1024L; }
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    long rem = FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES + 1024L;
                    @Override public int read() { return rem-- <= 0 ? -1 : 'A'; }
                    @Override public int read(byte[] b, int off, int len) {
                        if (rem <= 0) return -1;
                        int n = (int) Math.min(len, rem); rem -= n; return n;
                    }
                };
            }
        };
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload").file(bigZip).header("Authorization", "Bearer user-session"))
                .andExpect(status().isPayloadTooLarge()).andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value(413));

        // > 2 MiB image -> HTTP 413
        byte[] hugePng = new byte[FeedbackStorageService.MAX_IMAGE_BYTES + 16];
        System.arraycopy(pngBytes, 0, hugePng, 0, pngBytes.length);
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(new MockMultipartFile("images", "huge.png", "image/png", hugePng))
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isPayloadTooLarge()).andExpect(jsonPath("$.code").value(413));

        // Global @RestControllerAdvice handles MaxUploadSizeExceededException & wrapped MultipartException -> 413
        FeedbackExceptionHandler advice = new FeedbackExceptionHandler();
        assertEquals(413, advice.handleMultipart(new MultipartException("w", new MaxUploadSizeExceededException(1L))).getStatusCodeValue());
        MockMultipartFile exploding = new MockMultipartFile("logArchive", "x.zip", "application/zip", new byte[]{1}) {
            @Override public InputStream getInputStream() { throw new MaxUploadSizeExceededException(12L * 1024 * 1024); }
        };
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload").file(exploding).header("Authorization", "Bearer user-session"))
                .andExpect(status().isPayloadTooLarge()).andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.code").value(413));

        // Removed online log browsing endpoints must return 404
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/timeline").header("Authorization", "Bearer admin-session")).andExpect(status().isNotFound());
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/session").header("Authorization", "Bearer admin-session")).andExpect(status().isNotFound());
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/entry").param("path", "manifest.json").header("Authorization", "Bearer admin-session")).andExpect(status().isNotFound());

        // Synchronous Resource download with Content-Length + image endpoint
        FeedbackAttachment logAtt = persisted.stream().filter(a -> FeedbackStorageService.KIND_LOG_ARCHIVE.equals(a.getKind())).findFirst().get();
        FeedbackAttachment imgAtt = persisted.stream().filter(a -> FeedbackStorageService.KIND_IMAGE.equals(a.getKind())).findFirst().get();
        when(attachments.selectList(any())).thenReturn(Collections.singletonList(logAtt));
        mvc.perform(get(ADMIN + "/" + issueId + "/logs").header("Authorization", "Bearer admin-session"))
                .andExpect(request().asyncNotStarted()).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(header().longValue("Content-Length", zipBytes.length))
                .andExpect(content().contentType("application/zip")).andExpect(content().bytes(zipBytes));

        when(attachments.selectOne(any())).thenReturn(imgAtt);
        mvc.perform(get(ADMIN + "/" + issueId + "/attachments/" + imgAtt.getId()).header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(pngBytes));
    }

    @Test
    void uploadAndLegacyPutCleanUpFilesInFinallyOnExceptionOrError() throws Exception {
        String issueId = "issue-cleanup-1";
        when(feedback.selectOne(any())).thenReturn(issueRow(issueId));
        when(attachments.selectList(any())).thenReturn(Collections.emptyList());
        byte[] zipBytes = buildV2SampleZip(null, 1);
        MockMultipartFile logPart = new MockMultipartFile("logArchive", "diag.zip", "application/zip", zipBytes);

        doThrow(new RuntimeException("db down")).when(feedback).update(isNull(), any());
        assertThrows(Exception.class, () -> mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                .file(logPart).header("Authorization", "Bearer user-session")));
        assertEquals(0L, storage.calculateUsedBytes());

        doThrow(new AssertionError("fatal error")).when(feedback).update(isNull(), any());
        assertThrows(Throwable.class, () -> mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                .file(logPart).header("Authorization", "Bearer user-session")));
        assertEquals(0L, storage.calculateUsedBytes());

        String b64Zip = Base64.getEncoder().encodeToString(zipBytes);
        assertThrows(Throwable.class, () -> mvc.perform(put(ROUTE + "/issues/" + issueId + "/attachments")
                .header("Authorization", "Bearer user-session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"logArchive\":\"" + b64Zip + "\"}")));
        assertEquals(0L, storage.calculateUsedBytes());
    }

    @Test
    void adminDetailAndDownloadConsistentlyPickLatestAttachmentAndExcludeLogArchiveLob() throws Exception {
        String issueId = "issue-multi-1";
        byte[] oldZip = buildV2SampleZip("old", 1), newZip = buildV2SampleZip("new", 9);
        FeedbackStorageService.StoredFile oldFile = storage.storeLogArchiveBytes(issueId, "att-a", oldZip);
        FeedbackStorageService.StoredFile newFile = storage.storeLogArchiveBytes(issueId, "att-b", newZip);
        FeedbackAttachment newerAtt = logAtt("att-b", issueId, newZip.length, newFile.getStoragePath(), 2000L);
        FeedbackAttachment olderAtt = logAtt("att-a", issueId, oldZip.length, oldFile.getStoragePath(), 1000L);

        Feedback row = issueRow(issueId);
        when(feedback.selectOne(any())).thenAnswer(inv -> {
            LambdaQueryWrapper<?> q = inv.getArgument(0);
            assertFalse(q.getSqlSelect().contains("log_archive"));
            return row;
        });
        when(attachments.selectList(any())).thenAnswer(inv -> {
            String sql = ((LambdaQueryWrapper<?>) inv.getArgument(0)).getSqlSegment();
            assertTrue(sql.contains("created_at DESC") && sql.contains("id DESC"), "Got SQL: " + sql);
            return Arrays.asList(newerAtt, olderAtt);
        });

        mvc.perform(get(ADMIN + "/" + issueId).header("Authorization", "Bearer user-session")).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/" + issueId).header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.logSizeBytes").value(newZip.length))
                .andExpect(jsonPath("$.data.errorSummary.errorCount").value(9));
        mvc.perform(get(ADMIN + "/" + issueId + "/logs").header("Authorization", "Bearer admin-session"))
                .andExpect(request().asyncNotStarted()).andExpect(status().isOk()).andExpect(content().bytes(newZip));
    }

    @Test
    void legacyPutNonDestructiveAndAdminListFiltersWork() throws Exception {
        String issueId = "9f1f66e7-8fd6-4a5d-b3d4-a566e8dc3043";
        when(feedback.selectOne(any())).thenReturn(issueRow(issueId));
        doAnswer(inv -> {
            String sql = ((LambdaUpdateWrapper<?>) inv.getArgument(1)).getSqlSet();
            assertTrue(sql.contains("image_count") && !sql.contains("log_status"));
            return 1;
        }).when(feedback).update(isNull(), any());
        mvc.perform(put(ROUTE + "/issues/" + issueId + "/attachments").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}")).andExpect(jsonPath("$.data").value(issueId));

        Feedback row = issueRow("issue-list-1");
        row.setLogStatus("uploaded"); row.setLogSizeBytes(4096L); row.setErrorCount(4); row.setHasSessionLog(true);
        Page<Feedback> pageResult = new Page<>(1, 20);
        pageResult.setRecords(Collections.singletonList(row)); pageResult.setTotal(1);
        when(feedback.selectPage(any(), any())).thenReturn(pageResult);
        mvc.perform(get(ADMIN).param("type", "issue").param("version", "v0.2.3").param("platform", "macos")
                        .param("hasLogs", "true").param("hasErrors", "true").header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].errorCount").value(4))
                .andExpect(jsonPath("$.data.items[0].hasSessionLog").value(true));
    }

    private static Feedback issueRow(String id) {
        Feedback row = new Feedback();
        row.setId(id); row.setUserId("user-id"); row.setUsername("alice"); row.setFeedbackType("issue");
        row.setStatus("new"); row.setContent("Gateway 502"); row.setAppVersion("0.2.3");
        row.setPlatform("macos"); row.setCreatedAt(1791000000000L); row.setImageCount(0);
        return row;
    }

    private static FeedbackAttachment logAtt(String id, String fbId, long size, String path, long ts) {
        FeedbackAttachment a = new FeedbackAttachment();
        a.setId(id); a.setFeedbackId(fbId); a.setKind(FeedbackStorageService.KIND_LOG_ARCHIVE);
        a.setByteSize(size); a.setStoragePath(path); a.setCreatedAt(ts);
        return a;
    }

    private static byte[] buildV2SampleZip(String comment, int errorCount) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            if (comment != null) zos.setComment(comment);
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write(("{\"schemaVersion\":2,\"hasSession\":true,\"sessionId\":\"sess_1\",\"counts\":{\"error\":" + errorCount + ",\"warn\":1},"
                    + "\"environment\":{\"appVersion\":\"0.2.3\",\"model\":\"deepseek-chat\"},"
                    + "\"topErrors\":[{\"ts\":\"2026-12-04T17:30:12+08:00\",\"level\":\"error\",\"event\":\"llm.failed\",\"msg\":\"502\",\"count\":" + errorCount + "}]}")
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return out.toByteArray();
    }
}
