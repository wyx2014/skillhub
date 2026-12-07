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
import com.tpcoworkhub.security.ScanReport;
import com.tpcoworkhub.security.SkillSecurityScanner;
import com.tpcoworkhub.service.impl.SkillsServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SkillsVersionManagementTest {
    private SkillsServiceImpl service;
    private SkillVersionMapper versions;
    private SkillVersionFileMapper files;
    private UsersMapper usersMapper;
    private Users adminUserRow;
    private Skills skill;
    private SkillVersion v100, v110, v120;
    private final AuthUser author = new AuthUser("author-id", "author", "user");
    private final AuthUser admin = new AuthUser("admin-id", "admin", "admin");
    private final AuthUser stranger = new AuthUser("other-id", "other", "user");

    @BeforeEach
    void setUp() {
        service = spy(new SkillsServiceImpl());
        versions = mock(SkillVersionMapper.class);
        files = mock(SkillVersionFileMapper.class);
        usersMapper = mock(UsersMapper.class);
        ReflectionTestUtils.setField(service, "skillVersionMapper", versions);
        ReflectionTestUtils.setField(service, "skillVersionFileMapper", files);
        ReflectionTestUtils.setField(service, "usersMapper", usersMapper);
        ReflectionTestUtils.setField(service, "securityScanner", new SkillSecurityScanner());

        Users authorRow = new Users();
        authorRow.setId(author.getId()); authorRow.setUsername(author.getUsername()); authorRow.setRole("user");
        adminUserRow = new Users();
        adminUserRow.setId(admin.getId()); adminUserRow.setUsername(admin.getUsername()); adminUserRow.setRole("admin");
        Users strangerRow = new Users();
        strangerRow.setId(stranger.getId()); strangerRow.setUsername(stranger.getUsername()); strangerRow.setRole("user");
        when(usersMapper.selectById(author.getId())).thenReturn(authorRow);
        when(usersMapper.selectById(admin.getId())).thenReturn(adminUserRow);
        when(usersMapper.selectById(stranger.getId())).thenReturn(strangerRow);

        skill = new Skills();
        skill.setId("skill-id");
        skill.setOwnerUserId(author.getId());
        skill.setVisibility("public");
        skill.setApprovalStatus("approved");
        v100 = version("v100", "1.0.0", 1L);
        v110 = version("v110", "1.1.0", 2L);
        v120 = version("v120", "1.2.0", 3L);
        skill.setLatestVersionId("v120");
        skill.setVersion("1.2.0");

        when(versions.selectList(any(Wrapper.class))).thenReturn(Arrays.asList(v120, v110, v100));
        when(files.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(file("SKILL.md", "# Hi", "aa")));
        doReturn(skill).when(service).getOne(any(Wrapper.class), eq(false));
        doReturn(skill).when(service).getById("skill-id");
        doReturn(true).when(service).updateById(any(Skills.class));
    }

    private SkillVersion version(String id, String number, long createdAt) {
        SkillVersion v = new SkillVersion();
        v.setId(id);
        v.setSkillId("skill-id");
        v.setVersion(number);
        v.setCreatedAt(createdAt);
        when(versions.selectById(id)).thenReturn(v);
        return v;
    }

    private SkillVersionFile file(String path, String content, String sha) {
        SkillVersionFile f = new SkillVersionFile();
        f.setPath(path);
        f.setContent(content);
        f.setSha256(sha);
        f.setSize((long) content.length());
        return f;
    }

    @Test
    void withdrawingCurrentVersionFallsBackToHighestRemainingAndRequestsReview() {
        SkillsService.VersionChange change = service.withdrawVersion(author, "v120");
        verify(versions).updateById(argThat((SkillVersion v) -> "v120".equals(v.getId()) && v.getDeletedAt() != null));
        assertEquals("v110", change.getCurrentVersionId());
        assertEquals("1.1.0", skill.getVersion());
        assertEquals("pending", skill.getApprovalStatus());
        assertEquals("safe", skill.getSafetyLevel(), "fallback version is scanned and mirrored");
    }

    @Test
    void withdrawingOlderVersionKeepsCurrentAndApproval() {
        SkillsService.VersionChange change = service.withdrawVersion(author, "v100");
        assertEquals("v120", change.getCurrentVersionId());
        assertEquals("approved", skill.getApprovalStatus());
        verify(service, never()).updateById(any(Skills.class));
    }

    @Test
    void cannotWithdrawTheOnlyVersion() {
        when(versions.selectList(any(Wrapper.class))).thenReturn(Collections.singletonList(v120));
        assertThrows(IllegalArgumentException.class, () -> service.withdrawVersion(author, "v120"));
        verify(versions, never()).updateById(any(SkillVersion.class));
    }

    @Test
    void cannotManageWithdrawnVersions() {
        v110.setDeletedAt(9L);
        assertThrows(IllegalArgumentException.class, () -> service.withdrawVersion(author, "v110"));
        assertThrows(IllegalArgumentException.class, () -> service.setCurrentVersion(author, "v110"));
    }

    @Test
    void onlyOwnerOrAdminCanManageVersions() {
        assertThrows(SecurityException.class, () -> service.withdrawVersion(stranger, "v100"));
        assertThrows(SecurityException.class, () -> service.setCurrentVersion(stranger, "v100"));
        assertThrows(SecurityException.class, () -> service.setCurrentVersion(null, "v100"));
        assertThrows(SecurityException.class, () -> service.rescanVersion(stranger, "v100"));
        assertThrows(SecurityException.class, () -> service.rescanAll(author));
        verify(versions, never()).updateById(any(SkillVersion.class));
    }

    @Test
    void ownerRollbackRequiresReviewButAdminRollbackKeepsApproval() {
        service.setCurrentVersion(author, "v100");
        assertEquals("v100", skill.getLatestVersionId());
        assertEquals("1.0.0", skill.getVersion());
        assertEquals("pending", skill.getApprovalStatus());

        skill.setApprovalStatus("approved");
        service.setCurrentVersion(admin, "v110");
        assertEquals("v110", skill.getLatestVersionId());
        assertEquals("approved", skill.getApprovalStatus());
    }

    @Test
    void staleAdminTokenCannotBypassReviewOrManageOtherSkillsOnSwitchCurrent() {
        // Demote admin in DB while token still carries role="admin".
        adminUserRow.setRole("user");
        assertThrows(SecurityException.class, () -> service.setCurrentVersion(admin, "v110"));
        assertThrows(SecurityException.class, () -> service.withdrawVersion(admin, "v100"));

        // Even when the demoted admin owns the skill, switchCurrent must reset approvalStatus to pending.
        skill.setOwnerUserId(admin.getId());
        skill.setApprovalStatus("approved");
        service.setCurrentVersion(admin, "v110");
        assertEquals("v110", skill.getLatestVersionId());
        assertEquals("pending", skill.getApprovalStatus());
    }

    @Test
    void settingTheCurrentVersionAgainIsANoOp() {
        service.setCurrentVersion(author, "v120");
        assertEquals("approved", skill.getApprovalStatus());
        verify(service, never()).updateById(any(Skills.class));
    }

    @Test
    void diffReportsAddedRemovedAndModifiedFiles() {
        when(files.selectList(any(Wrapper.class))).thenReturn(
                Arrays.asList(file("SKILL.md", "old", "s1"), file("old.py", "x", "o1"), file("same.txt", "y", "k1")),
                Arrays.asList(file("SKILL.md", "newer", "s2"), file("new.py", "z", "n1"), file("same.txt", "y", "k1")));
        SkillsService.VersionDiff diff = service.diffVersions(author, "v100", "v120");
        assertEquals("1.0.0", diff.getFrom().getVersion());
        assertEquals("new.py", diff.getAdded().get(0).getPath());
        assertEquals("old.py", diff.getRemoved().get(0).getPath());
        assertEquals("SKILL.md", diff.getModified().get(0).getPath());
        assertEquals(Long.valueOf(5), diff.getModified().get(0).getToSize());
        assertEquals(Integer.valueOf(1), diff.getUnchangedCount());
    }

    @Test
    void scanReportScansLegacyVersionsLazilyAndReusesStoredResults() {
        ScanReport first = service.scanReport(author, "v120");
        assertEquals("safe", first.getLevel());
        verify(versions, times(1)).updateById(any(SkillVersion.class));
        // v120 is current, so its result is mirrored onto the skill row via a partial update.
        verify(service).updateById(argThat((Skills s) -> "skill-id".equals(s.getId()) && "safe".equals(s.getSafetyLevel())
                && s.getApprovalStatus() == null));

        ScanReport again = service.scanReport(author, "v120");
        assertEquals(first.getScannedAt(), again.getScannedAt());
        verify(versions, times(1)).updateById(any(SkillVersion.class));
    }

    @Test
    void outdatedScannerVersionTriggersRescan() {
        service.scanReport(author, "v120");
        v120.setScannerVersion("0");
        service.scanReport(author, "v120");
        verify(versions, times(2)).updateById(any(SkillVersion.class));
    }

    @Test
    void visitorsCannotReadReportsOfUnapprovedSkills() {
        skill.setApprovalStatus("pending");
        assertThrows(SecurityException.class, () -> service.scanReport(null, "v120"));
        assertDoesNotThrow(() -> service.scanReport(author, "v120"));
    }
}
