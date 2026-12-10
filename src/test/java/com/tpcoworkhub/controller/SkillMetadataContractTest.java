package com.tpcoworkhub.controller;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.SkillVersionFile;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.SkillVersionFileMapper;
import com.tpcoworkhub.mapper.SkillVersionMapper;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SkillMetadataContractTest {
    private SkillsService skillsService;
    private UsersService usersService;
    private TokenService tokenService;
    private SkillVersionFileMapper versionFileMapper;
    private MockMvc mvc;

    private final AuthUser author = new AuthUser("wangyb-id", "wangyb", "user");
    private final AuthUser admin = new AuthUser("admin-id", "admin", "admin");
    private final AuthUser otherUser = new AuthUser("bob-id", "bob", "user");

    @BeforeEach
    void setUp() {
        skillsService = mock(SkillsService.class);
        usersService = mock(UsersService.class);
        tokenService = mock(TokenService.class);
        versionFileMapper = mock(SkillVersionFileMapper.class);
        SkillVersionMapper versionMapper = mock(SkillVersionMapper.class);

        when(tokenService.verify("author-token")).thenReturn(author);
        when(tokenService.verify("admin-token")).thenReturn(admin);
        when(tokenService.verify("other-token")).thenReturn(otherUser);

        Users wangybRow = user("wangyb-id", "wangyb", "user");
        Users adminRow = user("admin-id", "admin", "admin");
        Users bobRow = user("bob-id", "bob", "user");
        when(usersService.getById("wangyb-id")).thenReturn(wangybRow);
        when(usersService.getById("admin-id")).thenReturn(adminRow);
        when(usersService.getById("bob-id")).thenReturn(bobRow);
        when(versionFileMapper.selectList(any())).thenReturn(Collections.<SkillVersionFile>emptyList());

        ConvexController convex = new ConvexController();
        ReflectionTestUtils.setField(convex, "skillsService", skillsService);
        ReflectionTestUtils.setField(convex, "usersService", usersService);
        ReflectionTestUtils.setField(convex, "tokenService", tokenService);
        ReflectionTestUtils.setField(convex, "skillVersionFileMapper", versionFileMapper);
        ReflectionTestUtils.setField(convex, "skillVersionMapper", versionMapper);

        SkillsController rest = new SkillsController();
        ReflectionTestUtils.setField(rest, "skillsService", skillsService);
        ReflectionTestUtils.setField(rest, "usersService", usersService);

        AuthInterceptor interceptor = new AuthInterceptor();
        ReflectionTestUtils.setField(interceptor, "tokenService", tokenService);

        mvc = MockMvcBuilders.standaloneSetup(convex, rest)
                .addMappedInterceptors(new String[]{"/tpcoworkapi/skills/**"}, interceptor)
                .build();
    }

    private Users user(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        return u;
    }

    @Test
    void convexListAndDetailExposeSkillNameWithSlugFallback() throws Exception {
        Skills mismatched = new Skills();
        mismatched.setId("skill-a");
        mismatched.setOwnerUserId("wangyb-id");
        mismatched.setSlug("self-improving-agent");
        mismatched.setSkillName("self-improvement");
        mismatched.setDisplayName("Self Improving Agent");
        mismatched.setVisibility("public");
        mismatched.setApprovalStatus("approved");
        mismatched.setLatestVersionId("ver-a");
        mismatched.setVersion("1.0.0");

        Skills fallbackSkill = new Skills();
        fallbackSkill.setId("skill-b");
        fallbackSkill.setOwnerUserId("bob-id");
        fallbackSkill.setSlug("legacy-tool");
        fallbackSkill.setDisplayName("Legacy Tool");
        fallbackSkill.setVisibility("public");
        fallbackSkill.setApprovalStatus("approved");
        fallbackSkill.setVersion("1.0.0");

        when(skillsService.list(any())).thenReturn(Arrays.asList(mismatched, fallbackSkill));
        when(skillsService.resolveSkillName(mismatched)).thenReturn("self-improvement");
        when(skillsService.resolveSkillName(fallbackSkill)).thenReturn("legacy-tool");
        SkillVersion verA = new SkillVersion();
        verA.setId("ver-a");
        verA.setSkillId("skill-a");
        verA.setVersion("1.0.0");
        verA.setReadmePath("SKILL.md");
        when(skillsService.detail(isNull(), eq("skill-a")))
                .thenReturn(new SkillsService.SkillDetail(mismatched, verA, Collections.<SkillsService.FileMeta>emptyList()));

        mvc.perform(post("/tpcoworkapi/convex/query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"skills:listPublicPageV4\",\"args\":{}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page[0].skill._id").value("skill-a"))
                .andExpect(jsonPath("$.page[0].skill.slug").value("self-improving-agent"))
                .andExpect(jsonPath("$.page[0].skill.skillName").value("self-improvement"))
                .andExpect(jsonPath("$.page[0].ownerHandle").value("wangyb"))
                .andExpect(jsonPath("$.page[1].skill.slug").value("legacy-tool"))
                .andExpect(jsonPath("$.page[1].skill.skillName").value("legacy-tool"));

        when(skillsService.getById("skill-a")).thenReturn(mismatched);
        mvc.perform(post("/tpcoworkapi/convex/query")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"skills:getBySlug\",\"args\":{\"skillId\":\"skill-a\",\"ownerHandle\":\"wangyb\",\"slug\":\"self-improving-agent\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skill._id").value("skill-a"))
                .andExpect(jsonPath("$.skill.skillName").value("self-improvement"))
                .andExpect(jsonPath("$.ownerHandle").value("wangyb"));
    }

    @Test
    void convexPublishAllowsAdminOnExistingSkillIdAndRejectsOtherUsers() throws Exception {
        String uploadResp = mvc.perform(post("/tpcoworkapi/convex/upload")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("---\nname: self-improvement\n---\n# Guide"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String storageId = uploadResp.replaceAll(".*\"storageId\":\"([^\"]+)\".*", "$1");

        String body = "{\"path\":\"skills:publishVersion\",\"args\":{"
                + "\"skillId\":\"skill-a\","
                + "\"ownerHandle\":\"wangyb\","
                + "\"slug\":\"self-improving-agent\","
                + "\"displayName\":\"Self Improving Agent\","
                + "\"version\":\"1.0.1\","
                + "\"changelog\":\"Admin update\","
                + "\"files\":[{\"path\":\"SKILL.md\",\"storageId\":\"" + storageId + "\",\"contentType\":\"text/markdown\"}]"
                + "}}";

        mvc.perform(post("/tpcoworkapi/convex/action")
                        .header("Authorization", "Bearer other-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("仅作者本人和管理员可以发布新版本"));

        when(skillsService.publish(eq(admin), any(SkillsService.PublishRequest.class), any()))
                .thenReturn(new SkillsService.PublishResult("published", "skill-a", "ver-2", "fp", 1, "safe", 100, "self-improvement"));

        mvc.perform(post("/tpcoworkapi/convex/action")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skillId").value("skill-a"))
                .andExpect(jsonPath("$.skillName").value("self-improvement"));

        ArgumentCaptor<SkillsService.PublishRequest> captor = ArgumentCaptor.forClass(SkillsService.PublishRequest.class);
        verify(skillsService).publish(eq(admin), captor.capture(), any());
        assertEquals("skill-a", captor.getValue().getSkillId());
        assertEquals("wangyb", captor.getValue().getOwnerHandle());
        assertEquals("self-improving-agent", captor.getValue().getSlug());
    }

    @Test
    void convexApproveDelegatesAndSurfacesConflictMessage() throws Exception {
        doThrow(new IllegalArgumentException(
                "公开技能库中已存在同名技能「self-improvement」（对应技能 self-improving-agent，作者：wangyb），请由原作者或管理员在原技能页面发布新版本，不要重复创建"))
                .when(skillsService).approveSkill(eq(admin), eq("dup-skill"), eq(false));

        mvc.perform(post("/tpcoworkapi/convex/mutation")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"skills:approve\",\"args\":{\"skillId\":\"dup-skill\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(
                        "公开技能库中已存在同名技能「self-improvement」（对应技能 self-improving-agent，作者：wangyb），请由原作者或管理员在原技能页面发布新版本，不要重复创建"));
    }

    @Test
    void restDetailAndPublishExposeSkillNameAndSupportSkillIdTarget() throws Exception {
        Skills detailSkill = new Skills();
        detailSkill.setId("skill-a");
        detailSkill.setSlug("self-improving-agent");
        detailSkill.setSkillName("self-improvement");
        detailSkill.setDisplayName("Self Improving Agent");
        when(skillsService.detail(eq(admin), eq("skill-a")))
                .thenReturn(new SkillsService.SkillDetail(detailSkill, null, Collections.<SkillsService.FileMeta>emptyList()));

        mvc.perform(get("/tpcoworkapi/skills/skill-a")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.skill.skillName").value("self-improvement"));

        MockMultipartFile file = new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: self-improvement\n---\n# Guide".getBytes(StandardCharsets.UTF_8));
        when(skillsService.publish(eq(otherUser), any(SkillsService.PublishRequest.class), any()))
                .thenThrow(new SecurityException("仅作者本人和管理员可以发布新版本"));

        mvc.perform(multipart("/tpcoworkapi/skills/publish")
                        .file(file)
                        .param("skillId", "skill-a")
                        .param("displayName", "Self Improving Agent")
                        .param("version", "1.0.1")
                        .header("Authorization", "Bearer other-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("仅作者本人和管理员可以发布新版本"));
    }

    @Test
    void restAndConvexPublishForwardPreserveExistingFilesAndDoNotDefaultVisibilityOnRest() throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: self-improvement\ndescription: Updated doc\n---\n# Guide".getBytes(StandardCharsets.UTF_8));
        when(skillsService.publish(eq(author), any(SkillsService.PublishRequest.class), any()))
                .thenReturn(new SkillsService.PublishResult("published", "skill-a", "ver-2", "fp", 2, "safe", 100, "self-improvement"));

        // REST publish omitting visibility leaves visibility null so existing public skills stay public.
        mvc.perform(multipart("/tpcoworkapi/skills/publish")
                        .file(file)
                        .param("skillId", "skill-a")
                        .param("displayName", "Self Improving Agent")
                        .param("version", "1.0.1")
                        .param("preserveExistingFiles", "true")
                        .header("Authorization", "Bearer author-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.fileCount").value(2));

        ArgumentCaptor<SkillsService.PublishRequest> restCaptor = ArgumentCaptor.forClass(SkillsService.PublishRequest.class);
        verify(skillsService).publish(eq(author), restCaptor.capture(), any());
        assertNull(restCaptor.getValue().getVisibility());
        assertTrue(restCaptor.getValue().isPreserveExistingFiles());

        // Convex skills:publishVersion forwards preserveExistingFiles flag.
        String uploadResp = mvc.perform(post("/tpcoworkapi/convex/upload")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("---\nname: self-improvement\ndescription: Updated doc\n---\n# Guide"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String storageId = uploadResp.replaceAll(".*\"storageId\":\"([^\"]+)\".*", "$1");

        String convexBody = "{\"path\":\"skills:publishVersion\",\"args\":{"
                + "\"skillId\":\"skill-a\","
                + "\"ownerHandle\":\"wangyb\","
                + "\"slug\":\"self-improving-agent\","
                + "\"displayName\":\"Self Improving Agent\","
                + "\"version\":\"1.0.2\","
                + "\"changelog\":\"Incremental update\","
                + "\"preserveExistingFiles\":true,"
                + "\"files\":[{\"path\":\"SKILL.md\",\"storageId\":\"" + storageId + "\",\"contentType\":\"text/markdown\"}]"
                + "}}";

        mvc.perform(post("/tpcoworkapi/convex/action")
                        .header("Authorization", "Bearer author-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(convexBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionId").value("ver-2"));

        ArgumentCaptor<SkillsService.PublishRequest> convexCaptor = ArgumentCaptor.forClass(SkillsService.PublishRequest.class);
        verify(skillsService, times(2)).publish(eq(author), convexCaptor.capture(), any());
        assertTrue(convexCaptor.getAllValues().get(1).isPreserveExistingFiles());
        assertFalse(restCaptor.getValue().getSkillId().isEmpty());
    }

    @Test
    void legacyCrudEndpointsStripProtectedFieldsAndPreventPrivilegeEscalation() throws Exception {
        when(skillsService.addSkill(any(Skills.class))).thenReturn(true);
        when(skillsService.updateSkill(any(Skills.class))).thenReturn(true);

        Skills existing = new Skills();
        existing.setId("skill-1");
        existing.setOwnerUserId(author.getId());
        existing.setVisibility("private");
        existing.setApprovalStatus("rejected");
        existing.setFeatured(0L);
        existing.setIsBuiltin(0L);
        when(skillsService.getById("skill-1")).thenReturn(existing);

        // Non-admin attempting to forge approvalStatus, featured, isBuiltin, safetyLevel on POST
        mvc.perform(post("/tpcoworkapi/skills")
                        .header("Authorization", "Bearer author-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Forged\",\"visibility\":\"public\","
                                + "\"approvalStatus\":\"approved\",\"featured\":1,\"isBuiltin\":1,"
                                + "\"safetyLevel\":\"safe\",\"latestVersionId\":\"hijack\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Skills> addCaptor = ArgumentCaptor.forClass(Skills.class);
        verify(skillsService).addSkill(addCaptor.capture());
        Skills created = addCaptor.getValue();
        assertEquals(author.getId(), created.getOwnerUserId());
        assertEquals("pending", created.getApprovalStatus());
        assertEquals(Long.valueOf(0L), created.getFeatured());
        assertEquals(Long.valueOf(0L), created.getIsBuiltin());
        assertNull(created.getSafetyLevel());
        assertNull(created.getLatestVersionId());

        // Non-admin attempting to forge protected fields on PUT
        mvc.perform(put("/tpcoworkapi/skills")
                        .header("Authorization", "Bearer author-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"skill-1\",\"displayName\":\"Renamed\",\"visibility\":\"public\","
                                + "\"approvalStatus\":\"approved\",\"featured\":1,\"isBuiltin\":1,"
                                + "\"safetyLevel\":\"safe\",\"ownerUserId\":\"admin-id\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Skills> updateCaptor = ArgumentCaptor.forClass(Skills.class);
        verify(skillsService).updateSkill(updateCaptor.capture());
        Skills patch = updateCaptor.getValue();
        assertEquals("skill-1", patch.getId());
        assertEquals("Renamed", patch.getDisplayName());
        assertEquals("public", patch.getVisibility());
        // Switching private -> public by non-admin resets approvalStatus to pending (never "approved")
        assertEquals("pending", patch.getApprovalStatus());
        assertNull(patch.getFeatured());
        assertNull(patch.getIsBuiltin());
        assertNull(patch.getSafetyLevel());
        assertNull(patch.getOwnerUserId());

        // Demoted admin with stale admin token must be rejected when trying to modify another user's skill
        Users demotedAdmin = user("admin-id", "admin", "user");
        when(usersService.getById("admin-id")).thenReturn(demotedAdmin);
        mvc.perform(put("/tpcoworkapi/skills")
                        .header("Authorization", "Bearer admin-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"skill-1\",\"displayName\":\"Hijacked\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));
    }
}
