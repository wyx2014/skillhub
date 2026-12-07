package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.common.SkillAuthManifest;
import com.tpcoworkhub.controller.ConvexController;
import com.tpcoworkhub.controller.SkillAuthAdminController;
import com.tpcoworkhub.controller.SkillAuthController;
import com.tpcoworkhub.controller.SkillsController;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.SkillVersionFile;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.SkillVersionFileMapper;
import com.tpcoworkhub.mapper.SkillVersionMapper;
import com.tpcoworkhub.mapper.UsersMapper;
import com.tpcoworkhub.security.SkillSecurityScanner;
import com.tpcoworkhub.service.impl.SkillsServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SkillAuthGovernanceTest {
    private SkillsServiceImpl service;
    private SkillVersionMapper versionMapper;
    private SkillVersionFileMapper fileMapper;
    private UsersMapper usersMapper;
    private UsersService usersService;
    private TokenService tokenService;
    private SkillAuthPolicyService policyService;

    private Users authorRow;
    private Users adminRow;
    private Users bobRow;
    private AuthUser authorAuth;
    private AuthUser adminAuth;
    private AuthUser bobAuth;

    private final Map<String, Skills> skillsStore = new LinkedHashMap<>();
    private final Map<String, SkillVersion> versionsStore = new LinkedHashMap<>();
    private final List<SkillVersionFile> filesStore = new ArrayList<>();
    private int idSeq = 1;

    @BeforeEach
    void setUp() {
        skillsStore.clear();
        versionsStore.clear();
        filesStore.clear();
        idSeq = 1;

        service = spy(new SkillsServiceImpl());
        versionMapper = mock(SkillVersionMapper.class);
        fileMapper = mock(SkillVersionFileMapper.class);
        usersMapper = mock(UsersMapper.class);
        usersService = mock(UsersService.class);
        policyService = mock(SkillAuthPolicyService.class);
        tokenService = new TokenService();
        ReflectionTestUtils.setField(tokenService, "secret", "skill-auth-governance-test-secret");
        ReflectionTestUtils.setField(tokenService, "ttlMs", 60_000L);
        ReflectionTestUtils.setField(tokenService, "refreshTtlMs", 120_000L);

        ReflectionTestUtils.setField(service, "skillVersionMapper", versionMapper);
        ReflectionTestUtils.setField(service, "skillVersionFileMapper", fileMapper);
        ReflectionTestUtils.setField(service, "usersMapper", usersMapper);
        ReflectionTestUtils.setField(service, "securityScanner", new SkillSecurityScanner());
        ReflectionTestUtils.setField(service, "tokenService", tokenService);
        ReflectionTestUtils.setField(service, "skillAuthPolicyService", policyService);

        authorRow = user("author-1", "alice", "user");
        adminRow = user("admin-1", "admin", "admin");
        bobRow = user("bob-1", "bob", "user");
        authorAuth = new AuthUser("author-1", "alice", "user");
        adminAuth = new AuthUser("admin-1", "admin", "admin");
        bobAuth = new AuthUser("bob-1", "bob", "user");

        when(usersMapper.selectById("author-1")).thenReturn(authorRow);
        when(usersMapper.selectById("admin-1")).thenReturn(adminRow);
        when(usersMapper.selectById("bob-1")).thenReturn(bobRow);
        when(usersMapper.selectOne(any(Wrapper.class))).thenReturn(authorRow);
        when(usersService.getById("author-1")).thenReturn(authorRow);
        when(usersService.getById("admin-1")).thenReturn(adminRow);
        when(usersService.getById("bob-1")).thenReturn(bobRow);

        when(policyService.bumpRevision(anyString())).thenReturn("1733550000001");

        // In-memory store backing service & mappers
        doAnswer(inv -> {
            Skills s = inv.getArgument(0);
            if (s.getId() == null) s.setId("skill-" + (idSeq++));
            skillsStore.put(s.getId(), s);
            return true;
        }).when(service).save(any(Skills.class));
        doAnswer(inv -> {
            Skills s = inv.getArgument(0);
            Skills existing = skillsStore.get(s.getId());
            if (existing == null) {
                skillsStore.put(s.getId(), s);
            } else {
                mergeNonNullSkill(existing, s);
            }
            return true;
        }).when(service).updateById(any(Skills.class));
        doAnswer(inv -> skillsStore.get(inv.getArgument(0))).when(service).getById(anyString());
        doAnswer(inv -> {
            if (skillsStore.isEmpty()) return null;
            return skillsStore.values().iterator().next();
        }).when(service).getOne(any(Wrapper.class), eq(false));
        doAnswer(inv -> new ArrayList<>(skillsStore.values())).when(service).list(any(Wrapper.class));

        when(versionMapper.insert(any(SkillVersion.class))).thenAnswer(inv -> {
            SkillVersion v = inv.getArgument(0);
            if (v.getId() == null) v.setId("ver-" + (idSeq++));
            versionsStore.put(v.getId(), v);
            return 1;
        });
        when(versionMapper.selectById(anyString())).thenAnswer(inv -> versionsStore.get(inv.getArgument(0)));
        when(versionMapper.selectList(any(Wrapper.class))).thenAnswer(inv -> new ArrayList<>(versionsStore.values()));
        when(versionMapper.updateById(any(SkillVersion.class))).thenAnswer(inv -> {
            SkillVersion patch = inv.getArgument(0);
            SkillVersion existing = versionsStore.get(patch.getId());
            if (existing != null) {
                if (patch.getAuthGrantStatus() != null) existing.setAuthGrantStatus(patch.getAuthGrantStatus());
                if (patch.getAuthApprovedBy() != null) existing.setAuthApprovedBy(patch.getAuthApprovedBy());
                if (patch.getAuthApprovedAt() != null) existing.setAuthApprovedAt(patch.getAuthApprovedAt());
                if (patch.getDeletedAt() != null) existing.setDeletedAt(patch.getDeletedAt());
                if (patch.getSafetyLevel() != null) existing.setSafetyLevel(patch.getSafetyLevel());
                if (patch.getSafetyScore() != null) existing.setSafetyScore(patch.getSafetyScore());
                if (patch.getSafetyReport() != null) existing.setSafetyReport(patch.getSafetyReport());
                if (patch.getScannerVersion() != null) existing.setScannerVersion(patch.getScannerVersion());
                if (patch.getScannedAt() != null) existing.setScannedAt(patch.getScannedAt());
            }
            return 1;
        });
        when(fileMapper.insert(any(SkillVersionFile.class))).thenAnswer(inv -> {
            filesStore.add(inv.getArgument(0));
            return 1;
        });
        when(fileMapper.selectList(any(Wrapper.class))).thenAnswer(inv -> new ArrayList<>(filesStore));
    }

    private static Users user(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        return u;
    }

    private static void mergeNonNullSkill(Skills target, Skills patch) {
        if (patch.getSkillName() != null) target.setSkillName(patch.getSkillName());
        if (patch.getDisplayName() != null) target.setDisplayName(patch.getDisplayName());
        if (patch.getName() != null) target.setName(patch.getName());
        if (patch.getSummary() != null) target.setSummary(patch.getSummary());
        if (patch.getDescription() != null) target.setDescription(patch.getDescription());
        if (patch.getVisibility() != null) target.setVisibility(patch.getVisibility());
        if (patch.getCategory() != null) target.setCategory(patch.getCategory());
        if (patch.getTags() != null) target.setTags(patch.getTags());
        if (patch.getApprovalStatus() != null) target.setApprovalStatus(patch.getApprovalStatus());
        if (patch.getRejectionReason() != null) target.setRejectionReason(patch.getRejectionReason());
        if (patch.getLatestVersionId() != null) target.setLatestVersionId(patch.getLatestVersionId());
        if (patch.getVersion() != null) target.setVersion(patch.getVersion());
        if (patch.getSafetyLevel() != null) target.setSafetyLevel(patch.getSafetyLevel());
        if (patch.getSafetyScore() != null) target.setSafetyScore(patch.getSafetyScore());
        if (patch.getSafetyReport() != null) target.setSafetyReport(patch.getSafetyReport());
        if (patch.getSafetyScannedAt() != null) target.setSafetyScannedAt(patch.getSafetyScannedAt());
        if (patch.getUpdatedAt() != null) target.setUpdatedAt(patch.getUpdatedAt());
    }

    private MockMultipartFile skillMd(String name, String targetUrl) {
        String md = "---\n"
                + "name: " + name + "\n"
                + "description: Corporate OA helper\n"
                + (targetUrl == null ? "" : "metadata:\n  auth:\n    mode: hub-token\n    targets:\n      - "
                + targetUrl + "\n    inject:\n      - header\n      - jsonBody\n    reason: Query OA leave\n")
                + "---\n# Guide\n";
        return new MockMultipartFile("files", "SKILL.md", "text/markdown", md.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void publishApproveNewVersionResetAndRevokeLifecycle() {
        doReturn(null).when(service).getOne(any(Wrapper.class), eq(false));
        SkillsService.PublishRequest req1 = new SkillsService.PublishRequest();
        req1.setSlug("oa-helper");
        req1.setDisplayName("OA Helper");
        req1.setVersion("1.0.0");
        req1.setVisibility("public");

        SkillsService.PublishResult pub1 = service.publish(authorAuth, req1,
                new MockMultipartFile[]{skillMd("oa-helper", "https://isp.tpasset.com/api/oa/")});
        SkillVersion v1 = versionsStore.get(pub1.getVersionId());
        Skills skill = skillsStore.get(pub1.getSkillId());
        assertNotNull(v1);
        assertEquals("pending", v1.getAuthGrantStatus());
        assertNotNull(v1.getAuthManifestJson());
        assertNull(v1.getAuthApprovedBy());
        assertNull(service.buildAuthAttestation(skill, v1));

        // Now getOne returns the created skill for approveSkill / subsequent publish
        doReturn(skill).when(service).getOne(any(Wrapper.class), eq(false));

        // Approve without approveAuthGrant MUST fail
        IllegalArgumentException err = assertThrows(IllegalArgumentException.class,
                () -> service.approveSkill(adminAuth, skill.getId(), false, false));
        assertTrue(err.getMessage().contains("Token"));
        assertEquals("pending", v1.getAuthGrantStatus());

        // Approve with approveAuthGrant=true succeeds and unlocks HMAC attestation
        service.approveSkill(adminAuth, skill.getId(), false, true);
        assertEquals("approved", skill.getApprovalStatus());
        assertEquals("approved", v1.getAuthGrantStatus());
        assertEquals("admin-1", v1.getAuthApprovedBy());
        assertNotNull(v1.getAuthApprovedAt());

        String attestation = service.buildAuthAttestation(skill, v1);
        assertNotNull(attestation);
        TokenService.SkillAuthAttestation parsed = tokenService.verifySkillAuthAttestation(attestation);
        assertNotNull(parsed);
        assertEquals(skill.getId(), parsed.getSkillId());
        assertEquals("oa-helper", parsed.getSkillName());
        assertEquals(v1.getId(), parsed.getVersionId());
        assertEquals(v1.getFingerprint(), parsed.getFingerprint());
        assertTrue(tokenService.verifySkillAuthAttestation(
                attestation, skill.getId(), "oa-helper", v1.getId(), v1.getFingerprint(), v1.getAuthManifestJson()));
        // Attestation token MUST NOT be accepted as access or refresh token
        assertNull(tokenService.verify(attestation));
        assertNull(tokenService.verifyRefresh(attestation));
        // Tampered attestation fails
        assertNull(tokenService.verifySkillAuthAttestation(attestation + "x"));

        // Publish v1.0.1 with same auth: NEVER inherits v1.0.0's approved grant
        SkillsService.PublishRequest req2 = new SkillsService.PublishRequest();
        req2.setSkillId(skill.getId());
        req2.setSlug("oa-helper");
        req2.setDisplayName("OA Helper");
        req2.setVersion("1.0.1");
        req2.setVisibility("public");
        SkillsService.PublishResult pub2 = service.publish(authorAuth, req2,
                new MockMultipartFile[]{skillMd("oa-helper", "https://isp.tpasset.com/api/oa/")});
        SkillVersion v2 = versionsStore.get(pub2.getVersionId());
        assertEquals("pending", v2.getAuthGrantStatus());
        assertNull(v2.getAuthApprovedBy());
        assertEquals("pending", skill.getApprovalStatus());
        assertNull(service.buildAuthAttestation(skill, v2));

        // Approve v1.0.1 then revoke it
        service.approveSkill(adminAuth, skill.getId(), false, true);
        assertEquals("approved", v2.getAuthGrantStatus());
        assertNotNull(service.buildAuthAttestation(skill, v2));

        assertThrows(SecurityException.class, () -> service.revokeAuthGrant(authorAuth, v2.getId()));
        SkillsService.AuthGrantRevokeResult revoked = service.revokeAuthGrant(adminAuth, v2.getId());
        assertEquals("revoked", revoked.getAuthGrantStatus());
        assertEquals("1733550000001", revoked.getPolicyRevision());
        assertEquals("revoked", v2.getAuthGrantStatus());
        assertNull(service.buildAuthAttestation(skill, v2));
        verify(policyService).bumpRevision("admin-1");
    }

    @Test
    void verifyEndpointAndConvexPendingReviewExposeAuthStateAndScopeDiffs() throws Exception {
        Skills skill = new Skills();
        skill.setId("skill-oa");
        skill.setOwnerUserId("author-1");
        skill.setSlug("oa-helper");
        skill.setSkillName("oa-helper");
        skill.setDisplayName("OA Helper");
        skill.setVisibility("public");
        skill.setApprovalStatus("approved");
        skill.setLatestVersionId("ver-1");
        skillsStore.put(skill.getId(), skill);

        SkillAuthManifest m1 = new SkillAuthManifest("hub-token",
                Collections.singletonList("https://isp.tpasset.com/api/oa/"),
                Collections.singletonList("header"), "Read OA");
        SkillVersion v1 = new SkillVersion();
        v1.setId("ver-1");
        v1.setSkillId("skill-oa");
        v1.setVersion("1.0.0");
        v1.setFingerprint("fp-111");
        v1.setReadmePath("SKILL.md");
        v1.setAuthManifestJson(SkillAuthManifest.toCanonicalJson(m1));
        v1.setAuthGrantStatus("approved");
        v1.setAuthApprovedBy("admin-1");
        v1.setAuthApprovedAt(1733550000000L);
        versionsStore.put(v1.getId(), v1);

        SkillVersion vRevoked = new SkillVersion();
        vRevoked.setId("ver-rev");
        vRevoked.setSkillId("skill-oa");
        vRevoked.setVersion("0.9.0");
        vRevoked.setFingerprint("fp-090");
        vRevoked.setReadmePath("SKILL.md");
        vRevoked.setAuthManifestJson(SkillAuthManifest.toCanonicalJson(m1));
        vRevoked.setAuthGrantStatus("revoked");
        versionsStore.put(vRevoked.getId(), vRevoked);

        // Private unapproved skill owned by alice: bob must NOT learn its details via /verify
        Skills privateSkill = new Skills();
        privateSkill.setId("skill-priv");
        privateSkill.setOwnerUserId("author-1");
        privateSkill.setSlug("secret-skill");
        privateSkill.setVisibility("private");
        privateSkill.setApprovalStatus("pending");
        skillsStore.put(privateSkill.getId(), privateSkill);
        SkillVersion vPriv = new SkillVersion();
        vPriv.setId("ver-priv");
        vPriv.setSkillId("skill-priv");
        vPriv.setVersion("1.0.0");
        vPriv.setFingerprint("fp-priv");
        vPriv.setAuthManifestJson(SkillAuthManifest.toCanonicalJson(m1));
        vPriv.setAuthGrantStatus("approved");
        versionsStore.put(vPriv.getId(), vPriv);

        ConvexController convex = new ConvexController();
        ReflectionTestUtils.setField(convex, "skillsService", service);
        ReflectionTestUtils.setField(convex, "usersService", usersService);
        ReflectionTestUtils.setField(convex, "tokenService", tokenService);
        ReflectionTestUtils.setField(convex, "skillVersionFileMapper", fileMapper);
        ReflectionTestUtils.setField(convex, "skillVersionMapper", versionMapper);

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokenService);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        convex,
                        new SkillAuthController(usersService, service),
                        new SkillAuthAdminController(usersService, policyService, service))
                .addMappedInterceptors(new String[]{"/tpcoworkapi/skill-auth/**", "/tpcoworkapi/admin/skill-auth/**"}, auth)
                .build();

        String bobToken = tokenService.issue(bobRow);
        String adminToken = tokenService.issue(adminRow);

        // POST /tpcoworkapi/skill-auth/verify
        mvc.perform(post("/tpcoworkapi/skill-auth/verify")
                        .header("Authorization", "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versions\":["
                                + "{\"versionId\":\"ver-1\",\"fingerprint\":\"fp-111\"},"
                                + "{\"versionId\":\"ver-rev\",\"fingerprint\":\"fp-090\"},"
                                + "{\"versionId\":\"ver-priv\",\"fingerprint\":\"fp-priv\"}"
                                + "]}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.results.ver-1.valid").value(true))
                .andExpect(jsonPath("$.data.results.ver-1.authGrantStatus").value("approved"))
                .andExpect(jsonPath("$.data.results.ver-1.fingerprintMatches").value(true))
                .andExpect(jsonPath("$.data.results.ver-1.skillApproved").value(true))
                .andExpect(jsonPath("$.data.results.ver-1.authAttestation").isNotEmpty())
                .andExpect(jsonPath("$.data.results.ver-rev.valid").value(false))
                .andExpect(jsonPath("$.data.results.ver-rev.authGrantStatus").value("revoked"))
                .andExpect(jsonPath("$.data.results.ver-rev.authAttestation").doesNotExist())
                .andExpect(jsonPath("$.data.results.ver-priv.valid").value(false))
                .andExpect(jsonPath("$.data.results.ver-priv.authGrantStatus").value("none"))
                .andExpect(jsonPath("$.data.results.ver-priv.authManifest").doesNotExist());

        // Fingerprint mismatch returns valid=false & null attestation
        mvc.perform(post("/tpcoworkapi/skill-auth/verify")
                        .header("Authorization", "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versions\":[{\"versionId\":\"ver-1\",\"fingerprint\":\"tampered\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.results.ver-1.valid").value(false))
                .andExpect(jsonPath("$.data.results.ver-1.fingerprintMatches").value(false))
                .andExpect(jsonPath("$.data.results.ver-1.authAttestation").doesNotExist());

        // Convex skills:listPendingReview exposes authManifestChanged when scope changes
        SkillAuthManifest m2 = new SkillAuthManifest("hub-token",
                Arrays.asList("https://isp.tpasset.com/api/oa/", "https://isp.tpasset.com/api/hr/"),
                Arrays.asList("header", "jsonBody"), "Expanded scope");
        SkillVersion v2 = new SkillVersion();
        v2.setId("ver-2");
        v2.setSkillId("skill-oa");
        v2.setVersion("2.0.0");
        v2.setFingerprint("fp-222");
        v2.setReadmePath("SKILL.md");
        v2.setSafetyLevel("safe");
        v2.setSafetyScore(100);
        v2.setSafetyReport("{\"level\":\"safe\",\"score\":100,\"counts\":{},\"findings\":[]}");
        v2.setScannerVersion(SkillSecurityScanner.VERSION);
        v2.setScannedAt(1733550000000L);
        v2.setAuthManifestJson(SkillAuthManifest.toCanonicalJson(m2));
        v2.setAuthGrantStatus("pending");
        versionsStore.put(v2.getId(), v2);
        skill.setApprovalStatus("pending");
        skill.setLatestVersionId("ver-2");

        doReturn(Collections.singletonList(skill)).when(service).list(any(Wrapper.class));
        when(versionMapper.selectOne(any(Wrapper.class))).thenReturn(v1);

        mvc.perform(post("/tpcoworkapi/convex/query")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"path\":\"skills:listPendingReview\",\"args\":{}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].latestVersion.authGrantStatus").value("pending"))
                .andExpect(jsonPath("$[0].latestVersion.authManifest.targets.length()").value(2))
                .andExpect(jsonPath("$[0].latestVersion.authAttestation").doesNotExist())
                .andExpect(jsonPath("$[0].previousApprovedAuthManifest.targets[0]").value("https://isp.tpasset.com/api/oa/"))
                .andExpect(jsonPath("$[0].authManifestChanged").value(true));

        // REST revoke endpoint works for admin and rejects non-admin
        doReturn(skill).when(service).getOne(any(Wrapper.class), eq(false));
        mvc.perform(post("/tpcoworkapi/admin/skill-auth/versions/ver-1/revoke")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isForbidden());
        mvc.perform(post("/tpcoworkapi/admin/skill-auth/versions/ver-1/revoke")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.authGrantStatus").value("revoked"));
    }

    @Test
    void legacyCrudEndpointsStripProtectedFieldsAndPreventPrivilegeEscalation() throws Exception {
        SkillsService mockSkills = mock(SkillsService.class);
        when(mockSkills.addSkill(any(Skills.class))).thenReturn(true);
        when(mockSkills.updateSkill(any(Skills.class))).thenReturn(true);

        Skills existing = new Skills();
        existing.setId("skill-1");
        existing.setOwnerUserId("author-1");
        existing.setVisibility("private");
        existing.setApprovalStatus("rejected");
        existing.setFeatured(0L);
        existing.setIsBuiltin(0L);
        when(mockSkills.getById("skill-1")).thenReturn(existing);

        SkillsController controller = new SkillsController();
        ReflectionTestUtils.setField(controller, "skillsService", mockSkills);
        ReflectionTestUtils.setField(controller, "usersService", usersService);

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokenService);

        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .addMappedInterceptors(new String[]{"/tpcoworkapi/skills/**"}, auth)
                .build();

        String authorToken = tokenService.issue(authorRow);

        // Non-admin attempting to forge approvalStatus, featured, isBuiltin, safetyLevel on POST
        mvc.perform(post("/tpcoworkapi/skills")
                        .header("Authorization", "Bearer " + authorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Forged\",\"visibility\":\"public\","
                                + "\"approvalStatus\":\"approved\",\"featured\":1,\"isBuiltin\":1,"
                                + "\"safetyLevel\":\"safe\",\"latestVersionId\":\"hijack\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Skills> addCaptor = ArgumentCaptor.forClass(Skills.class);
        verify(mockSkills).addSkill(addCaptor.capture());
        Skills created = addCaptor.getValue();
        assertEquals("author-1", created.getOwnerUserId());
        assertEquals("pending", created.getApprovalStatus());
        assertEquals(Long.valueOf(0L), created.getFeatured());
        assertEquals(Long.valueOf(0L), created.getIsBuiltin());
        assertNull(created.getSafetyLevel());
        assertNull(created.getLatestVersionId());

        // Non-admin attempting to forge protected fields on PUT
        mvc.perform(put("/tpcoworkapi/skills")
                        .header("Authorization", "Bearer " + authorToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":\"skill-1\",\"displayName\":\"Renamed\",\"visibility\":\"public\","
                                + "\"approvalStatus\":\"approved\",\"featured\":1,\"isBuiltin\":1,"
                                + "\"safetyLevel\":\"safe\",\"ownerUserId\":\"admin-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ArgumentCaptor<Skills> updateCaptor = ArgumentCaptor.forClass(Skills.class);
        verify(mockSkills).updateSkill(updateCaptor.capture());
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
    }
}
