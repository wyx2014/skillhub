package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.config.WebConfig;
import com.tpcoworkhub.controller.ConvexController;
import com.tpcoworkhub.controller.SkillsController;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.SkillVersionFile;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.mapper.SkillVersionFileMapper;
import com.tpcoworkhub.mapper.SkillVersionMapper;
import com.tpcoworkhub.mapper.SkillsMapper;
import com.tpcoworkhub.mapper.UsersMapper;
import com.tpcoworkhub.security.SkillSecurityScanner;
import com.tpcoworkhub.service.impl.SkillsServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PopularSkillsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private SkillsServiceImpl service;
    private SkillVersionMapper versionMapper;
    private SkillVersionFileMapper fileMapper;
    private UsersMapper usersMapper;
    private MutableClock clock;

    private final AuthUser author = new AuthUser("user-alice", "alice", "user");
    private final AuthUser admin = new AuthUser("user-admin", "admin", "admin");

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }

    @BeforeEach
    void setUp() {
        service = spy(new SkillsServiceImpl());
        versionMapper = mock(SkillVersionMapper.class);
        fileMapper = mock(SkillVersionFileMapper.class);
        usersMapper = mock(UsersMapper.class);
        clock = new MutableClock(1_735_000_000_000L);

        ReflectionTestUtils.setField(service, "skillVersionMapper", versionMapper);
        ReflectionTestUtils.setField(service, "skillVersionFileMapper", fileMapper);
        ReflectionTestUtils.setField(service, "usersMapper", usersMapper);
        ReflectionTestUtils.setField(service, "securityScanner", new SkillSecurityScanner());
        ReflectionTestUtils.setField(service, "clock", clock);
        ReflectionTestUtils.setField(service, "popularCacheTtlSeconds", 60);
    }

    private Skills skill(
            String id,
            String ownerId,
            String slug,
            String skillName,
            String displayName,
            String summary,
            String category,
            String tags,
            String version,
            String latestVersionId,
            Long downloadCount,
            String safetyLevel,
            String visibility,
            String approvalStatus,
            Long updatedAt,
            Long deletedAt) {
        Skills s = new Skills();
        s.setId(id);
        s.setOwnerUserId(ownerId);
        s.setSlug(slug);
        s.setSkillName(skillName);
        s.setDisplayName(displayName);
        s.setName(displayName);
        s.setSummary(summary);
        s.setDescription(summary);
        s.setCategory(category);
        s.setTags(tags);
        s.setVersion(version);
        s.setLatestVersionId(latestVersionId);
        s.setDownloadCount(downloadCount);
        s.setSafetyLevel(safetyLevel);
        s.setVisibility(visibility);
        s.setApprovalStatus(approvalStatus);
        s.setUpdatedAt(updatedAt);
        s.setDeletedAt(deletedAt);
        return s;
    }

    private Users user(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        return u;
    }

    private SkillVersion versionRow(String id, String version) {
        SkillVersion v = new SkillVersion();
        v.setId(id);
        v.setVersion(version);
        return v;
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void sortsByDownloadCountDescUpdatedAtDescIdAscAndUsesLightweightBatchQueriesWithoutFileReads() {
        Skills sLowOld = skill("skill-c", "u1", "low-old", "low-old", "Low Old", "Summary C",
                "general", "", "1.0.0", "ver-c", 5L, "safe", "public", "approved", 1000L, null);
        Skills sTieOlder = skill("skill-b", "u2", "tie-older", null, "Tie Older", "Summary B",
                "coding", "  , alpha , , beta , ", "1.0.0", "ver-b", 40L, "warning", "public", "approved", 2000L, null);
        Skills sTieNewer = skill("skill-a", "u1", "tie-newer", "tie-canonical", "Tie Newer", "Summary A",
                "data", "sql,bi", "1.0.0", "ver-a", 40L, "safe", "public", "approved", 3000L, null);
        Skills sTop = skill("skill-top", "u1", "top-skill", "top-skill", "Top Skill", "Top summary",
                null, "   ", "2.0.0", "ver-top", 120L, "safe", "public", "approved", 1500L, null);
        Skills sNullDownloads = skill("skill-zero", "u2", "null-downloads", "null-downloads", "Null Downloads", "Zero summary",
                "writing", null, "1.0.0", "ver-zero", null, null, "public", "approved", 5000L, null);
        Skills sTieSameTsB = skill("skill-z", "u2", "tie-z", "tie-z", "Tie Z", "Z",
                "ui", "design", "1.0.0", "ver-z", 0L, "safe", "public", "approved", 5000L, null);

        doReturn(Arrays.asList(sLowOld, sTieOlder, sTieNewer, sTop, sNullDownloads, sTieSameTsB))
                .when(service).list(any(Wrapper.class));
        when(usersMapper.selectList(any(Wrapper.class)))
                .thenReturn(Arrays.asList(user("u1", "alice", "user"), user("u2", "bob", "user")));
        when(versionMapper.selectList(any(Wrapper.class)))
                .thenReturn(Arrays.asList(
                        versionRow("ver-top", "2.1.0"),
                        versionRow("ver-a", "1.2.0"),
                        versionRow("ver-b", "1.0.0"),
                        versionRow("ver-c", "1.0.0"),
                        versionRow("ver-zero", "1.0.0"),
                        versionRow("ver-z", "1.0.0")));

        SkillsService.PopularSkillsResponse response = service.listPopularSkills(10);
        List<SkillsService.PopularSkillItem> items = response.getItems();
        assertEquals(6, items.size());

        // Order: 120 (top) -> 40/3000 (a) -> 40/2000 (b) -> 5 (c) -> 0/5000/skill-z -> null(=0)/5000/skill-zero
        assertEquals(Arrays.asList("skill-top", "skill-a", "skill-b", "skill-c", "skill-z", "skill-zero"),
                Arrays.asList(
                        items.get(0).getId(),
                        items.get(1).getId(),
                        items.get(2).getId(),
                        items.get(3).getId(),
                        items.get(4).getId(),
                        items.get(5).getId()));

        // Verify SQL wrapper filters, order, limit, and lightweight batch queries.
        ArgumentCaptor<Wrapper> skillQueryCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(service, times(1)).list(skillQueryCaptor.capture());
        QueryWrapper<Skills> capturedSkillQuery = (QueryWrapper<Skills>) skillQueryCaptor.getValue();
        String skillSql = capturedSkillQuery.getCustomSqlSegment();
        assertTrue(skillSql.contains("deleted_at IS NULL"), skillSql);
        assertTrue(skillSql.contains("visibility ="), skillSql);
        assertTrue(skillSql.contains("approval_status ="), skillSql);
        assertTrue(skillSql.contains("latest_version_id IS NOT NULL"), skillSql);
        assertTrue(skillSql.contains("ORDER BY COALESCE(download_count, 0) DESC, updated_at DESC, id ASC LIMIT 50"), skillSql);

        ArgumentCaptor<Wrapper> userQueryCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(usersMapper, times(1)).selectList(userQueryCaptor.capture());
        assertEquals("id,username", ((QueryWrapper<Users>) userQueryCaptor.getValue()).getSqlSelect());

        ArgumentCaptor<Wrapper> versionQueryCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(versionMapper, times(1)).selectList(versionQueryCaptor.capture());
        assertEquals("id,version", ((QueryWrapper<SkillVersion>) versionQueryCaptor.getValue()).getSqlSelect());

        // Strictly never reads skill_version_files or any file content.
        verifyNoInteractions(fileMapper);

        // Verify field normalization.
        SkillsService.PopularSkillItem top = items.get(0);
        assertEquals("skill-top", top.getUnderscoreId());
        assertEquals("2.1.0", top.getVersion());
        assertEquals("alice", top.getOwnerHandle());
        assertEquals(Collections.emptyList(), top.getCategories());
        assertEquals(Collections.emptyList(), top.getTags());
        assertEquals(120L, top.getDownloadCount());

        SkillsService.PopularSkillItem tieOlder = items.get(2);
        assertEquals("tie-older", tieOlder.getSkillName(), "missing skillName falls back to slug");
        assertEquals(Arrays.asList("alpha", "beta"), tieOlder.getTags(), "blank tags stripped");
        assertEquals(Collections.singletonList("coding"), tieOlder.getCategories());

        SkillsService.PopularSkillItem zeroItem = items.get(5);
        assertEquals(0L, zeroItem.getDownloadCount(), "null downloadCount becomes 0");
    }

    @Test
    void strictlyExcludesPrivatePendingRejectedDeletedAndVersionlessSkills() {
        List<Skills> mixed = Arrays.asList(
                skill("ok-1", "u1", "ok-1", "ok-1", "Approved Public", "OK", "coding", "java",
                        "1.0.0", "v-ok-1", 50L, "safe", "public", "approved", 2000L, null),
                skill("priv-1", "u1", "priv-1", "priv-1", "Private Skill", "Secret", "coding", "priv",
                        "1.0.0", "v-priv-1", 999L, "safe", "private", "approved", 9000L, null),
                skill("pend-1", "u1", "pend-1", "pend-1", "Pending Skill", "Pending", "coding", "pend",
                        "1.0.0", "v-pend-1", 888L, "safe", "public", "pending", 9000L, null),
                skill("rej-1", "u1", "rej-1", "rej-1", "Rejected Skill", "Rejected", "coding", "rej",
                        "1.0.0", "v-rej-1", 777L, "safe", "public", "rejected", 9000L, null),
                skill("null-status", "u1", "null-status", "null-status", "Null Status", "Null", "coding", "",
                        "1.0.0", "v-null", 666L, "safe", "public", null, 9000L, null),
                skill("del-1", "u1", "del-1", "del-1", "Deleted Skill", "Deleted", "coding", "del",
                        "1.0.0", "v-del-1", 555L, "safe", "public", "approved", 9000L, 1735000001000L),
                skill("nover-1", "u1", "nover-1", "nover-1", "No Version", "Empty", "coding", "",
                        null, null, 444L, "safe", "public", "approved", 9000L, null),
                skill("blankver-1", "u1", "blankver-1", "blankver-1", "Blank Version", "Empty", "coding", "",
                        null, "   ", 333L, "safe", "public", "approved", 9000L, null)
        );
        doReturn(mixed).when(service).list(any(Wrapper.class));
        when(usersMapper.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(user("u1", "alice", "user")));
        when(versionMapper.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(versionRow("v-ok-1", "1.0.0")));

        SkillsService.PopularSkillsResponse response = service.listPopularSkills(10);
        assertEquals(1, response.getItems().size());
        assertEquals("ok-1", response.getItems().get(0).getId());
        assertEquals("public", response.getItems().get(0).getVisibility());
        assertEquals("approved", response.getItems().get(0).getApprovalStatus());
        verifyNoInteractions(fileMapper);
    }

    @Test
    void slicesSharedTop50CacheAcrossDifferentLimitsAndExpiresAfterTtl() {
        List<Skills> sixtySkills = new ArrayList<>();
        for (int i = 1; i <= 60; i++) {
            String id = String.format("skill-%02d", i);
            sixtySkills.add(skill(id, "u1", id, id, "Skill " + i, "Summary " + i, "general", "tag",
                    "1.0.0", "ver-" + i, (long) (1000 - i), "safe", "public", "approved", 1000L + i, null));
        }
        doReturn(sixtySkills).when(service).list(any(Wrapper.class));
        when(usersMapper.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(user("u1", "alice", "user")));
        when(versionMapper.selectList(any(Wrapper.class))).thenReturn(Collections.<SkillVersion>emptyList());

        // First call loads Top-50 once; subsequent calls with different limits reuse the cached snapshot.
        SkillsService.PopularSkillsResponse top10 = service.listPopularSkills(10);
        assertEquals(10, top10.getItems().size());
        assertEquals("skill-01", top10.getItems().get(0).getId());
        assertEquals("skill-10", top10.getItems().get(9).getId());

        SkillsService.PopularSkillsResponse top3 = service.listPopularSkills(3);
        assertEquals(3, top3.getItems().size());
        assertEquals("skill-03", top3.getItems().get(2).getId());

        SkillsService.PopularSkillsResponse clamped50 = service.listPopularSkills(999);
        assertEquals(50, clamped50.getItems().size());
        assertEquals("skill-50", clamped50.getItems().get(49).getId());

        SkillsService.PopularSkillsResponse fallbackDefault = service.listPopularSkills(0);
        assertEquals(10, fallbackDefault.getItems().size());

        verify(service, times(1)).list(any(Wrapper.class));
        verify(usersMapper, times(1)).selectList(any(Wrapper.class));
        verify(versionMapper, times(1)).selectList(any(Wrapper.class));

        // Still fresh at 59s.
        clock.advanceMillis(59_000L);
        service.listPopularSkills(5);
        verify(service, times(1)).list(any(Wrapper.class));

        // Expired at 60s -> reloads from DB.
        clock.advanceMillis(1_000L);
        service.listPopularSkills(5);
        verify(service, times(2)).list(any(Wrapper.class));
    }

    @Test
    void invalidatesCacheOnSkillStateMutations() {
        Skills target = skill("skill-1", author.getId(), "my-skill", "my-skill", "My Skill", "Summary",
                "coding", "java", "1.0.0", "ver-1", 10L, "safe", "public", "approved", 1000L, null);
        SkillVersion v1 = versionRow("ver-1", "1.0.0");
        v1.setSkillId("skill-1");
        v1.setCreatedAt(1000L);
        v1.setSafetyLevel("safe");
        v1.setSafetyScore(100);
        v1.setScannerVersion(com.tpcoworkhub.security.SkillSecurityScanner.VERSION);
        v1.setScannedAt(1000L);
        v1.setSafetyReport("{\"scannerVersion\":\"" + com.tpcoworkhub.security.SkillSecurityScanner.VERSION
                + "\",\"level\":\"safe\",\"score\":100,\"scannedAt\":1000,\"fileCount\":1,\"counts\":{},\"findings\":[],\"truncated\":false}");
        SkillVersion v2 = versionRow("ver-2", "1.1.0");
        v2.setSkillId("skill-1");
        v2.setCreatedAt(2000L);
        v2.setSafetyLevel("safe");
        v2.setSafetyScore(100);
        v2.setScannerVersion(com.tpcoworkhub.security.SkillSecurityScanner.VERSION);
        v2.setScannedAt(2000L);
        v2.setSafetyReport(v1.getSafetyReport());

        doReturn(Collections.singletonList(target)).when(service).list(any(Wrapper.class));
        doReturn(target).when(service).getById("skill-1");
        doReturn(target).when(service).getOne(any(Wrapper.class), eq(false));
        doReturn(true).when(service).updateById(any(Skills.class));
        when(usersMapper.selectById(admin.getId())).thenReturn(user(admin.getId(), "admin", "admin"));
        when(usersMapper.selectById(author.getId())).thenReturn(user(author.getId(), "alice", "user"));
        when(usersMapper.selectOne(any(Wrapper.class))).thenReturn(user(author.getId(), "alice", "user"));
        when(usersMapper.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(user(author.getId(), "alice", "user")));
        when(versionMapper.selectById("ver-1")).thenReturn(v1);
        when(versionMapper.selectById("ver-2")).thenReturn(v2);
        when(versionMapper.selectList(any(Wrapper.class))).thenReturn(Arrays.asList(v2, v1));
        when(versionMapper.insert(any(SkillVersion.class))).thenAnswer(inv -> {
            ((SkillVersion) inv.getArgument(0)).setId("ver-3");
            return 1;
        });

        // Initial load populates cache (call #1).
        service.listPopularSkills(10);
        verify(service, times(1)).list(any(QueryWrapper.class));

        // 1. approveSkill invalidates cache (call #2).
        target.setApprovalStatus("pending");
        service.approveSkill(admin, "skill-1", false);
        service.listPopularSkills(10);
        verify(service, times(2)).list(any(QueryWrapper.class));

        // 2. updateSkill invalidates cache (call #3).
        service.updateSkill(target);
        service.listPopularSkills(10);
        verify(service, times(3)).list(any(QueryWrapper.class));

        // 3. setCurrentVersion invalidates cache (call #4).
        service.setCurrentVersion(admin, "ver-2");
        service.listPopularSkills(10);
        verify(service, times(4)).list(any(QueryWrapper.class));

        // 4. withdrawVersion invalidates cache (call #5).
        service.withdrawVersion(admin, "ver-2");
        service.listPopularSkills(10);
        verify(service, times(5)).list(any(QueryWrapper.class));

        // 5. publish invalidates cache (call #6).
        SkillsService.PublishRequest pub = new SkillsService.PublishRequest();
        pub.setSkillId("skill-1");
        pub.setSlug("my-skill");
        pub.setDisplayName("My Skill");
        pub.setVersion("1.2.0");
        pub.setVisibility("public");
        MultipartFile[] md = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: my-skill\ndescription: Updated skill\n---\n# Guide".getBytes(StandardCharsets.UTF_8))};
        service.publish(author, pub, md);
        service.listPopularSkills(10);
        verify(service, times(6)).list(any(QueryWrapper.class));

        // 6. softDelete invalidates cache (call #7).
        target.setDeletedAt(null);
        service.softDelete(author, "skill-1");
        service.listPopularSkills(10);
        verify(service, times(7)).list(any(QueryWrapper.class));
    }

    @Configuration
    @EnableWebMvc
    static class WebContractConfig {
        static SkillsServiceImpl sharedSkillsService;
        static UsersService sharedUsersService;
        static TokenService sharedTokenService;
        static UsersMapper sharedUsersMapper;
        static SkillVersionMapper sharedVersionMapper;
        static SkillVersionFileMapper sharedFileMapper;

        @Bean
        SkillsMapper skillsMapper() {
            return mock(SkillsMapper.class);
        }

        @Bean
        UsersMapper usersMapper() {
            return sharedUsersMapper;
        }

        @Bean
        SkillSecurityScanner skillSecurityScanner() {
            return new SkillSecurityScanner();
        }

        @Bean
        SkillsService skillsService() {
            return sharedSkillsService;
        }

        @Bean
        UsersService usersService() {
            return sharedUsersService;
        }

        @Bean
        TokenService tokenService() {
            return sharedTokenService;
        }

        @Bean
        SkillVersionMapper skillVersionMapper() {
            return sharedVersionMapper;
        }

        @Bean
        SkillVersionFileMapper skillVersionFileMapper() {
            return sharedFileMapper;
        }
    }

    @Test
    void endpointAllowsAnonymousAndNeverLeaksUnapprovedSkillsEvenWithAdminTokenAndRejectClearsCache() throws Exception {
        UsersService mockUsersService = mock(UsersService.class);
        TokenService mockTokenService = mock(TokenService.class);
        when(mockTokenService.verify("admin-token")).thenReturn(admin);
        when(mockTokenService.verify("user-token")).thenReturn(author);
        when(mockTokenService.verify("expired-token")).thenReturn(null);
        when(mockUsersService.getById(admin.getId())).thenReturn(user(admin.getId(), "admin", "admin"));
        when(mockUsersService.getById(author.getId())).thenReturn(user(author.getId(), "alice", "user"));

        Skills approvedA = skill("skill-1", author.getId(), "code-review", "code-review", "Code Review",
                "Automated review helper", "coding", "review, , git ", "1.0.0", "ver-1", 123L,
                "safe", "public", "approved", 1734900000000L, null);
        Skills approvedB = skill("skill-2", admin.getId(), "doc-writer", null, "Doc Writer",
                "Writes docs", "writing", "", "2.0.0", "ver-2", 45L,
                "warning", "public", "approved", 1734800000000L, null);
        Skills privateAdminSkill = skill("skill-priv", admin.getId(), "secret-tool", "secret-tool", "Secret Tool",
                "Private", "general", "secret", "1.0.0", "ver-priv", 9999L,
                "safe", "private", "approved", 1735000000000L, null);
        Skills pendingSkill = skill("skill-pend", author.getId(), "wip-tool", "wip-tool", "WIP Tool",
                "Pending", "general", "wip", "1.0.0", "ver-pend", 8888L,
                "safe", "public", "pending", 1735000000000L, null);

        doReturn(Arrays.asList(privateAdminSkill, pendingSkill, approvedA, approvedB))
                .when(service).list(any(Wrapper.class));
        doReturn(approvedA).when(service).getById("skill-1");
        doReturn(true).when(service).updateById(any(Skills.class));
        doReturn(true).when(service).update(any(Wrapper.class));
        when(usersMapper.selectList(any(Wrapper.class)))
                .thenReturn(Arrays.asList(user(author.getId(), "alice", "user"), user(admin.getId(), "admin", "admin")));
        when(versionMapper.selectList(any(Wrapper.class)))
                .thenReturn(Arrays.asList(versionRow("ver-1", "1.0.0"), versionRow("ver-2", "2.0.0")));

        WebContractConfig.sharedSkillsService = service;
        WebContractConfig.sharedUsersService = mockUsersService;
        WebContractConfig.sharedTokenService = mockTokenService;
        WebContractConfig.sharedUsersMapper = usersMapper;
        WebContractConfig.sharedVersionMapper = versionMapper;
        WebContractConfig.sharedFileMapper = fileMapper;

        AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.register(WebContractConfig.class, WebConfig.class, SkillsController.class,
                ConvexController.class, AuthInterceptor.class);
        context.refresh();
        try {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();

            // 1. Anonymous request succeeds (HTTP 200) and matches the full JSON contract.
            String rawJson = mvc.perform(get("/tpcoworkapi/skills/popular"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.message").value("success"))
                    .andExpect(jsonPath("$.data.items.length()").value(2))
                    .andExpect(jsonPath("$.data.items[0]._id").value("skill-1"))
                    .andExpect(jsonPath("$.data.items[0].id").value("skill-1"))
                    .andExpect(jsonPath("$.data.items[0].slug").value("code-review"))
                    .andExpect(jsonPath("$.data.items[0].skillName").value("code-review"))
                    .andExpect(jsonPath("$.data.items[0].displayName").value("Code Review"))
                    .andExpect(jsonPath("$.data.items[0].summary").value("Automated review helper"))
                    .andExpect(jsonPath("$.data.items[0].description").value("Automated review helper"))
                    .andExpect(jsonPath("$.data.items[0].categories[0]").value("coding"))
                    .andExpect(jsonPath("$.data.items[0].tags.length()").value(2))
                    .andExpect(jsonPath("$.data.items[0].tags[0]").value("review"))
                    .andExpect(jsonPath("$.data.items[0].tags[1]").value("git"))
                    .andExpect(jsonPath("$.data.items[0].version").value("1.0.0"))
                    .andExpect(jsonPath("$.data.items[0].latestVersionId").value("ver-1"))
                    .andExpect(jsonPath("$.data.items[0].downloadCount").value(123))
                    .andExpect(jsonPath("$.data.items[0].safetyLevel").value("safe"))
                    .andExpect(jsonPath("$.data.items[0].visibility").value("public"))
                    .andExpect(jsonPath("$.data.items[0].approvalStatus").value("approved"))
                    .andExpect(jsonPath("$.data.items[0].updatedAt").value(1734900000000L))
                    .andExpect(jsonPath("$.data.items[0].ownerHandle").value("alice"))
                    .andExpect(jsonPath("$.data.items[1].skillName").value("doc-writer"))
                    .andExpect(jsonPath("$.data.items[1].tags.length()").value(0))
                    .andReturn().getResponse().getContentAsString();

            // Verify exact top-level item keys (no accidental underscoreId leak).
            JsonNode firstItem = JSON.readTree(rawJson).path("data").path("items").get(0);
            Set<String> actualKeys = new HashSet<>();
            firstItem.fieldNames().forEachRemaining(actualKeys::add);
            Set<String> expectedKeys = new HashSet<>(Arrays.asList(
                    "_id", "id", "slug", "skillName", "displayName", "summary", "description",
                    "categories", "tags", "version", "latestVersionId", "downloadCount",
                    "safetyLevel", "visibility", "approvalStatus", "updatedAt", "ownerHandle"));
            assertEquals(expectedKeys, actualKeys);

            // 2. Expired token and admin token both succeed and NEVER include private/pending skills.
            mvc.perform(get("/tpcoworkapi/skills/popular")
                            .header("Authorization", "Bearer expired-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(2));

            mvc.perform(get("/tpcoworkapi/skills/popular")
                            .header("Authorization", "Bearer admin-token"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(2))
                    .andExpect(jsonPath("$.data.items[0].id").value("skill-1"))
                    .andExpect(jsonPath("$.data.items[1].id").value("skill-2"));

            // 3. Query parameter limit clamping & invalid fallback.
            mvc.perform(get("/tpcoworkapi/skills/popular").param("limit", "1"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0].id").value("skill-1"));

            mvc.perform(get("/tpcoworkapi/skills/popular").param("limit", "abc"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(2));

            mvc.perform(get("/tpcoworkapi/skills/popular").param("limit", "-5"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(2));

            mvc.perform(get("/tpcoworkapi/skills/popular").param("limit", "200"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(2));

            // All reads so far served from single cached DB fetch.
            verify(service, times(1)).list(any(QueryWrapper.class));
            verifyNoInteractions(fileMapper);

            // 4. Download ZIP increments download_count without evicting popular cache.
            SkillVersion dlVer = versionRow("ver-1", "1.0.0");
            dlVer.setSkillId("skill-1");
            when(versionMapper.selectById("ver-1")).thenReturn(dlVer);
            SkillVersionFile dummyMd = new SkillVersionFile();
            dummyMd.setPath("SKILL.md");
            dummyMd.setContent("# Demo");
            when(fileMapper.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(dummyMd));

            mvc.perform(get("/tpcoworkapi/convex/skill-version-download")
                            .param("versionId", "ver-1")
                            .param("name", "code-review"))
                    .andExpect(status().isOk());

            mvc.perform(get("/tpcoworkapi/skills/popular"))
                    .andExpect(status().isOk());
            verify(service, times(1)).list(any(QueryWrapper.class));

            // 5. Admin rejecting a skill via Convex mutation immediately evicts the popular cache.
            mvc.perform(post("/tpcoworkapi/convex/mutation")
                            .header("Authorization", "Bearer admin-token")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"path\":\"skills:reject\",\"args\":{\"skillId\":\"skill-1\",\"reason\":\"Needs fix\"}}"))
                    .andExpect(status().isOk());

            mvc.perform(get("/tpcoworkapi/skills/popular"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0].id").value("skill-2"));
            verify(service, times(2)).list(any(QueryWrapper.class));
        } finally {
            context.close();
        }
    }
}
