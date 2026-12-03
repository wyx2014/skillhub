package com.tpcoworkhub.auth;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.controller.FeedbackAdminController;
import com.tpcoworkhub.controller.FeedbackController;
import com.tpcoworkhub.entity.Feedback;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.FeedbackMapper;
import com.tpcoworkhub.service.UsersService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class FeedbackContractTest {
    private static final String ROUTE = "/tpcoworkapi/feedback";
    private static final String ADMIN = "/tpcoworkapi/admin/feedback";
    private static final String SUBMISSION = "\"requestId\":\"30c3d4c1-127f-4403-b2a2-d34885f81ef6\",\"content\":\"A task does not open\"";
    private FeedbackMapper feedback;
    private UsersService users;
    private MockMvc mvc;

    @BeforeEach
    void mount() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "feedback-test"), Feedback.class);
        ObjectMapper json = new ObjectMapper();
        feedback = mock(FeedbackMapper.class);
        users = mock(UsersService.class);
        TokenService tokens = mock(TokenService.class);
        when(tokens.verify("user-session")).thenReturn(new AuthUser("user-id", "alice", "user"));
        when(tokens.verify("admin-session")).thenReturn(new AuthUser("admin-id", "bob", "admin"));
        Users member = new Users();
        member.setRole("user");
        when(users.getById("user-id")).thenReturn(member);
        Users admin = new Users();
        admin.setRole("admin");
        when(users.getById("admin-id")).thenReturn(admin);
        AuthInterceptor interceptor = new AuthInterceptor();
        ReflectionTestUtils.setField(interceptor, "tokenService", tokens);
        FeedbackController controller = new FeedbackController();
        ReflectionTestUtils.setField(controller, "feedbackMapper", feedback);
        ReflectionTestUtils.setField(controller, "objectMapper", json);
        mvc = MockMvcBuilders.standaloneSetup(controller, new FeedbackAdminController(feedback, users, json))
                .addInterceptors(interceptor).build();
    }

    @Test
    void submissionsRequireLoginAndUseTheAuthenticatedIdentity() throws Exception {
        String issue = "{" + SUBMISSION + ",\"username\":\"spoofed\",\"images\":[]}";
        mvc.perform(post(ROUTE + "/issues").contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ROUTE + "/issues").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content(issue))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        ArgumentCaptor<Feedback> saved = ArgumentCaptor.forClass(Feedback.class);
        verify(feedback).insert(saved.capture());
        assertEquals("alice", saved.getValue().getUsername());
        assertEquals("user-id", saved.getValue().getUserId());
        assertEquals("issue", saved.getValue().getFeedbackType());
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
    void onlyCurrentAdminsCanReadFeedbackAndAttachments() throws Exception {
        Feedback row = new Feedback();
        row.setId("entry");
        row.setFeedbackType("issue");
        row.setContent("Example");
        row.setImagesJson("[\"https://example.invalid/private\",\"data:image/svg+xml;base64,PHN2Zz4=\"]");
        when(feedback.selectById("entry")).thenReturn(row);
        mvc.perform(get(ADMIN).param("type", "issue")).andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN).param("type", "issue").header("Authorization", "Bearer user-session"))
                .andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/entry").header("Authorization", "Bearer user-session"))
                .andExpect(status().isForbidden());
        mvc.perform(put(ADMIN + "/entry/status").header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"closed\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/entry").header("Authorization", "Bearer admin-session"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.entry.content").value("Example"))
                .andExpect(jsonPath("$.data.images").isEmpty());
    }

    @Test
    void issuesStoreOptionalContactAndLogsWithAdminOnlyDownload() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("main/dsh-2026-11-03.log"));
            zip.write("fixture log".getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
        when(feedback.selectById(row.getId())).thenReturn(row);
        when(feedback.selectOne(any())).thenReturn(row);
        String download = ADMIN + "/" + row.getId() + "/logs";
        mvc.perform(get(download)).andExpect(status().isUnauthorized());
        mvc.perform(get(download).header(auth, "Bearer user-session")).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN + "/" + row.getId()).header(auth, "Bearer admin-session"))
                .andExpect(jsonPath("$.data.hasLogs").value(true))
                .andExpect(jsonPath("$.data.logArchive").doesNotExist());
        mvc.perform(get(download).header(auth, "Bearer admin-session"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().contentType("application/zip")).andExpect(content().bytes(bytes.toByteArray()));

        mvc.perform(post(ROUTE + "/issues").header(auth, "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{" + SUBMISSION + ",\"logArchive\":\"invalid\"}"))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void attachmentUploadUsesTheExistingIssueAndItsAuthenticatedOwner() throws Exception {
        String route = ROUTE + "/issues/9f1f66e7-8fd6-4a5d-b3d4-a566e8dc3043/attachments";
        mvc.perform(put(route).contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}"))
                .andExpect(status().isUnauthorized());
        when(feedback.update(isNull(), any())).thenAnswer(invocation -> {
            LambdaUpdateWrapper<?> update = invocation.getArgument(1);
            String where = update.getSqlSegment();
            assertTrue(where.contains("user_id") && where.contains("feedback_type"));
            return update.getParamNameValuePairs().containsValue("user-id") ? 1 : 0;
        });
        mvc.perform(put(route).header("Authorization", "Bearer admin-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}"))
                .andExpect(jsonPath("$.code").value(404));
        mvc.perform(put(route).header("Authorization", "Bearer user-session")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"images\":[]}"))
                .andExpect(jsonPath("$.data").value("9f1f66e7-8fd6-4a5d-b3d4-a566e8dc3043"));
        verify(feedback, never()).insert(any(Feedback.class));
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
}
