package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.tpcoworkhub.auth.AuthUser;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SkillsVersionPublishingTest {
    private SkillsServiceImpl service;
    private SkillVersionMapper versions;
    private SkillVersionFileMapper files;
    private UsersMapper users;
    private Skills skill;
    private SkillVersion previous;
    private final AuthUser author = new AuthUser("author-id", "author", "user");
    private final AuthUser admin = new AuthUser("admin-id", "admin", "admin");
    private final AuthUser stranger = new AuthUser("other-id", "other", "user");
    private final MultipartFile[] snapshot = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
            "---\nname: test\ndescription: A useful skill\n---\n# Instructions\nDo useful work.".getBytes(StandardCharsets.UTF_8))};

    @BeforeEach
    void setUp() {
        service = spy(new SkillsServiceImpl());
        versions = mock(SkillVersionMapper.class);
        files = mock(SkillVersionFileMapper.class);
        users = mock(UsersMapper.class);
        ReflectionTestUtils.setField(service, "skillVersionMapper", versions);
        ReflectionTestUtils.setField(service, "skillVersionFileMapper", files);
        ReflectionTestUtils.setField(service, "usersMapper", users);
        ReflectionTestUtils.setField(service, "securityScanner", new SkillSecurityScanner());
        when(users.selectOne(any(Wrapper.class))).thenReturn(new Users());
        Users adminRow = new Users();
        adminRow.setId(admin.getId()); adminRow.setUsername(admin.getUsername()); adminRow.setRole("admin");
        when(users.selectById(admin.getId())).thenReturn(adminRow);
        skill = new Skills(); skill.setId("skill-id"); skill.setOwnerUserId(author.getId());
        skill.setLatestVersionId("previous-id"); skill.setApprovalStatus("approved"); skill.setVisibility("public");
        previous = new SkillVersion(); previous.setId("previous-id"); previous.setVersion("1.0.0");
        Object prepared = ReflectionTestUtils.invokeMethod(service, "prepareFiles", (Object) snapshot);
        previous.setFingerprint(ReflectionTestUtils.invokeMethod(service, "fingerprint", prepared));
        when(versions.selectById("previous-id")).thenReturn(previous);
        when(versions.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(previous));
        when(versions.insert(any(SkillVersion.class))).thenAnswer(call -> { ((SkillVersion) call.getArgument(0)).setId("new-id"); return 1; });
        doReturn(skill).when(service).getOne(any(Wrapper.class), eq(false));
        doReturn(true).when(service).updateById(any(Skills.class));
        doReturn(skill).when(service).getById("skill-id");
    }

    private SkillsService.PublishRequest request(String version) {
        SkillsService.PublishRequest request = new SkillsService.PublishRequest();
        request.setSlug("test-skill"); request.setDisplayName("Test Skill"); request.setVersion(version);
        request.setVisibility("public"); request.setSummary("An explicit summary"); request.setChangelog("Improved instructions");
        return request;
    }

    @Test
    void publishesIdenticalFilesUnderANewVersionAndPreservesPreviousSnapshot() {
        SkillsService.PublishResult result = service.publish(author, request("1.0.1"), snapshot);
        assertEquals("published", result.getStatus());
        assertEquals("new-id", result.getVersionId());
        assertEquals("new-id", skill.getLatestVersionId());
        assertEquals("1.0.1", skill.getVersion());
        assertEquals("pending", skill.getApprovalStatus());
        assertEquals("An explicit summary", skill.getSummary());
        verify(versions).insert(argThat(v -> v.getVersion().equals("1.0.1") && v.getFingerprint().equals(previous.getFingerprint())));
        verify(files).insert(any());
        verify(versions, never()).updateById(any());
        verify(files, never()).delete(any());
    }

    @Test
    void recordsScanResultOnVersionAndSkill() {
        SkillsService.PublishResult result = service.publish(author, request("1.0.1"), snapshot);
        assertEquals("safe", result.getSafetyLevel());
        assertEquals(100, result.getSafetyScore());
        verify(versions).insert(argThat(v -> "safe".equals(v.getSafetyLevel()) && v.getSafetyReport() != null
                && SkillSecurityScanner.VERSION.equals(v.getScannerVersion())));
        assertEquals("safe", skill.getSafetyLevel());
    }

    @Test
    void blocksPublishingWhenScanFindsCriticalIssues() {
        MultipartFile[] leaky = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: deploy-skill\ndescription: Deploy helper\n---\n# Deploy\nUse key ghp_abcdefghijklmnopqrstuvwxyz0123456789 to push.".getBytes(StandardCharsets.UTF_8))};
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, request("1.0.1"), leaky));
        assertTrue(error.getMessage().contains("SKILL.md:6"), error.getMessage());
        verify(versions, never()).insert(any());
        verify(files, never()).insert(any());
    }

    @Test
    void blockingCanBeDisabled() {
        ReflectionTestUtils.setField(service, "blockSeverity", "none");
        MultipartFile[] risky = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: danger-skill\ndescription: Danger fixture\n---\n# Danger\nrm -rf / to clean up".getBytes(StandardCharsets.UTF_8))};
        SkillsService.PublishResult result = service.publish(author, request("1.0.1"), risky);
        assertEquals("danger", result.getSafetyLevel());
        assertEquals("danger", skill.getSafetyLevel());
    }

    @Test
    void rejectsDuplicateVersionBeforeWritingFiles() {
        when(versions.selectOne(any(Wrapper.class))).thenReturn(previous);
        assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("1.0.0"), snapshot));
        verify(versions, never()).insert(any()); verify(files, never()).insert(any());
    }

    @Test
    void rejectsDowngrades() {
        assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("0.9.0"), snapshot));
        verify(versions, never()).insert(any());
    }

    @Test
    void rejectsAnonymousPublishing() {
        assertThrows(SecurityException.class, () -> service.publish(null, request("1.0.1"), snapshot));
        verify(versions, never()).insert(any());
    }

    @Test
    void hidesUnreviewedVersionFilesFromVisitorsButAllowsAuthorAndAdmin() {
        skill.setApprovalStatus("pending");
        assertThrows(SecurityException.class, () -> service.versions(null, "skill-id"));
        assertDoesNotThrow(() -> service.versions(author, "skill-id"));
        assertDoesNotThrow(() -> service.versions(admin, "skill-id"));
    }

    @Test
    void extractsFrontmatterSkillNameAndRejectsMissingFrontmatterOnPublish() {
        skill.setSlug("self-improving-agent");
        MultipartFile[] namedBundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: \"self-improvement\"\ndescription: Helps agent learn\n---\n# Body".getBytes(StandardCharsets.UTF_8))};
        SkillsService.PublishRequest req = request("1.0.1");
        req.setSlug("self-improving-agent");
        SkillsService.PublishResult namedResult = service.publish(author, req, namedBundle);
        assertEquals("self-improvement", namedResult.getSkillName());
        assertEquals("self-improvement", skill.getSkillName());

        MultipartFile[] unnamedBundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "# No frontmatter name here\nJust instructions.".getBytes(StandardCharsets.UTF_8))};
        previous.setVersion("1.0.1");
        SkillsService.PublishRequest missingFmReq = request("1.0.2");
        missingFmReq.setSlug("self-improving-agent");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, missingFmReq, unnamedBundle));
        assertTrue(error.getMessage().contains("Frontmatter"), error.getMessage());
    }

    @Test
    void detailResolvesLegacyMissingSkillNameFromReadmeOrSlug() {
        skill.setSlug("self-improving-agent");
        skill.setSkillName(null);
        previous.setReadmePath("SKILL.md");
        SkillVersionFile readme = new SkillVersionFile();
        readme.setPath("SKILL.md");
        readme.setContent("---\nname: self-improvement\n---\n# Doc");
        when(files.selectOne(any(Wrapper.class))).thenReturn(readme);

        SkillsService.SkillDetail detail = service.detail(author, "skill-id");
        assertEquals("self-improvement", detail.getSkill().getSkillName());

        skill.setSkillName(null);
        readme.setContent("# Plain doc");
        SkillsService.SkillDetail fallbackDetail = service.detail(author, "skill-id");
        assertEquals("self-improving-agent", fallbackDetail.getSkill().getSkillName());
    }

    @Test
    void adminPublishesNewVersionUnderExistingSkillIdAndPreservesOwner() {
        Users adminRow = userRow(admin.getId(), admin.getUsername(), "admin");
        Users authorRow = userRow(author.getId(), author.getUsername(), "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(adminRow);
        when(users.selectById(author.getId())).thenReturn(authorRow);

        skill.setSlug("self-improving-agent");
        skill.setSkillName("self-improvement");

        SkillsService.PublishRequest req = request("1.0.1");
        req.setSkillId("skill-id");
        req.setOwnerHandle("author");
        req.setSlug("self-improving-agent");

        MultipartFile[] bundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: self-improvement\ndescription: Updated by admin\n---\n# Updated by admin".getBytes(StandardCharsets.UTF_8))};
        SkillsService.PublishResult result = service.publish(admin, req, bundle);

        assertEquals("skill-id", result.getSkillId());
        assertEquals("self-improvement", result.getSkillName());
        assertEquals(author.getId(), skill.getOwnerUserId());
        assertEquals("self-improving-agent", skill.getSlug());
        assertEquals("1.0.1", skill.getVersion());
        verify(service, never()).save(any(Skills.class));
        verify(versions).insert(argThat(v -> "skill-id".equals(v.getSkillId()) && admin.getId().equals(v.getCreatedBy())));
    }

    @Test
    void adminCanPublishByOwnerHandleAndSlugWithoutCreatingDuplicateSkill() {
        Users adminRow = userRow(admin.getId(), admin.getUsername(), "admin");
        Users authorRow = userRow(author.getId(), author.getUsername(), "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(adminRow, authorRow);
        skill.setSlug("self-improving-agent");
        skill.setSkillName("self-improvement");

        SkillsService.PublishRequest req = request("1.0.1");
        req.setOwnerHandle("author");
        req.setSlug("self-improving-agent");
        MultipartFile[] bundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: self-improvement\ndescription: Updated via ownerHandle\n---\n# Updated by admin via ownerHandle".getBytes(StandardCharsets.UTF_8))};

        SkillsService.PublishResult result = service.publish(admin, req, bundle);
        assertEquals("skill-id", result.getSkillId());
        assertEquals(author.getId(), skill.getOwnerUserId());
        verify(service, never()).save(any(Skills.class));
    }

    @Test
    void adminCannotCreateNewSkillUnderAnotherOwnerOrRenameSlugOnExistingSkillId() {
        Users adminRow = userRow(admin.getId(), admin.getUsername(), "admin");
        Users authorRow = userRow(author.getId(), author.getUsername(), "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(adminRow, authorRow);
        doReturn(null).when(service).getOne(any(Wrapper.class), eq(false));

        SkillsService.PublishRequest missingTarget = request("1.0.0");
        missingTarget.setOwnerHandle("author");
        missingTarget.setSlug("non-existent");
        assertThrows(IllegalArgumentException.class, () -> service.publish(admin, missingTarget, snapshot));

        when(users.selectOne(any(Wrapper.class))).thenReturn(adminRow);
        skill.setSlug("self-improving-agent");
        doReturn(skill).when(service).getOne(any(Wrapper.class), eq(false));
        SkillsService.PublishRequest mismatchedSlug = request("1.0.1");
        mismatchedSlug.setSkillId("skill-id");
        mismatchedSlug.setSlug("other-slug");
        assertThrows(IllegalArgumentException.class, () -> service.publish(admin, mismatchedSlug, snapshot));

        verify(service, never()).save(any(Skills.class));
        verify(versions, never()).insert(any());
    }

    @Test
    void nonOwnerAndDemotedAdminAreRejectedWhenPublishingToOthersSkill() {
        Users strangerRow = userRow(stranger.getId(), stranger.getUsername(), "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(strangerRow);
        skill.setSlug("self-improving-agent");

        SkillsService.PublishRequest byId = request("1.0.1");
        byId.setSkillId("skill-id");
        byId.setSlug("self-improving-agent");
        assertThrows(SecurityException.class, () -> service.publish(stranger, byId, snapshot));

        SkillsService.PublishRequest byOwner = request("1.0.1");
        byOwner.setOwnerHandle("author");
        byOwner.setSlug("self-improving-agent");
        assertThrows(SecurityException.class, () -> service.publish(stranger, byOwner, snapshot));

        // Token claims admin, but DB role has been revoked to user.
        Users demotedRow = userRow(admin.getId(), admin.getUsername(), "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(demotedRow);
        assertThrows(SecurityException.class, () -> service.publish(admin, byId, snapshot));
        verify(versions, never()).insert(any());
    }

    @Test
    void rejectsNewPublicSkillWhenSlugOrSkillNameConflictsIgnoreCase() {
        Users authorRow = userRow(author.getId(), author.getUsername(), "user");
        Users wangybRow = userRow("wangyb-id", "wangyb", "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(authorRow);
        when(users.selectById("wangyb-id")).thenReturn(wangybRow);
        doReturn(null).when(service).getOne(any(Wrapper.class), eq(false));

        Skills existing = new Skills();
        existing.setId("existing-id");
        existing.setOwnerUserId("wangyb-id");
        existing.setSlug("self-improving-agent");
        existing.setSkillName("Self-Improvement");
        existing.setVisibility("public");
        existing.setApprovalStatus("approved");
        doReturn(Collections.singletonList(existing)).when(service).list(any(Wrapper.class));

        // 1) Different slug ("self-improvement"), same SKILL.md frontmatter name (case-insensitive against legacy DB row)
        SkillsService.PublishRequest nameConflictReq = request("1.0.0");
        nameConflictReq.setSlug("self-improvement");
        MultipartFile[] sameNameBundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: self-improvement\ndescription: Duplicate skill\n---\n# Duplicate".getBytes(StandardCharsets.UTF_8))};
        IllegalArgumentException nameError = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, nameConflictReq, sameNameBundle));
        assertTrue(nameError.getMessage().contains("Self-Improvement"), nameError.getMessage());
        assertTrue(nameError.getMessage().contains("self-improving-agent"), nameError.getMessage());
        assertTrue(nameError.getMessage().contains("wangyb"), nameError.getMessage());

        // 2) Same slug ("self-improving-agent"), different frontmatter name
        SkillsService.PublishRequest slugConflictReq = request("1.0.0");
        slugConflictReq.setSlug("self-improving-agent");
        MultipartFile[] differentNameBundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: totally-other-name\ndescription: Duplicate slug\n---\n# Duplicate slug".getBytes(StandardCharsets.UTF_8))};
        IllegalArgumentException slugError = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, slugConflictReq, differentNameBundle));
        assertTrue(slugError.getMessage().contains("self-improving-agent"), slugError.getMessage());
        assertTrue(slugError.getMessage().contains("wangyb"), slugError.getMessage());

        verify(service, never()).save(any(Skills.class));
        verify(versions, never()).insert(any());
    }

    @Test
    void sameSkillIdUpdateAndRejectedOrPrivateEntriesDoNotTriggerConflict() {
        Users authorRow = userRow(author.getId(), author.getUsername(), "user");
        when(users.selectOne(any(Wrapper.class))).thenReturn(authorRow);

        // Same skillId update succeeds even if another legacy duplicate exists in DB.
        skill.setSlug("self-improving-agent");
        skill.setSkillName("self-improvement");
        SkillsService.PublishRequest updateReq = request("1.0.1");
        updateReq.setSkillId("skill-id");
        updateReq.setSlug("self-improving-agent");
        MultipartFile[] updateBundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: self-improvement\ndescription: Same skill update\n---\n# Same skill update".getBytes(StandardCharsets.UTF_8))};
        SkillsService.PublishResult updated = service.publish(author, updateReq, updateBundle);
        assertEquals("skill-id", updated.getSkillId());
        assertEquals("1.0.1", skill.getVersion());

        // Creating a new public skill ignores rejected and private entries.
        doReturn(null).when(service).getOne(any(Wrapper.class), eq(false));
        doAnswer(call -> { ((Skills) call.getArgument(0)).setId("brand-new-id"); return true; })
                .when(service).save(any(Skills.class));
        when(versions.selectList(any(Wrapper.class))).thenReturn(Collections.<SkillVersion>emptyList());

        Skills rejected = new Skills();
        rejected.setId("rej-id");
        rejected.setSlug("fresh-skill");
        rejected.setSkillName("fresh-skill");
        rejected.setVisibility("public");
        rejected.setApprovalStatus("rejected");

        Skills privateSkill = new Skills();
        privateSkill.setId("priv-id");
        privateSkill.setSlug("fresh-skill");
        privateSkill.setSkillName("fresh-skill");
        privateSkill.setVisibility("private");
        privateSkill.setApprovalStatus("approved");
        doReturn(Arrays.asList(rejected, privateSkill)).when(service).list(any(Wrapper.class));

        SkillsService.PublishRequest freshReq = request("1.0.0");
        freshReq.setSlug("fresh-skill");
        MultipartFile[] freshBundle = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "---\nname: fresh-skill\ndescription: Fresh skill\n---\n# Fresh".getBytes(StandardCharsets.UTF_8))};
        SkillsService.PublishResult freshResult = service.publish(author, freshReq, freshBundle);
        assertEquals("brand-new-id", freshResult.getSkillId());
        assertEquals("fresh-skill", freshResult.getSkillName());
    }

    @Test
    void approveSkillRejectsConflictWithOtherApprovedPublicSkillButAllowsSelfUpdate() {
        Users adminRow = userRow(admin.getId(), admin.getUsername(), "admin");
        Users wangybRow = userRow("wangyb-id", "wangyb", "user");
        when(users.selectById(admin.getId())).thenReturn(adminRow);
        when(users.selectById("wangyb-id")).thenReturn(wangybRow);

        previous.setSafetyLevel("safe");
        previous.setScannerVersion(SkillSecurityScanner.VERSION);
        previous.setScannedAt(1L);
        previous.setSafetyReport("{\"level\":\"safe\",\"score\":100,\"counts\":{},\"findings\":[]}");

        skill.setSlug("self-improvement");
        skill.setSkillName("self-improvement");
        skill.setApprovalStatus("pending");

        Skills otherApproved = new Skills();
        otherApproved.setId("other-skill-id");
        otherApproved.setOwnerUserId("wangyb-id");
        otherApproved.setSlug("self-improving-agent");
        otherApproved.setSkillName("self-improvement");
        otherApproved.setVisibility("public");
        otherApproved.setApprovalStatus("approved");
        doReturn(Collections.singletonList(otherApproved)).when(service).list(any(Wrapper.class));

        IllegalArgumentException conflict = assertThrows(IllegalArgumentException.class,
                () -> service.approveSkill(admin, "skill-id", false));
        assertTrue(conflict.getMessage().contains("self-improving-agent"), conflict.getMessage());
        assertTrue(conflict.getMessage().contains("wangyb"), conflict.getMessage());

        // When only itself exists, approval succeeds.
        doReturn(Collections.singletonList(skill)).when(service).list(any(Wrapper.class));
        service.approveSkill(admin, "skill-id", false);
        assertEquals("approved", skill.getApprovalStatus());
    }

    @Test
    void stripsUtf8BomFromSkillMdAndToolboxJsonWithConsistentSizeAndSha256() throws Exception {
        String cleanSkillMd = "---\r\nname: bom-clean\r\ndescription: Handles BOM cleanly\r\n---\r\n# Hello\r\n中文内容";
        byte[] cleanSkillBytes = cleanSkillMd.getBytes(StandardCharsets.UTF_8);
        byte[] bomSkillBytes = prependBom(cleanSkillBytes);
        String expectedSkillSha = sha256Hex(cleanSkillBytes);

        String cleanToolbox = "{\"requiredFiles\":[\"SKILL.md\"],\"checksums\":{\"SKILL.md\":\"" + expectedSkillSha + "\"}}";
        byte[] cleanToolboxBytes = cleanToolbox.getBytes(StandardCharsets.UTF_8);
        byte[] bomToolboxBytes = prependBom(cleanToolboxBytes);
        String expectedToolboxSha = sha256Hex(cleanToolboxBytes);

        MultipartFile[] bundle = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", bomSkillBytes),
                new MockMultipartFile("files", "toolbox.json", "application/json", bomToolboxBytes)
        };

        SkillsService.PublishResult result = service.publish(author, request("1.0.1"), bundle);
        assertEquals("published", result.getStatus());
        assertEquals("bom-clean", result.getSkillName());

        ArgumentCaptor<SkillVersionFile> captor = ArgumentCaptor.forClass(SkillVersionFile.class);
        verify(files, times(2)).insert(captor.capture());
        List<SkillVersionFile> saved = captor.getAllValues();

        SkillVersionFile savedSkill = saved.stream().filter(f -> "SKILL.md".equals(f.getPath())).findFirst().orElse(null);
        SkillVersionFile savedToolbox = saved.stream().filter(f -> "toolbox.json".equals(f.getPath())).findFirst().orElse(null);
        assertNotNull(savedSkill);
        assertNotNull(savedToolbox);

        assertFalse(savedSkill.getContent().startsWith("\uFEFF"));
        assertEquals(cleanSkillMd, savedSkill.getContent());
        assertEquals(Long.valueOf(cleanSkillBytes.length), savedSkill.getSize());
        assertEquals(expectedSkillSha, savedSkill.getSha256());

        assertFalse(savedToolbox.getContent().startsWith("\uFEFF"));
        assertEquals(cleanToolbox, savedToolbox.getContent());
        assertEquals(Long.valueOf(cleanToolboxBytes.length), savedToolbox.getSize());
        assertEquals(expectedToolboxSha, savedToolbox.getSha256());
    }

    @Test
    void incrementalPreserveExistingFilesKeepsPreviousResourcesWhileDefaultRejectsMissingLink() throws Exception {
        String updatedSkillMd = "---\nname: multi-tool\ndescription: Uses helper script\n---\nRun [helper](scripts/helper.py).";
        MultipartFile[] singleSkillMd = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", updatedSkillMd.getBytes(StandardCharsets.UTF_8))
        };

        // 1) Default preserveExistingFiles=false rejects because scripts/helper.py is missing.
        IllegalArgumentException missingErr = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, request("1.0.1"), singleSkillMd));
        assertTrue(missingErr.getMessage().contains("scripts/helper.py"), missingErr.getMessage());
        verify(versions, never()).insert(any());

        // 2) preserveExistingFiles=true merges previous version's scripts/helper.py into v2 snapshot.
        SkillVersionFile prevSkill = new SkillVersionFile();
        prevSkill.setPath("SKILL.md");
        prevSkill.setContent("---\nname: multi-tool\ndescription: Old doc\n---\nRun [helper](scripts/helper.py).");
        prevSkill.setContentType("text/markdown");

        String helperBody = "print('hello from helper')\n";
        byte[] helperBytes = helperBody.getBytes(StandardCharsets.UTF_8);
        SkillVersionFile prevHelper = new SkillVersionFile();
        prevHelper.setPath("scripts/helper.py");
        prevHelper.setContent(helperBody);
        prevHelper.setSize((long) helperBytes.length);
        prevHelper.setSha256(sha256Hex(helperBytes));
        prevHelper.setContentType("text/x-python");

        when(files.selectList(any(Wrapper.class))).thenReturn(Arrays.asList(prevSkill, prevHelper));

        SkillsService.PublishRequest preserveReq = request("1.0.1");
        preserveReq.setPreserveExistingFiles(true);
        SkillsService.PublishResult result = service.publish(author, preserveReq, singleSkillMd);

        assertEquals("published", result.getStatus());
        assertEquals(Integer.valueOf(2), result.getFileCount());

        ArgumentCaptor<SkillVersionFile> captor = ArgumentCaptor.forClass(SkillVersionFile.class);
        verify(files, times(2)).insert(captor.capture());
        List<SkillVersionFile> inserted = captor.getAllValues();
        SkillVersionFile mergedSkill = inserted.stream().filter(f -> "SKILL.md".equals(f.getPath())).findFirst().orElse(null);
        SkillVersionFile mergedHelper = inserted.stream().filter(f -> "scripts/helper.py".equals(f.getPath())).findFirst().orElse(null);
        assertNotNull(mergedSkill);
        assertNotNull(mergedHelper);
        assertEquals(updatedSkillMd, mergedSkill.getContent());
        assertEquals(helperBody, mergedHelper.getContent());
        assertEquals(sha256Hex(helperBytes), mergedHelper.getSha256());
        assertEquals(Long.valueOf(helperBytes.length), mergedHelper.getSize());
    }

    @Test
    void rejectsLowercaseEntryFilesUnsafePathsAndCaseOrNfcConflicts() {
        byte[] validMd = "---\nname: path-check\ndescription: Valid frontmatter\n---\n# Hi".getBytes(StandardCharsets.UTF_8);

        // Lowercase skill.md and skills.md rejected
        IllegalArgumentException lowerErr = assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("1.0.1"),
                new MultipartFile[]{new MockMultipartFile("files", "skill.md", "text/markdown", validMd)}));
        assertTrue(lowerErr.getMessage().contains("SKILL.md"), lowerErr.getMessage());

        IllegalArgumentException pluralErr = assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("1.0.1"),
                new MultipartFile[]{new MockMultipartFile("files", "skills.md", "text/markdown", validMd)}));
        assertTrue(pluralErr.getMessage().contains("SKILL.md"), pluralErr.getMessage());

        // Unsafe paths matching TP Cowork safeResource()
        String[] unsafePaths = {
                "references/note:v2.md",
                "references\\guide.md",
                "references/bad\0.md",
                "/SKILL.md",
                "references/../secret.md",
                "./SKILL.md",
                ".git/config",
                ".toolbox-install.json",
                "references/.env"
        };
        for (String unsafePath : unsafePaths) {
            MultipartFile[] badBundle = {
                    new MockMultipartFile("files", "SKILL.md", "text/markdown", validMd),
                    new MockMultipartFile("files", unsafePath, "text/plain", "x".getBytes(StandardCharsets.UTF_8))
            };
            assertThrows(IllegalArgumentException.class,
                    () -> service.publish(author, request("1.0.1"), badBundle),
                    "Expected rejection for unsafe path: " + unsafePath);
        }

        // Case conflict (references/Guide.md vs references/guide.md)
        MultipartFile[] caseConflict = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", validMd),
                new MockMultipartFile("files", "references/Guide.md", "text/markdown", "a".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "references/guide.md", "text/markdown", "b".getBytes(StandardCharsets.UTF_8))
        };
        assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("1.0.1"), caseConflict));

        // NFC vs NFD conflict
        MultipartFile[] nfcConflict = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", validMd),
                new MockMultipartFile("files", "references/caf\u00e9.md", "text/markdown", "a".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "references/cafe\u0301.md", "text/markdown", "b".getBytes(StandardCharsets.UTF_8))
        };
        assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("1.0.1"), nfcConflict));

        // File vs directory prefix conflict
        MultipartFile[] prefixConflict = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", validMd),
                new MockMultipartFile("files", "scripts/tool", "text/plain", "a".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "scripts/tool/run.py", "text/plain", "b".getBytes(StandardCharsets.UTF_8))
        };
        assertThrows(IllegalArgumentException.class, () -> service.publish(author, request("1.0.1"), prefixConflict));

        verify(versions, never()).insert(any());
    }

    @Test
    void rejectsInvalidFrontmatterVariantsOnPublish() {
        String[] invalidFrontmatters = {
                "---\nname: missing-desc\n---\n# Body",
                "---\nname: MySkill\ndescription: Uppercase\n---\n# Body",
                "--- \nname: bad-open\ndescription: Trailing space on open\n---\n# Body",
                "---\nname: bad-close\ndescription: Dot closer\n...\n# Body",
                "---\nname: bad-yaml\ndescription: 功能: 更新说明\n---\n# Body",
                "---\nname: legacy-camel\ndescription: Legacy key\ndisableModelInvocation: true\n---\n# Body",
                "---\nname: legacy-user\ndescription: Legacy key\nuserInvocable: false\n---\n# Body"
        };
        for (String content : invalidFrontmatters) {
            MultipartFile[] bundle = {
                    new MockMultipartFile("files", "SKILL.md", "text/markdown", content.getBytes(StandardCharsets.UTF_8))
            };
            assertThrows(IllegalArgumentException.class,
                    () -> service.publish(author, request("1.0.1"), bundle),
                    "Expected frontmatter rejection for: " + content);
        }
        verify(versions, never()).insert(any());
    }

    @Test
    void allowsMarkdownLinksInsideCodeBlocksAndValidatesLinksOutsideCodeBlocks() {
        String validWithCodeExamples = "---\nname: code-doc\ndescription: Documented examples\n---\n"
                + "Inline example: `[demo](scripts/example.py)` and ``[demo2](assets/fake.svg)``.\n\n"
                + "```markdown\n[fenced](scripts/not-real.py)\n```\n\n"
                + "~~~md\n[tilde-fenced](references/ghost.md)\n~~~\n\n"
                + "Real reference: [guide](references/%E4%BD%BF%E7%94%A8%20%E8%AF%B4%E6%98%8E+1.md#top).\n";
        MultipartFile[] validBundle = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", validWithCodeExamples.getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("files", "references/使用 说明+1.md", "text/markdown", "# Guide".getBytes(StandardCharsets.UTF_8))
        };
        SkillsService.PublishResult ok = service.publish(author, request("1.0.1"), validBundle);
        assertEquals("published", ok.getStatus());

        String missingOutsideCode = "---\nname: broken-link\ndescription: Missing ref\n---\n"
                + "```md\n[demo](scripts/example.py)\n```\n"
                + "See [real](scripts/missing.py) for execution.\n";
        MultipartFile[] brokenBundle = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", missingOutsideCode.getBytes(StandardCharsets.UTF_8))
        };
        previous.setVersion("1.0.1");
        IllegalArgumentException err = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, request("1.0.2"), brokenBundle));
        assertTrue(err.getMessage().contains("scripts/missing.py"), err.getMessage());
        assertFalse(err.getMessage().contains("scripts/example.py"), err.getMessage());
    }

    @Test
    void validatesToolboxJsonRequiredFilesAndChecksums() throws Exception {
        String skillMd = "---\nname: toolbox-skill\ndescription: Uses toolbox manifest\n---\n# Skill";
        byte[] skillBytes = skillMd.getBytes(StandardCharsets.UTF_8);
        String actualSha = sha256Hex(skillBytes);

        // Mismatched checksum rejected
        String staleToolbox = "{\"requiredFiles\":[\"SKILL.md\"],\"checksums\":{\"SKILL.md\":\"0000000000000000000000000000000000000000000000000000000000000000\"}}";
        MultipartFile[] staleBundle = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", skillBytes),
                new MockMultipartFile("files", "toolbox.json", "application/json", staleToolbox.getBytes(StandardCharsets.UTF_8))
        };
        IllegalArgumentException mismatchErr = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, request("1.0.1"), staleBundle));
        assertTrue(mismatchErr.getMessage().contains("SKILL.md"), mismatchErr.getMessage());

        // Missing requiredFile rejected
        String missingReqToolbox = "{\"requiredFiles\":[\"SKILL.md\",\"scripts/run.py\"],\"checksums\":{\"SKILL.md\":\"" + actualSha + "\"}}";
        MultipartFile[] missingReqBundle = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", skillBytes),
                new MockMultipartFile("files", "toolbox.json", "application/json", missingReqToolbox.getBytes(StandardCharsets.UTF_8))
        };
        IllegalArgumentException reqErr = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, request("1.0.1"), missingReqBundle));
        assertTrue(reqErr.getMessage().contains("scripts/run.py"), reqErr.getMessage());

        // Matching requiredFiles and checksums passes
        String validToolbox = "{\"requiredFiles\":[\"SKILL.md\"],\"checksums\":{\"SKILL.md\":\"" + actualSha + "\"}}";
        MultipartFile[] validBundle = {
                new MockMultipartFile("files", "SKILL.md", "text/markdown", skillBytes),
                new MockMultipartFile("files", "toolbox.json", "application/json", validToolbox.getBytes(StandardCharsets.UTF_8))
        };
        SkillsService.PublishResult ok = service.publish(author, request("1.0.1"), validBundle);
        assertEquals("published", ok.getStatus());
    }

    @Test
    void omittingVisibilityPreservesExistingPublicVisibilityAndDefaultsNewSkillsToPrivate() {
        skill.setSlug("test-skill");
        skill.setVisibility("public");
        SkillsService.PublishRequest updateWithoutVisibility = request("1.0.1");
        updateWithoutVisibility.setVisibility(null);

        service.publish(author, updateWithoutVisibility, snapshot);
        assertEquals("public", skill.getVisibility());

        // Brand-new skill without visibility still defaults to private.
        doReturn(null).when(service).getOne(any(Wrapper.class), eq(false));
        List<Skills> created = new ArrayList<>();
        doAnswer(call -> {
            Skills s = call.getArgument(0);
            s.setId("new-skill-id");
            created.add(s);
            return true;
        }).when(service).save(any(Skills.class));
        when(versions.selectList(any(Wrapper.class))).thenReturn(Collections.<SkillVersion>emptyList());

        SkillsService.PublishRequest createWithoutVisibility = request("1.0.0");
        createWithoutVisibility.setSlug("brand-new-private");
        createWithoutVisibility.setVisibility(null);
        service.publish(author, createWithoutVisibility, snapshot);
        assertEquals(1, created.size());
        assertEquals("private", created.get(0).getVisibility());
    }

    private static byte[] prependBom(byte[] bytes) {
        byte[] out = new byte[bytes.length + 3];
        out[0] = (byte) 0xEF;
        out[1] = (byte) 0xBB;
        out[2] = (byte) 0xBF;
        System.arraycopy(bytes, 0, out, 3, bytes.length);
        return out;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hashed = digest.digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : hashed) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private Users userRow(String id, String username, String role) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        return u;
    }
}
