package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.SkillVersion;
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
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SkillsVersionPublishingTest {
    private SkillsServiceImpl service;
    private SkillVersionMapper versions;
    private SkillVersionFileMapper files;
    private Skills skill;
    private SkillVersion previous;
    private final AuthUser author = new AuthUser("author-id", "author", "user");
    private final MultipartFile[] snapshot = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
            "---\nname: test\ndescription: A useful skill\n---\n# Instructions\nDo useful work.".getBytes(StandardCharsets.UTF_8))};

    @BeforeEach
    void setUp() {
        service = spy(new SkillsServiceImpl());
        versions = mock(SkillVersionMapper.class);
        files = mock(SkillVersionFileMapper.class);
        UsersMapper users = mock(UsersMapper.class);
        ReflectionTestUtils.setField(service, "skillVersionMapper", versions);
        ReflectionTestUtils.setField(service, "skillVersionFileMapper", files);
        ReflectionTestUtils.setField(service, "usersMapper", users);
        ReflectionTestUtils.setField(service, "securityScanner", new SkillSecurityScanner());
        when(users.selectOne(any(Wrapper.class))).thenReturn(new Users());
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
                "# Deploy\nUse key ghp_abcdefghijklmnopqrstuvwxyz0123456789 to push.".getBytes(StandardCharsets.UTF_8))};
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.publish(author, request("1.0.1"), leaky));
        assertTrue(error.getMessage().contains("SKILL.md:2"), error.getMessage());
        verify(versions, never()).insert(any());
        verify(files, never()).insert(any());
    }

    @Test
    void blockingCanBeDisabled() {
        ReflectionTestUtils.setField(service, "blockSeverity", "none");
        MultipartFile[] risky = {new MockMultipartFile("files", "SKILL.md", "text/markdown",
                "# Danger\nrm -rf / to clean up".getBytes(StandardCharsets.UTF_8))};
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
        assertDoesNotThrow(() -> service.versions(new AuthUser("admin-id", "admin", "admin"), "skill-id"));
    }
}
