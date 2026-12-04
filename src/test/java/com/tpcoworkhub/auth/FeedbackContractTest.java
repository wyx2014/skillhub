package com.tpcoworkhub.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.controller.FeedbackAdminController;
import com.tpcoworkhub.controller.FeedbackController;
import com.tpcoworkhub.entity.CoworkClientSession;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.FeedbackAttachment;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.CoworkClientSessionMapper;
import com.tpcoworkhub.mapper.FeedbackAttachmentMapper;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.FallbackModelService;
import com.tpcoworkhub.service.FeedbackLogParserService;
import com.tpcoworkhub.service.FeedbackStorageService;
import com.tpcoworkhub.service.UsersService;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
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

    @TempDir
    Path storageDir;

    private FeedbackMapper feedback;
    private FeedbackAttachmentMapper attachments;
    private CoworkClientSessionMapper sessions;
    private FallbackModelService fallbackModel;
    private UsersService users;
    private FeedbackStorageService storage;
    private FeedbackLogParserService parser;
    private ObjectMapper json;
    private MockMvc mvc;

    @BeforeEach
    void mount() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, "feedback-test"), Feedback.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, "feedback-att-test"), FeedbackAttachment.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, "session-test"), CoworkClientSession.class);

        json = new ObjectMapper();
        feedback = mock(FeedbackMapper.class);
        attachments = mock(FeedbackAttachmentMapper.class);
        sessions = mock(CoworkClientSessionMapper.class);
        fallbackModel = mock(FallbackModelService.class);
        users = mock(UsersService.class);
        storage = new FeedbackStorageService(storageDir);
        parser = new FeedbackLogParserService(json);

        TokenService tokens = mock(TokenService.class);
        when(tokens.verify("user-session")).thenReturn(new AuthUser("user-id", "alice", "user"));
        when(tokens.verify("admin-session")).thenReturn(new AuthUser("admin-id", "bob", "admin"));
        when(tokens.verify("deleted-session")).thenReturn(new AuthUser("deleted-id", "ghost", "user"));

        Users member = new Users();
        member.setId("user-id");
        member.setUsername("alice");
        member.setRole("user");
        when(users.getById("user-id")).thenReturn(member);

        Users admin = new Users();
        admin.setId("admin-id");
        admin.setUsername("bob");
        admin.setRole("admin");
        when(users.getById("admin-id")).thenReturn(admin);

        when(users.getById("deleted-id")).thenReturn(null);

        AuthInterceptor interceptor = new AuthInterceptor();
        ReflectionTestUtils.setField(interceptor, "tokenService", tokens);

        FeedbackController controller = new FeedbackController();
        ReflectionTestUtils.setField(controller, "feedbackMapper", feedback);
        ReflectionTestUtils.setField(controller, "attachmentMapper", attachments);
        ReflectionTestUtils.setField(controller, "usersService", users);
        ReflectionTestUtils.setField(controller, "sessionMapper", sessions);
        ReflectionTestUtils.setField(controller, "fallbackModelService", fallbackModel);
        ReflectionTestUtils.setField(controller, "storageService", storage);
        ReflectionTestUtils.setField(controller, "logParserService", parser);
        ReflectionTestUtils.setField(controller, "objectMapper", json);

        FeedbackAdminController adminController = new FeedbackAdminController(
                feedback, attachments, users, storage, parser, json);

        mvc = MockMvcBuilders.standaloneSetup(controller, adminController)
                .addInterceptors(interceptor).build();
    }

    @Test
    void submissionsRequireLoginAndValidDbUserAndCaptureServerContext() throws Exception {
        String issue = "{" + SUBMISSION + ",\"username\":\"spoofed\",\"arch\":\"arm64\",\"osVersion\":\"15.2\",\"includeLogs\":true,\"images\":[]}";
        mvc.perform(post(ROUTE + "/issues").contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ROUTE + "/issues").header("Authorization", "Bearer deleted-session")
                        .contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isUnauthorized());

        CoworkClientSession session = new CoworkClientSession();
        session.setUserId("user-id");
        session.setDeviceId("dev-mac-1");
        session.setSource("heartbeat");
        session.setStatus("online");
        session.setAppVersion("0.2.3");
        when(sessions.selectOne(any())).thenReturn(session);

        mvc.perform(post(ROUTE + "/issues")
                        .header("Authorization", "Bearer user-session")
                        .header("X-Cowork-Device-Id", "dev-mac-1")
                        .header("X-Cowork-Version", "v0.2.3")
                        .header("X-Cowork-Platform", "macos")
                        .header("X-Forwarded-For", "10.2.3.4, 10.0.0.1")
                        .header("User-Agent", "TPCowork/0.2.3 (darwin; arm64)")
                        .contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Feedback> saved = ArgumentCaptor.forClass(Feedback.class);
        verify(feedback).insert(saved.capture());
        Feedback row = saved.getValue();
        assertEquals("alice", row.getUsername());
        assertEquals("user-id", row.getUserId());
        assertEquals("issue", row.getFeedbackType());
        assertEquals("dev-mac-1", row.getDeviceId());
        assertEquals("arm64", row.getArch());
        assertEquals("15.2", row.getOsVersion());
        assertEquals("10.2.3.4", row.getClientIp());
        assertEquals("pending", row.getLogStatus());
        assertEquals(Long.valueOf(1L), row.getIncludeLogs());
        assertNotNull(row.getServerContextJson());
        assertTrue(row.getServerContextJson().contains("dev-mac-1"));
    }

    @Test
    void legacyPostEndpointRequiresAuthAndValidatesImages() throws Exception {
        mvc.perform(post(ROUTE).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"hello\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ROUTE).header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"hello\",\"images\":[\"data:image/svg+xml;base64,PHN2Zz4=\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(post(ROUTE).header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"spoof\",\"content\":\"hello\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200));
        ArgumentCaptor<Feedback> saved = ArgumentCaptor.forClass(Feedback.class);
        verify(feedback).insert(saved.capture());
        assertEquals("user-id", saved.getValue().getUserId());
        assertEquals("alice", saved.getValue().getUsername());
    }

    @Test
    void featureRequiresASolutionAndRetriesReuseTheReceipt() throws Exception {
        mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{" + SUBMISSION + "}"))
                .andExpect(jsonPath("$.code").value(400));
        when(feedback.insert(any(Feedback.class))).thenReturn(1).thenThrow(new DuplicateKeyException("duplicate"));
        when(feedback.selectById(anyString())).thenReturn(new Feedback());
        String request = "{" + SUBMISSION + ",\"solution\":\"Open it directly\",\"contact\":\"alice@example.invalid\"}";
        String first = mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(jsonPath("$.code").value(200)).andReturn().getResponse().getContentAsString();
        mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(content().json(first));
    }

    @Test
    void onlyCurrentAdminsCanReadFeedbackDetailWithoutSelectingLogArchive() throws Exception {
        Feedback row = new Feedback();
        row.setId("entry");
        row.setFeedbackType("issue");
        row.setContent("Example");
        row.setStatus("new");
        row.setLogStatus("not_requested");
        row.setImagesJson("[\"https://example.invalid/private\",\"data:image/svg+xml;base64,PHN2Zz4=\"]");
        when(feedback.selectOne(any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<?> query = invocation.getArgument(0);
            String selectSql = query.getSqlSelect();
            assertNotNull(selectSql);
            assertFalse(selectSql.contains("log_archive"), "Detail query must exclude legacy log_archive LOB");
            return row;
        });

        mvc.perform(get(ADMIN).param("type", "issue")).andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN).param("type", "issue").header("Authorization", "Bearer user-session"))
                .andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/entry").header("Authorization", "Bearer user-session"))
                .andExpect(status().isForbidden());
        mvc.perform(put(ADMIN + "/entry/status").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"closed\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/entry").header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.entry.content").value("Example"))
                .andExpect(jsonPath("$.data.images").isEmpty());
    }

    @Test
    void multipartUploadStreamsZipAndScreenshotsNonDestructivelyAndPowersAdminEndpoints() throws Exception {
        String issueId = "issue-upload-1";
        Feedback issueRow = new Feedback();
        issueRow.setId(issueId);
        issueRow.setUserId("user-id");
        issueRow.setUsername("alice");
        issueRow.setFeedbackType("issue");
        issueRow.setStatus("new");
        issueRow.setContent("Gateway 502 during tool call");
        issueRow.setAppVersion("0.2.3");
        issueRow.setPlatform("macos");
        issueRow.setCreatedAt(1791000000000L);
        issueRow.setImageCount(0);

        byte[] zipBytes = buildV2SampleZip("TP Cowork comment");
        byte[] pngBytes = new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82};

        final List<FeedbackAttachment> persistedAttachments = new ArrayList<>();
        when(attachments.insert(any(FeedbackAttachment.class))).thenAnswer(inv -> {
            persistedAttachments.add(inv.getArgument(0));
            return 1;
        });
        when(attachments.selectList(any())).thenReturn(Collections.emptyList());
        when(attachments.selectOne(any())).thenAnswer(inv -> {
            for (FeedbackAttachment att : persistedAttachments) {
                if (FeedbackStorageService.KIND_LOG_ARCHIVE.equals(att.getKind())) return att;
            }
            return persistedAttachments.isEmpty() ? null : persistedAttachments.get(0);
        });
        when(feedback.selectOne(any())).thenReturn(issueRow);
        when(feedback.update(isNull(), any())).thenReturn(1);

        MockMultipartFile logPart = new MockMultipartFile("logArchive", "diag.zip", "application/zip", zipBytes);
        MockMultipartFile imgPart = new MockMultipartFile("images", "screen.png", "image/png", pngBytes);

        // Unauthorized rejected
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload").file(logPart))
                .andExpect(status().isUnauthorized());

        // Non-owner returns 404
        when(feedback.selectOne(any())).thenReturn(null);
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(logPart)
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        // Happy path upload of ZIP + PNG
        when(feedback.selectOne(any())).thenReturn(issueRow);
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(logPart)
                        .file(imgPart)
                        .param("includeLogs", "true")
                        .param("includeSession", "true")
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(issueId))
                .andExpect(jsonPath("$.data.logStatus").value("uploaded"))
                .andExpect(jsonPath("$.data.logSizeBytes").value(zipBytes.length))
                .andExpect(jsonPath("$.data.imageCount").value(1))
                .andExpect(jsonPath("$.data.hasSessionLog").value(true))
                .andExpect(jsonPath("$.data.errorCount").value(1));

        assertEquals(2, persistedAttachments.size());

        // Non-destructive update: uploading logArchive alone must NOT delete or reset existing images
        issueRow.setImageCount(1);
        issueRow.setLogStatus("uploaded");
        issueRow.setLogSizeBytes((long) zipBytes.length);
        reset(attachments);
        when(attachments.selectList(any())).thenReturn(Collections.emptyList());
        when(attachments.insert(any(FeedbackAttachment.class))).thenReturn(1);
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(logPart)
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imageCount").value(1))
                .andExpect(jsonPath("$.data.logStatus").value("uploaded"));

        // Invalid image magic bytes rejected with 400
        MockMultipartFile badImg = new MockMultipartFile("images", "fake.png", "image/png",
                "not a real png image content".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(badImg)
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        // Path traversal inside ZIP rejected with 400
        ByteArrayOutputStream evilZip = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(evilZip)) {
            zos.putNextEntry(new ZipEntry("../pwn.txt"));
            zos.write("x".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        MockMultipartFile badZip = new MockMultipartFile("logArchive", "bad.zip", "application/zip", evilZip.toByteArray());
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(badZip)
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        // Oversized > 50 MiB logArchive rejected with HTTP 413 (triggers client compact fallback)
        MockMultipartFile oversizedZip = new MockMultipartFile("logArchive", "huge.zip", "application/zip", new byte[]{1}) {
            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public long getSize() {
                return FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES + 1024L;
            }

            @Override
            public java.io.InputStream getInputStream() {
                return new java.io.InputStream() {
                    long remaining = FeedbackStorageService.MAX_LOG_ARCHIVE_BYTES + 1024L;

                    @Override
                    public int read() {
                        if (remaining <= 0) return -1;
                        remaining--;
                        return 'A';
                    }

                    @Override
                    public int read(byte[] b, int off, int len) {
                        if (remaining <= 0) return -1;
                        int n = (int) Math.min(len, remaining);
                        for (int i = 0; i < n; i++) b[off + i] = 'A';
                        remaining -= n;
                        return n;
                    }
                };
            }
        };
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .file(oversizedZip)
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(413));

        // Failed collection status update preserves existing screenshots
        mvc.perform(multipart(ROUTE + "/issues/" + issueId + "/attachments/upload")
                        .param("logStatus", "failed")
                        .param("logError", "Disk full while collecting bundle")
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.logStatus").value("failed"))
                .andExpect(jsonPath("$.data.imageCount").value(1));

        // Now verify admin endpoints read from disk attachment cleanly
        FeedbackAttachment logAtt = persistedAttachments.stream()
                .filter(a -> FeedbackStorageService.KIND_LOG_ARCHIVE.equals(a.getKind())).findFirst().get();
        FeedbackAttachment imgAtt = persistedAttachments.stream()
                .filter(a -> FeedbackStorageService.KIND_IMAGE.equals(a.getKind())).findFirst().get();

        reset(attachments);
        when(attachments.selectList(any())).thenReturn(persistedAttachments);
        when(attachments.selectOne(any())).thenReturn(logAtt);

        // Admin timeline endpoint
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/timeline")
                        .param("levels", "error")
                        .param("modules", "llm")
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/timeline")
                        .param("levels", "error")
                        .param("modules", "llm")
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].event").value("llm.request.failed"));

        // Admin session endpoint
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/session")
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasSession").value(true))
                .andExpect(jsonPath("$.data.turns[0].userPrompt").value("Help me debug"));

        // Admin entry reader endpoint & path traversal rejection
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/entry")
                        .param("path", "../etc/passwd")
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(ADMIN + "/" + issueId + "/logs/entry")
                        .param("path", "environment.json")
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.path").value("environment.json"))
                .andExpect(jsonPath("$.data.lines[0]").exists());

        // Admin disk streaming raw archive download
        MvcResult asyncResult = mvc.perform(get(ADMIN + "/" + issueId + "/logs")
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(request().asyncStarted())
                .andReturn();
        mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("application/zip"))
                .andExpect(content().bytes(zipBytes));

        // Admin image attachment streaming
        when(attachments.selectOne(any())).thenReturn(imgAtt);
        mvc.perform(get(ADMIN + "/" + issueId + "/attachments/" + imgAtt.getId())
                        .header("Authorization", "Bearer user-session"))
                .andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/" + issueId + "/attachments/" + imgAtt.getId())
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(pngBytes));
    }

    @Test
    void issuesStoreOptionalContactAndLogsWithAdminOnlyStreamingDownload() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("main/dsh-2026-11-03.log"));
            zip.write("fixture log".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        String archive = Base64.getEncoder().encodeToString(bytes.toByteArray());
        String auth = "Authorization";
        String issue = "{" + SUBMISSION + ",\"contact\":\"alice@example.invalid\",\"logArchive\":\"" + archive + "\"}";
        mvc.perform(post(ROUTE + "/issues").header(auth, "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(jsonPath("$.code").value(200));
        ArgumentCaptor<Feedback> saved = ArgumentCaptor.forClass(Feedback.class);
        verify(feedback).insert(saved.capture());
        Feedback row = saved.getValue();
        assertEquals("alice@example.invalid", row.getContact());
        assertEquals(archive, row.getLogArchive());
        assertEquals("uploaded", row.getLogStatus());

        when(feedback.selectOne(any())).thenReturn(row);
        String download = ADMIN + "/" + row.getId() + "/logs";
        mvc.perform(get(download)).andExpect(status().isUnauthorized());
        mvc.perform(get(download).header(auth, "Bearer user-session")).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/" + row.getId()).header(auth, "Bearer admin-session"))
                .andExpect(jsonPath("$.data.hasLogs").value(true))
                .andExpect(jsonPath("$.data.logArchive").doesNotExist());

        MvcResult asyncDownload = mvc.perform(get(download).header(auth, "Bearer admin-session"))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(asyncDownload))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("application/zip"))
                .andExpect(content().bytes(bytes.toByteArray()));

        mvc.perform(post(ROUTE + "/issues").header(auth, "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{" + SUBMISSION + ",\"logArchive\":\"invalid\"}"))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void legacyPutAttachmentsUpdatesOnlySuppliedFieldsWithoutClearingOtherSide() throws Exception {
        String issueId = "9f1f66e7-8fd6-4a5d-b3d4-a566e8dc3043";
        String route = ROUTE + "/issues/" + issueId + "/attachments";
        mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}"))
                .andExpect(status().isUnauthorized());

        Feedback owned = new Feedback();
        owned.setId(issueId);
        owned.setUserId("user-id");
        owned.setFeedbackType("issue");

        // Non-owner returns 404
        when(feedback.selectOne(any())).thenReturn(null);
        mvc.perform(put(route).header("Authorization", "Bearer admin-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}"))
                .andExpect(jsonPath("$.code").value(404));

        // Owner updates images only -> log fields must NOT appear in SET clause
        when(feedback.selectOne(any())).thenReturn(owned);
        doAnswer(invocation -> {
            LambdaUpdateWrapper<?> update = invocation.getArgument(1);
            String setSql = update.getSqlSet();
            assertNotNull(setSql);
            assertTrue(setSql.contains("image_count"));
            assertFalse(setSql.contains("log_archive"));
            assertFalse(setSql.contains("log_status"));
            assertFalse(setSql.contains("include_logs"));
            return 1;
        }).when(feedback).update(isNull(), any());
        mvc.perform(put(route).header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}"))
                .andExpect(jsonPath("$.data").value(issueId));

        // Owner updates logArchive only -> image fields must NOT appear in SET clause
        String archive = Base64.getEncoder().encodeToString(buildV2SampleZip(null));
        doAnswer(invocation -> {
            LambdaUpdateWrapper<?> update = invocation.getArgument(1);
            String setSql = update.getSqlSet();
            assertNotNull(setSql);
            assertTrue(setSql.contains("log_status"));
            assertFalse(setSql.contains("images_json"));
            assertFalse(setSql.contains("image_count"));
            return 1;
        }).when(feedback).update(isNull(), any());
        mvc.perform(put(route).header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"logArchive\":\"" + archive + "\"}"))
                .andExpect(jsonPath("$.data").value(issueId));
        verify(feedback, never()).insert(any(Feedback.class));
    }

    @Test
    void adminListSupportsVersionPlatformLogsAndErrorFiltersAndReturnsExpandedSummary() throws Exception {
        Feedback row = new Feedback();
        row.setId("issue-list-1");
        row.setUsername("alice");
        row.setFeedbackType("issue");
        row.setStatus("new");
        row.setContent("Crash on startup");
        row.setAppVersion("0.2.3");
        row.setPlatform("macos");
        row.setLogStatus("uploaded");
        row.setLogSizeBytes(4096L);
        row.setErrorCount(4);
        row.setWarnCount(2);
        row.setHasSessionLog(true);
        row.setImageCount(2);
        row.setCreatedAt(1791000000000L);

        Page<Feedback> pageResult = new Page<>(1, 20);
        pageResult.setRecords(Collections.singletonList(row));
        pageResult.setTotal(1);

        when(feedback.selectPage(any(), any())).thenAnswer(invocation -> {
            LambdaQueryWrapper<?> wrapper = invocation.getArgument(1);
            String selectSql = wrapper.getSqlSelect();
            assertNotNull(selectSql);
            assertFalse(selectSql.contains("log_archive"));
            assertFalse(selectSql.contains("images_json"));
            String whereSql = wrapper.getSqlSegment();
            assertTrue(whereSql.contains("app_version"));
            assertTrue(whereSql.contains("platform"));
            assertTrue(whereSql.contains("error_count"));
            return pageResult;
        });

        mvc.perform(get(ADMIN)
                        .param("type", "issue")
                        .param("version", "v0.2.3")
                        .param("platform", "macos")
                        .param("hasLogs", "true")
                        .param("hasErrors", "true")
                        .header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].appVersion").value("0.2.3"))
                .andExpect(jsonPath("$.data.items[0].platform").value("macos"))
                .andExpect(jsonPath("$.data.items[0].hasLogs").value(true))
                .andExpect(jsonPath("$.data.items[0].logSizeBytes").value(4096))
                .andExpect(jsonPath("$.data.items[0].errorCount").value(4))
                .andExpect(jsonPath("$.data.items[0].warnCount").value(2))
                .andExpect(jsonPath("$.data.items[0].hasSessionLog").value(true))
                .andExpect(jsonPath("$.data.items[0].imageCount").value(2));
    }

    @Test
    void submissionsCaptureNormalizedAppVersionAndPlatformFromHeaders() throws Exception {
        String issue = "{" + SUBMISSION + ",\"images\":[]}";
        mvc.perform(post(ROUTE + "/issues").header("Authorization", "Bearer user-session")
                        .header("X-Cowork-Version", "v0.1.0-rc.68")
                        .header("X-Cowork-Platform", "macos")
                        .contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        String feature = "{" + SUBMISSION + ",\"solution\":\"Track version automatically\"}";
        mvc.perform(post(ROUTE + "/feature-requests").header("Authorization", "Bearer user-session")
                        .header("X-Cowork-Version", "V0.1.0-rc.68")
                        .header("X-Cowork-Platform", "win32")
                        .contentType(MediaType.APPLICATION_JSON).content(feature))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Feedback> saved = ArgumentCaptor.forClass(Feedback.class);
        verify(feedback, times(2)).insert(saved.capture());
        Feedback issueRow = saved.getAllValues().get(0);
        Feedback featureRow = saved.getAllValues().get(1);
        assertEquals("0.1.0-rc.68", issueRow.getAppVersion());
        assertEquals("macos", issueRow.getPlatform());
        assertEquals("0.1.0-rc.68", featureRow.getAppVersion());
        assertEquals("windows", featureRow.getPlatform());
    }

    private static byte[] buildV2SampleZip(String comment) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            if (comment != null) zos.setComment(comment);
            zos.putNextEntry(new ZipEntry("manifest.json"));
            zos.write("{\"schemaVersion\":2,\"hasSession\":true,\"sessionId\":\"sess_1\"}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("environment.json"));
            zos.write("{\"app\":{\"version\":\"0.2.3\"}}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("logs/host.jsonl"));
            zos.write("{\"ts\":\"2026-12-04T17:30:12.345+08:00\",\"level\":\"error\",\"process\":\"host\",\"module\":\"llm\",\"event\":\"llm.request.failed\",\"msg\":\"HTTP 502\"}\n"
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            zos.putNextEntry(new ZipEntry("session/session.v4.jsonl"));
            zos.write(("{\"type\":\"session\",\"version\":4,\"id\":\"sess_1\"}\n"
                    + "{\"type\":\"turn/start\",\"data\":{\"turn\":1}}\n"
                    + "{\"type\":\"user/message\",\"data\":{\"content\":[{\"type\":\"text\",\"text\":\"Help me debug\"}],\"source\":{\"kind\":\"user\"}}}\n"
                    + "{\"type\":\"turn/end\",\"data\":{\"turn\":1,\"reason\":{\"kind\":\"completed\"}}}\n")
                    .getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return out.toByteArray();
    }
}
