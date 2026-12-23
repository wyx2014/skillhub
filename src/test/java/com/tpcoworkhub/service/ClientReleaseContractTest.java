package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientReleaseAdminController;
import com.tpcoworkhub.controller.ClientReleaseController;
import com.tpcoworkhub.dto.ClientReleaseDto.ClientReleaseCheckResponse;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleasePublishRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseUpdateRequest;
import com.tpcoworkhub.entity.Users;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ClientReleaseContractTest {

    @TempDir
    Path tempDir;

    private ObjectMapper json;
    private MutableClock clock;
    private InMemoryClientReleaseRepository repo;
    private ClientReleaseStorageService storage;
    private ClientReleaseService service;
    private TokenService tokens;
    private UsersService usersService;
    private MockMvc mvc;

    private Users admin;
    private Users alice;
    private Users bob;

    @BeforeEach
    void setUp() {
        json = new ObjectMapper();
        clock = new MutableClock(1_765_900_000_000L);
        repo = new InMemoryClientReleaseRepository();
        // Small chunk size (16 bytes) and max file size (256 bytes) to exercise multi-chunk logic cleanly in tests.
        storage = new ClientReleaseStorageService(tempDir, 256L, 16L, 24L * 60L * 60L * 1000L, clock);
        service = new ClientReleaseService(repo, storage, 5, clock);

        tokens = new TokenService();
        ReflectionTestUtils.setField(tokens, "secret", "release-test-secret");
        ReflectionTestUtils.setField(tokens, "ttlMs", 600_000L);
        ReflectionTestUtils.setField(tokens, "refreshTtlMs", 1_200_000L);

        admin = makeUser("u-admin", "admin", "admin", "系统管理员", "平台研发部");
        alice = makeUser("u-alice", "alice", "user", "张爱丽", "投研一部");
        bob = makeUser("u-bob", "bob", "user", "李博", "风控合规部");
        repo.addUser(new ClientReleaseRepository.UserRow("u-admin", "admin", "系统管理员", "平台研发部", "admin"));
        repo.addUser(new ClientReleaseRepository.UserRow("u-alice", "alice", "张爱丽", "投研一部", "user"));
        repo.addUser(new ClientReleaseRepository.UserRow("u-bob", "bob", "李博", "风控合规部", "user"));

        usersService = mock(UsersService.class);
        when(usersService.getById("u-admin")).thenReturn(admin);
        when(usersService.getById("u-alice")).thenReturn(alice);
        when(usersService.getById("u-bob")).thenReturn(bob);

        AuthInterceptor auth = new AuthInterceptor();
        ReflectionTestUtils.setField(auth, "tokenService", tokens);

        mvc = MockMvcBuilders.standaloneSetup(
                        new ClientReleaseAdminController(usersService, service),
                        new ClientReleaseController(usersService, service))
                .addInterceptors(auth)
                .build();
    }

    @Test
    void chunkedUploadAssemblesFileComputesSha256AndDeletesTempChunks() throws Exception {
        byte[] payload = "TP-Cowork-Windows-Installer-Binary-Payload-0123456789".getBytes(StandardCharsets.UTF_8);
        String expectedSha = sha256Hex(payload);
        String adminAuth = bearer(admin);

        MvcResult initRes = mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"windows\",\"arch\":\"x64\",\"fileName\":\"TP Cowork Setup 0.1.0-rc.84.exe\",\"fileSize\":" + payload.length + "}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.chunkSize").value(16))
                .andExpect(jsonPath("$.data.totalChunks").value(4))
                .andReturn();

        JsonNode initData = json.readTree(initRes.getResponse().getContentAsString()).path("data");
        String uploadId = initData.path("uploadId").asText();
        int totalChunks = initData.path("totalChunks").asInt();

        // Upload chunks out-of-order and overwrite chunk 1 to verify idempotent chunk retry.
        for (int idx : new int[]{0, 2, 1, 1, 3}) {
            int start = idx * 16;
            int end = Math.min(payload.length, start + 16);
            byte[] slice = Arrays.copyOfRange(payload, start, end);
            mvc.perform(put("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/chunks/" + idx)
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_OCTET_STREAM)
                            .content(slice))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.data.size").value(slice.length));
        }

        MvcResult completeRes = mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/complete")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":\"0.1.0-rc.84\",\"releaseNotes\":\"修复内网代理问题\",\"totalChunks\":" + totalChunks + "}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.version").value("0.1.0-rc.84"))
                .andExpect(jsonPath("$.data.status").value("draft"))
                .andExpect(jsonPath("$.data.fileSize").value(payload.length))
                .andExpect(jsonPath("$.data.sha256").value(expectedSha))
                .andExpect(jsonPath("$.data.fileName").value("TP_Cowork_Setup_0.1.0-rc.84.exe"))
                .andReturn();

        String releaseId = json.readTree(completeRes.getResponse().getContentAsString()).path("data").path("id").asText();
        ClientReleaseRepository.ReleaseRow saved = repo.findById(releaseId);
        assertNotNull(saved);
        assertArrayEquals(payload, Files.readAllBytes(storage.resolveSafePath(saved.getStoragePath())));
        assertFalse(Files.exists(tempDir.resolve(".uploads").resolve(uploadId)), "Temp upload dir must be deleted after complete");
    }

    @Test
    void rejectsIllegalExtensionsPathTraversalOversizedChunksAndStaleUploads() throws Exception {
        String adminAuth = bearer(admin);

        // Wrong extension for windows (.deb instead of .exe)
        mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"windows\",\"arch\":\"x64\",\"fileName\":\"bad.deb\",\"fileSize\":20}"))
                .andExpect(status().isBadRequest());

        // Wrong extension for linux (.exe instead of .deb)
        mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"linux\",\"arch\":\"arm64\",\"fileName\":\"bad.exe\",\"fileSize\":20}"))
                .andExpect(status().isBadRequest());

        // Directory traversal in filename
        for (String evil : new String[]{"../evil.exe", "sub/evil.exe", "sub\\evil.exe", "..\\evil.exe", ".hidden.exe"}) {
            mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"platform\":\"windows\",\"arch\":\"x64\",\"fileName\":" + json.writeValueAsString(evil) + ",\"fileSize\":20}"))
                    .andExpect(status().isBadRequest());
        }

        // Direct storage path traversal check
        assertThrows(ClientReleaseStorageService.StorageException.class, () -> storage.resolveSafePath("../etc/passwd"));
        assertThrows(ClientReleaseStorageService.StorageException.class, () -> storage.resolveSafePath("windows/../../secret.exe"));
        assertThrows(ClientReleaseStorageService.StorageException.class, () -> storage.resolveSafePath(".uploads/abc/chunk-000000"));

        // Oversized total file (> 256 bytes in test storage)
        mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"windows\",\"arch\":\"x64\",\"fileName\":\"huge.exe\",\"fileSize\":512}"))
                .andExpect(status().isPayloadTooLarge());

        // Oversized single chunk (> 16 bytes)
        MvcResult init = mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":\"linux\",\"arch\":\"x64\",\"fileName\":\"cowork_0.1.0_amd64.deb\",\"fileSize\":32}"))
                .andExpect(status().isOk())
                .andReturn();
        String uploadId = json.readTree(init.getResponse().getContentAsString()).path("data").path("uploadId").asText();

        mvc.perform(put("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/chunks/0")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(new byte[20]))
                .andExpect(status().isPayloadTooLarge());

        // Advance clock by > 24h and verify lazy cleanup removes stale upload directory.
        clock.advanceMillis(24L * 60L * 60L * 1000L + 5000L);
        assertEquals(1, storage.cleanupStaleUploads());
        assertFalse(Files.exists(tempDir.resolve(".uploads").resolve(uploadId)));
    }

    @Test
    void enforcesGrayRolloutHighestSemverResolutionWithdrawAndDynamicGrayEditing() throws Exception {
        String adminAuth = bearer(admin);
        String aliceAuth = bearer(alice);
        String bobAuth = bearer(bob);

        String rc84 = uploadDraft("windows", "x64", "cowork-0.1.0-rc.84.exe", "0.1.0-rc.84", "rc84 notes", "pkg-rc84");
        String rc100 = uploadDraft("windows", "x64", "cowork-0.1.0-rc.100.exe", "0.1.0-rc.100", "rc100 notes", "pkg-rc100");
        String stable = uploadDraft("windows", "x64", "cowork-0.1.0.exe", "0.1.0", "stable notes", "pkg-stable");

        // Gray publish rc.100 for alice only; requires at least 1 gray user.
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc100 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[]}"))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc100 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("gray"))
                .andExpect(jsonPath("$.data.grayUserCount").value(1));

        // Publish rc.84 to all users.
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc84 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("published"));

        // Alice (in gray list) sees rc.100 (higher than published rc.84) with isGray=true and forceUpdate=false.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.83"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(1))
                .andExpect(jsonPath("$.data.release.id").value(rc100))
                .andExpect(jsonPath("$.data.release.version").value("0.1.0-rc.100"))
                .andExpect(jsonPath("$.data.release.isGray").value(true))
                .andExpect(jsonPath("$.data.release.gray").doesNotExist());

        // Alice on 0.1.0-rc.99 still upgrades to 0.1.0-rc.100 (numeric comparison, not lexicographic!).
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(0))
                .andExpect(jsonPath("$.data.release.version").value("0.1.0-rc.100"));

        // Bob (not in gray list) sees published rc.84 with isGray=false.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.83"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(1))
                .andExpect(jsonPath("$.data.release.id").value(rc84))
                .andExpect(jsonPath("$.data.release.isGray").value(false));

        // Bob on rc.84 has no update.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.84"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(false))
                .andExpect(jsonPath("$.data.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(0))
                .andExpect(jsonPath("$.data.release").value(Matchers.nullValue()));

        // Dynamically add Bob to rc.100 gray users via PUT while status is gray.
        mvc.perform(put("/tpcoworkapi/admin/client-releases/" + rc100)
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"grayUserIds\":[\"u-alice\",\"u-bob\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.grayUserCount").value(2));

        // Now Bob sees rc.100!
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.84"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(rc100));

        // Publish stable 0.1.0 to all: 0.1.0 > 0.1.0-rc.100, so even gray user Alice gets stable 0.1.0 (isGray=false),
        // and previous published rc.84 becomes archived!
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + stable + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("published"));

        assertEquals("archived", repo.findById(rc84).getStatus());

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(stable))
                .andExpect(jsonPath("$.data.release.version").value("0.1.0"))
                .andExpect(jsonPath("$.data.release.isGray").value(false));

        // Withdraw stable 0.1.0 -> stops pushing immediately; Alice falls back to gray rc.100, Bob gets no update from rc.100 if removed.
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + stable + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("withdrawn"));

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.99"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(rc100));

        // Withdraw gray rc.100 too -> Alice gets hasUpdate=false.
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc100 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.83"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(false))
                .andExpect(jsonPath("$.data.release").value(Matchers.nullValue()));
    }

    @Test
    void enforcesMaxFiveRetainedPerTargetWhileProtectingPublishedAndGrayVersions() throws Exception {
        String adminAuth = bearer(admin);

        // Create 5 versions (t1..t5). Mark t1 (oldest) as published and t2 as gray.
        String v1 = uploadDraft("windows", "x64", "v1.exe", "0.1.0-rc.1", "v1", "content-v1");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + v1 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());

        clock.advanceMillis(1000);
        String v2 = uploadDraft("windows", "x64", "v2.exe", "0.1.0-rc.2", "v2", "content-v2");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + v2 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());

        clock.advanceMillis(1000);
        String v3 = uploadDraft("windows", "x64", "v3.exe", "0.1.0-rc.3", "v3", "content-v3");
        Path v3Disk = storage.resolveSafePath(repo.findById(v3).getStoragePath());
        assertTrue(Files.isRegularFile(v3Disk));

        clock.advanceMillis(1000);
        String v4 = uploadDraft("windows", "x64", "v4.exe", "0.1.0-rc.4", "v4", "content-v4");
        clock.advanceMillis(1000);
        String v5 = uploadDraft("windows", "x64", "v5.exe", "0.1.0-rc.5", "v5", "content-v5");

        // Different target (linux/x64) is isolated and must not affect windows/x64 retention.
        clock.advanceMillis(1000);
        String linuxV1 = uploadDraft("linux", "x64", "linux-v1.deb", "0.1.0-rc.1", "l1", "linux-content");

        // Uploading 6th windows/x64 version must prune oldest INACTIVE (v3), keeping active v1 (published) & v2 (gray)!
        clock.advanceMillis(1000);
        String v6 = uploadDraft("windows", "x64", "v6.exe", "0.1.0-rc.6", "v6", "content-v6");

        assertNotNull(repo.findById(v1), "Published v1 must be protected");
        assertNotNull(repo.findById(v2), "Gray v2 must be protected");
        assertNull(repo.findById(v3), "Oldest inactive v3 must be pruned");
        assertFalse(Files.exists(v3Disk), "Pruned v3 package file must be removed from disk");
        assertNotNull(repo.findById(v4));
        assertNotNull(repo.findById(v5));
        assertNotNull(repo.findById(v6));
        assertNotNull(repo.findById(linuxV1));
        assertEquals(5, repo.listByTargetOrderedByCreatedDesc("windows", "x64").size());

        // Active versions cannot be manually deleted before withdraw.
        mvc.perform(delete("/tpcoworkapi/admin/client-releases/" + v1)
                        .header("Authorization", adminAuth))
                .andExpect(status().isConflict());

        // Publishing v6 as all archives v1; uploading v7 (draft) must prune oldest draft (v4) before archived v1!
        Path v1Disk = storage.resolveSafePath(repo.findById(v1).getStoragePath());
        Path v4Disk = storage.resolveSafePath(repo.findById(v4).getStoragePath());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + v6 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());
        assertEquals("archived", repo.findById(v1).getStatus());

        clock.advanceMillis(1000);
        String v7 = uploadDraft("windows", "x64", "v7.exe", "0.1.0-rc.7", "v7", "content-v7");
        assertNull(repo.findById(v4), "Oldest draft v4 must be pruned before archived official release v1");
        assertFalse(Files.exists(v4Disk), "Pruned draft v4 disk file must be deleted");
        assertNotNull(repo.findById(v1), "Archived official v1 must remain while draft rows exist");
        assertTrue(Files.isRegularFile(v1Disk));
        assertNotNull(repo.findById(v2), "Gray v2 remains protected");
        assertNotNull(repo.findById(v5));
        assertNotNull(repo.findById(v6), "Published v6 remains protected");
        assertNotNull(repo.findById(v7));

        // Once remaining drafts (v5, v7) are published/archived so no draft/withdrawn remain, oldest archived v1 is purged.
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + v5 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + v7 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());

        clock.advanceMillis(1000);
        String v8 = uploadDraft("windows", "x64", "v8.exe", "0.1.0-rc.8", "v8", "content-v8");
        ClientReleaseRepository.ReleaseRow purgedV1 = repo.findById(v1);
        assertNotNull(purgedV1, "Purged official v1 metadata row must remain for version-lag history");
        assertEquals("purged", purgedV1.getStatus());
        assertNotNull(purgedV1.getPublishedAt());
        assertFalse(Files.exists(v1Disk), "Purged archived v1 disk file must be deleted");
        assertEquals(5, repo.listRetainedByTargetOrderedByCreatedDesc("windows", "x64").size());
        assertEquals(5L, repo.countReleases("windows", "x64"));
        assertNotNull(repo.findById(v2), "Gray v2 remains protected");
        assertNotNull(repo.findById(v7), "Published v7 remains protected");
        assertNotNull(repo.findById(v8));
    }

    @Test
    void triggersForceUpdateWhenLaggingMoreThanThreeNonConsecutiveOfficialReleases() throws Exception {
        String bobAuth = bearer(bob);

        publishOfficial("windows", "x64", "0.1.0-rc.81");
        publishOfficial("windows", "x64", "0.1.0-rc.84");
        publishOfficial("windows", "x64", "0.1.0-rc.87");
        String rc90 = publishOfficial("windows", "x64", "0.1.0-rc.90");

        // Lagging 1, 2, 3 official versions -> forceUpdate=false
        String[] behindVersions = new String[]{"0.1.0-rc.87", "0.1.0-rc.84", "0.1.0-rc.81"};
        for (int idx = 0; idx < behindVersions.length; idx++) {
            int expectedBehind = idx + 1;
            mvc.perform(get("/tpcoworkapi/client-releases/check")
                            .header("Authorization", bobAuth)
                            .param("platform", "windows")
                            .param("arch", "x64")
                            .param("currentVersion", behindVersions[idx]))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.data.hasUpdate").value(true))
                    .andExpect(jsonPath("$.data.forceUpdate").value(false))
                    .andExpect(jsonPath("$.data.versionsBehind").value(expectedBehind))
                    .andExpect(jsonPath("$.data.release.id").value(rc90));
        }

        // Lagging 4 non-consecutive official versions (rc.81, rc.84, rc.87, rc.90) -> forceUpdate=true, versionsBehind=4
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.forceUpdate").value(true))
                .andExpect(jsonPath("$.data.versionsBehind").value(4))
                .andExpect(jsonPath("$.data.release.id").value(rc90));

        // Up to date -> hasUpdate=false, forceUpdate=false, versionsBehind=0
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.90"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(false))
                .andExpect(jsonPath("$.data.forceUpdate").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(0))
                .andExpect(jsonPath("$.data.release").value(Matchers.nullValue()));
    }

    @Test
    void doesNotFalseTriggerForceUpdateWhenBuildNumbersSkip() throws Exception {
        String adminAuth = bearer(admin);
        String bobAuth = bearer(bob);

        // Only 0.1.0-rc.80 and 0.1.0-rc.85 were officially published (rc.81..rc.84 were internal skipped builds).
        publishOfficial("windows", "x64", "0.1.0-rc.80");
        publishOfficial("windows", "x64", "0.1.0-rc.85");

        // Even with +5 numeric jump in pre-release suffix, only 1 official release exists ahead of rc.80!
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.versionsBehind").value(1))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));

        // Even if rc.81..rc.84 exist as draft/withdrawn/gray, official count ahead of rc.80 stays 1.
        clock.advanceMillis(1000);
        uploadDraft("windows", "x64", "rc81.exe", "0.1.0-rc.81", "draft", "d81");
        clock.advanceMillis(1000);
        String rc82 = uploadDraft("windows", "x64", "rc82.exe", "0.1.0-rc.82", "withdrawn", "w82");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc82 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc82 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());
        clock.advanceMillis(1000);
        String rc83 = uploadDraft("windows", "x64", "rc83.exe", "0.1.0-rc.83", "gray", "g83");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc83 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.versionsBehind").value(1))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));

        // Fresh target with only one official release 0.1.0-rc.85 -> client on rc.80 lags 1, no forceUpdate.
        publishOfficial("linux", "x64", "0.1.0-rc.85");
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "linux")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.versionsBehind").value(1))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));
    }

    @Test
    void excludesDraftWithdrawnAndGrayFromForceUpdateLagCalculation() throws Exception {
        String adminAuth = bearer(admin);
        String aliceAuth = bearer(alice);
        String bobAuth = bearer(bob);

        // Publish only 2 official versions across a non-numeric prerelease->stable jump:
        // 0.1.0-alpha.1 (archived) and 0.1.0 (published), with 3 draft/withdrawn releases in between.
        publishOfficial("windows", "x64", "0.1.0-alpha.1");
        clock.advanceMillis(1000);
        uploadDraft("windows", "x64", "beta1.exe", "0.1.0-beta.1", "draft", "d1");
        clock.advanceMillis(1000);
        String withdrawnBeta2 = uploadDraft("windows", "x64", "beta2.exe", "0.1.0-beta.2", "withdrawn", "w1");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + withdrawnBeta2 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + withdrawnBeta2 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());
        clock.advanceMillis(1000);
        uploadDraft("windows", "x64", "rc1.exe", "0.1.0-rc.1", "draft", "d2");
        clock.advanceMillis(1000);
        String stable = publishOfficial("windows", "x64", "0.1.0");

        // Also create a higher withdrawn release and a higher gray release for Alice.
        clock.advanceMillis(1000);
        String withdrawnHigher = uploadDraft("windows", "x64", "p1.exe", "0.1.1", "withdrawn", "w2");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + withdrawnHigher + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + withdrawnHigher + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());

        clock.advanceMillis(1000);
        String grayHigher = uploadDraft("windows", "x64", "gray.exe", "0.1.5", "gray", "g1");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + grayHigher + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());

        // Bob gets official 0.1.0: only 2 official releases > 0.1.0-alpha.0 (alpha.1 + 0.1.0); draft/withdrawn/gray excluded!
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-alpha.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(stable))
                .andExpect(jsonPath("$.data.release.isGray").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(2))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));

        // Even when lagging 5 official versions on linux/x64, a gray hit must NEVER trigger forceUpdate.
        publishOfficial("linux", "x64", "0.1.0-rc.81");
        publishOfficial("linux", "x64", "0.1.0-rc.82");
        publishOfficial("linux", "x64", "0.1.0-rc.83");
        publishOfficial("linux", "x64", "0.1.0-rc.84");
        publishOfficial("linux", "x64", "0.1.0-rc.85");
        clock.advanceMillis(1000);
        String linuxGray = uploadDraft("linux", "x64", "cowork-0.1.0-rc.90.deb", "0.1.0-rc.90", "gray", "lg");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + linuxGray + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "linux")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(linuxGray))
                .andExpect(jsonPath("$.data.release.isGray").value(true))
                .andExpect(jsonPath("$.data.versionsBehind").value(5))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));

        // Non-gray user Bob on the exact same old version DOES get forceUpdate=true against official rc.85.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "linux")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.version").value("0.1.0-rc.85"))
                .andExpect(jsonPath("$.data.release.isGray").value(false))
                .andExpect(jsonPath("$.data.versionsBehind").value(5))
                .andExpect(jsonPath("$.data.forceUpdate").value(true));

        // On linux/arm64, keep 1 published + 2 drafts + 2 withdrawn simultaneously in DB (5 total, none pruned).
        String armOfficial = publishOfficial("linux", "arm64", "0.1.0");
        clock.advanceMillis(1000);
        uploadDraft("linux", "arm64", "d1.deb", "0.1.1-draft.1", "d1", "d1");
        clock.advanceMillis(1000);
        uploadDraft("linux", "arm64", "d2.deb", "0.1.1-draft.2", "d2", "d2");
        clock.advanceMillis(1000);
        String armWd1 = uploadDraft("linux", "arm64", "w1.deb", "0.1.1-wd.1", "w1", "w1");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + armWd1 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + armWd1 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());
        clock.advanceMillis(1000);
        String armWd2 = uploadDraft("linux", "arm64", "w2.deb", "0.1.1-wd.2", "w2", "w2");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + armWd2 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + armWd2 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());

        assertEquals(5, repo.listByTargetOrderedByCreatedDesc("linux", "arm64").size());
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "linux")
                        .param("arch", "arm64")
                        .param("currentVersion", "0.1.0-alpha.0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(armOfficial))
                .andExpect(jsonPath("$.data.versionsBehind").value(1))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));
    }

    @Test
    void prunesDraftAndWithdrawnBeforeOldestArchivedRelease() throws Exception {
        String adminAuth = bearer(admin);

        // Two official archived releases (a1, a2) + one published (p3) + one withdrawn (w4) + one draft (d5) = 5 total.
        String a1 = publishOfficial("windows", "x64", "0.1.0-rc.1");
        String a2 = publishOfficial("windows", "x64", "0.1.0-rc.2");
        String p3 = publishOfficial("windows", "x64", "0.1.0-rc.3");

        clock.advanceMillis(1000);
        String w4 = uploadDraft("windows", "x64", "w4.exe", "0.1.0-rc.4", "w4", "content-w4");
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + w4 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + w4 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk());
        Path w4Disk = storage.resolveSafePath(repo.findById(w4).getStoragePath());

        clock.advanceMillis(1000);
        String d5 = uploadDraft("windows", "x64", "d5.exe", "0.1.0-rc.5", "d5", "content-d5");
        Path d5Disk = storage.resolveSafePath(repo.findById(d5).getStoragePath());
        Path a1Disk = storage.resolveSafePath(repo.findById(a1).getStoragePath());

        // Uploading 6th release (d6) must prune w4 (oldest draft/withdrawn), preserving older archived a1 & a2!
        clock.advanceMillis(1000);
        String d6 = uploadDraft("windows", "x64", "d6.exe", "0.1.0-rc.6", "d6", "content-d6");
        assertNull(repo.findById(w4), "Oldest withdrawn w4 must be pruned before archived a1");
        assertFalse(Files.exists(w4Disk));
        assertNotNull(repo.findById(a1));
        assertNotNull(repo.findById(a2));
        assertNotNull(repo.findById(p3));
        assertNotNull(repo.findById(d5));
        assertNotNull(repo.findById(d6));

        // Uploading 7th release (d7) must prune d5 (next oldest draft), still preserving a1 & a2!
        clock.advanceMillis(1000);
        String d7 = uploadDraft("windows", "x64", "d7.exe", "0.1.0-rc.7", "d7", "content-d7");
        assertNull(repo.findById(d5), "Oldest draft d5 must be pruned before archived a1");
        assertFalse(Files.exists(d5Disk));
        assertNotNull(repo.findById(a1));
        assertNotNull(repo.findById(a2));

        // Publishing d6 and d7 turns all 5 rows into official releases (a1, a2, p3->archived, d6->archived, d7->published).
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + d6 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + d7 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());

        // Now uploading 6th release (d8) has no non-protected draft/withdrawn -> must purge oldest archived a1!
        clock.advanceMillis(1000);
        String d8 = uploadDraft("windows", "x64", "d8.exe", "0.1.0-rc.8", "d8", "content-d8");
        ClientReleaseRepository.ReleaseRow purgedA1 = repo.findById(a1);
        assertNotNull(purgedA1, "Purged official a1 metadata must remain in DB");
        assertEquals("purged", purgedA1.getStatus());
        assertFalse(Files.exists(a1Disk));
        assertNotNull(repo.findById(a2));
        assertNotNull(repo.findById(p3));
        assertNotNull(repo.findById(d6));
        assertNotNull(repo.findById(d7));
        assertNotNull(repo.findById(d8));
        assertEquals(5, repo.listRetainedByTargetOrderedByCreatedDesc("windows", "x64").size());
    }

    @Test
    void preservesAccurateForceUpdateCountAfterFivePackageRetentionPurgesOldArchivedReleases() throws Exception {
        String adminAuth = bearer(admin);
        String bobAuth = bearer(bob);

        // Publish 7 consecutive official releases (rc.81..rc.87) -> rc.81 and rc.82 are pruned from disk & transitioned to purged.
        String rc81 = publishOfficial("windows", "x64", "0.1.0-rc.81");
        Path rc81Disk = storage.resolveSafePath(repo.findById(rc81).getStoragePath());
        String rc82 = publishOfficial("windows", "x64", "0.1.0-rc.82");
        Path rc82Disk = storage.resolveSafePath(repo.findById(rc82).getStoragePath());
        String rc83 = publishOfficial("windows", "x64", "0.1.0-rc.83");
        String rc84 = publishOfficial("windows", "x64", "0.1.0-rc.84");
        String rc85 = publishOfficial("windows", "x64", "0.1.0-rc.85");
        String rc86 = publishOfficial("windows", "x64", "0.1.0-rc.86");
        String rc87 = publishOfficial("windows", "x64", "0.1.0-rc.87");

        // Disk & admin list only keep the latest 5 package-bearing versions (rc.83..rc.87).
        assertFalse(Files.exists(rc81Disk), "Purged rc.81 disk file must be deleted");
        assertFalse(Files.exists(rc82Disk), "Purged rc.82 disk file must be deleted");
        assertEquals("purged", repo.findById(rc81).getStatus());
        assertEquals("purged", repo.findById(rc82).getStatus());
        assertNotNull(repo.findById(rc81).getPublishedAt());
        assertNotNull(repo.findById(rc82).getPublishedAt());
        assertTrue(Files.isRegularFile(storage.resolveSafePath(repo.findById(rc83).getStoragePath())));
        assertEquals(5, repo.listRetainedByTargetOrderedByCreatedDesc("windows", "x64").size());

        mvc.perform(get("/tpcoworkapi/admin/client-releases")
                        .header("Authorization", adminAuth)
                        .param("platform", "windows")
                        .param("arch", "x64"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.items.length()").value(5))
                .andExpect(jsonPath("$.data.items[*].version", Matchers.contains(
                        "0.1.0-rc.87", "0.1.0-rc.86", "0.1.0-rc.85", "0.1.0-rc.84", "0.1.0-rc.83")));

        // Purged releases cannot be downloaded or operated on by admin, nor deleted from official history.
        mvc.perform(get("/tpcoworkapi/client-releases/" + rc81 + "/download")
                        .header("Authorization", bobAuth))
                .andExpect(status().isNotFound());
        mvc.perform(get("/tpcoworkapi/admin/client-releases/" + rc81)
                        .header("Authorization", adminAuth))
                .andExpect(status().isNotFound());
        mvc.perform(put("/tpcoworkapi/admin/client-releases/" + rc81)
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"releaseNotes\":\"edited\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc81 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + rc81 + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/tpcoworkapi/admin/client-releases/" + rc81)
                        .header("Authorization", adminAuth))
                .andExpect(status().isNotFound());
        assertNotNull(repo.findById(rc81), "Purged release row must remain protected from DELETE");

        // Official lag count remains 100% accurate across purged + archived + published versions!
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.80"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
                .andExpect(jsonPath("$.data.release.id").value(rc87))
                .andExpect(jsonPath("$.data.versionsBehind").value(7))
                .andExpect(jsonPath("$.data.forceUpdate").value(true));

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.82"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionsBehind").value(5))
                .andExpect(jsonPath("$.data.forceUpdate").value(true));

        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.84"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionsBehind").value(3))
                .andExpect(jsonPath("$.data.forceUpdate").value(false));

        assertNotNull(rc84);
        assertNotNull(rc85);
        assertNotNull(rc86);
    }

    @Test
    void validatesForceUpdateMaxLagAndJdbcOfficialQueryContract() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new ClientReleaseService(repo, storage, 5, 0, clock));
        assertThrows(IllegalArgumentException.class, () -> new ClientReleaseService(repo, storage, 5, -2, clock));

        // Verify custom forceUpdateMaxLag=2 triggers forceUpdate at versionsBehind=3 but not at 2.
        publishOfficial("windows", "x64", "0.1.0-rc.83");
        publishOfficial("windows", "x64", "0.1.0-rc.84");
        publishOfficial("windows", "x64", "0.1.0-rc.85");
        ClientReleaseService stricter = new ClientReleaseService(repo, storage, 5, 2, clock);
        assertFalse(stricter.checkUpdate("windows", "x64", "0.1.0-rc.83", bob.getId()).isForceUpdate());
        assertEquals(2, stricter.checkUpdate("windows", "x64", "0.1.0-rc.83", bob.getId()).getVersionsBehind());
        assertTrue(stricter.checkUpdate("windows", "x64", "0.1.0-rc.82", bob.getId()).isForceUpdate());
        assertEquals(3, stricter.checkUpdate("windows", "x64", "0.1.0-rc.82", bob.getId()).getVersionsBehind());

        JdbcTemplate jdbcMock = mock(JdbcTemplate.class);
        when(jdbcMock.queryForList(anyString(), eq(String.class), any(), any()))
                .thenReturn(Collections.singletonList("0.1.0-rc.85"));
        when(jdbcMock.queryForObject(anyString(), eq(Long.class), any())).thenReturn(Long.valueOf(5L));
        JdbcClientReleaseRepository jdbcRepo = new JdbcClientReleaseRepository(jdbcMock);
        List<String> versions = jdbcRepo.listOfficialVersionsByTarget("windows", "x64");
        assertEquals(Collections.singletonList("0.1.0-rc.85"), versions);
        verify(jdbcMock).queryForList(
                eq("SELECT DISTINCT `version` FROM `client_releases` "
                        + "WHERE `platform` = ? AND `arch` = ? "
                        + "AND `status` IN ('published', 'archived', 'purged') "
                        + "AND `published_at` IS NOT NULL"),
                eq(String.class),
                eq("windows"),
                eq("x64"));

        assertEquals(5L, jdbcRepo.countReleases("windows", "x64"));
        verify(jdbcMock).queryForObject(
                eq("SELECT COUNT(*) FROM `client_releases` WHERE `status` <> 'purged' AND `platform` = ? AND `arch` = ?"),
                eq(Long.class),
                eq("windows"),
                eq("x64"));

        when(jdbcMock.queryForList(anyString(), eq(String.class), eq("rel-1")))
                .thenReturn(Collections.singletonList("u-alice"));
        assertEquals(Collections.singletonList("u-alice"), jdbcRepo.listGrayUserIds("rel-1"));
        verify(jdbcMock).queryForList(
                eq("SELECT `user_id` FROM `client_release_gray_users` WHERE `release_id` = ?"),
                eq(String.class),
                eq("rel-1"));
    }

    @Test
    void heartbeatPhasedRolloutReleasesInFiveBatchesWhileGrayAndCheckStayImmediate() throws Exception {
        String releaseId = publishOfficial("windows", "x64", "0.1.0-rc.85");
        long publishedAt = repo.findById(releaseId).getPublishedAt().longValue();
        assertEquals(clock.millis(), publishedAt);

        // Pick one deterministic user per bucket 0..4.
        String[] userByBucket = new String[5];
        for (int i = 0; i < 500; i++) {
            String candidate = "u-rollout-" + i;
            int bucket = ClientReleaseService.computeRolloutBucket(releaseId, candidate, 5);
            if (userByBucket[bucket] == null) {
                userByBucket[bucket] = candidate;
            }
        }
        for (int b = 0; b < 5; b++) {
            assertNotNull(userByBucket[b], "Must find a sample user for bucket " + b);
        }

        // Verify different releaseIds reshuffle at least some users across buckets.
        String secondReleaseId = "different-release-" + releaseId;
        boolean anyBucketChanged = false;
        for (String uid : userByBucket) {
            if (ClientReleaseService.computeRolloutBucket(releaseId, uid, 5)
                    != ClientReleaseService.computeRolloutBucket(secondReleaseId, uid, 5)) {
                anyBucketChanged = true;
                break;
            }
        }
        assertTrue(anyBucketChanged, "Different release IDs should reshuffle rollout buckets");

        // Gray release for bucket-4 user bypasses batching immediately at T=0m and keeps forceUpdate=false.
        repo.addUser(new ClientReleaseRepository.UserRow(userByBucket[4], userByBucket[4], "Bucket4", "研发", "user"));
        String grayId = uploadDraft("windows", "x64", "cowork-0.1.0-rc.90.exe", "0.1.0-rc.90", "gray", "pkg-gray");
        service.publishRelease(grayId, new ReleasePublishRequest("gray", Collections.singletonList(userByBucket[4])));

        ClientPresenceService.UpdateSignal grayImmediate = service.resolveHeartbeatUpdateSignal(
                "windows", "x64", "0.1.0-rc.80", userByBucket[4]);
        assertNotNull(grayImmediate);
        assertTrue(grayImmediate.isHasUpdate());
        assertEquals("0.1.0-rc.90", grayImmediate.getVersion());
        assertTrue(grayImmediate.isGray());
        assertFalse(grayImmediate.isForceUpdate());

        // Withdraw gray so bucket-4 user evaluates against published release 0.1.0-rc.85.
        service.withdrawRelease(grayId);

        // /check never waits for rollout batches, even for bucket-4 at T=0m.
        ClientReleaseCheckResponse checkAtT0 = service.checkUpdate("windows", "x64", "0.1.0-rc.80", userByBucket[4]);
        assertTrue(checkAtT0.isHasUpdate());
        assertEquals("0.1.0-rc.85", checkAtT0.getRelease().getVersion());

        // T=0m: only bucket 0 allowed; buckets 1..4 wait; repeated calls for same user remain deterministic.
        for (int b = 0; b < 5; b++) {
            ClientPresenceService.UpdateSignal sig = service.resolveHeartbeatUpdateSignal(
                    "windows", "x64", "0.1.0-rc.80", userByBucket[b]);
            ClientPresenceService.UpdateSignal sigRepeat = service.resolveHeartbeatUpdateSignal(
                    "windows", "x64", "v0.1.0-rc.80", userByBucket[b]);
            assertEquals(sig, sigRepeat);
            if (b == 0) {
                assertTrue(sig.isHasUpdate());
                assertEquals("0.1.0-rc.85", sig.getVersion());
                assertFalse(sig.isGray());
            } else {
                assertFalse(sig.isHasUpdate());
                assertNull(sig.getVersion());
                assertFalse(sig.isForceUpdate());
                assertFalse(sig.isGray());
            }
        }

        // Clock rollback safety: elapsed < 0 clamped to 0 so bucket 0 still gets update and bucket 1 waits.
        ClientReleaseService rollbackService = new ClientReleaseService(
                repo, storage, 5, 3, 10, 5, 0,
                Clock.fixed(Instant.ofEpochMilli(publishedAt - 5_000L), ZoneId.of("UTC")));
        assertTrue(rollbackService.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", userByBucket[0]).isHasUpdate());
        assertFalse(rollbackService.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", userByBucket[1]).isHasUpdate());

        // T=2m-1ms: bucket 1 still waiting; T=2m: buckets 0..1 released.
        clock.advanceMillis(119_999L);
        assertFalse(service.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", userByBucket[1]).isHasUpdate());
        clock.advanceMillis(1L);
        assertBatchOpenUpTo(userByBucket, 1);

        // T=4m: buckets 0..2 released.
        clock.advanceMillis(120_000L);
        assertBatchOpenUpTo(userByBucket, 2);

        // T=6m: buckets 0..3 released.
        clock.advanceMillis(120_000L);
        assertBatchOpenUpTo(userByBucket, 3);

        // T=8m: all 5 batches (0..4) released.
        clock.advanceMillis(120_000L);
        assertBatchOpenUpTo(userByBucket, 4);

        // rolloutWindowMinutes=0 disables batching (100% immediate at T=0m), and rolloutBatches <= 1 behaves as 1 batch.
        ClientReleaseService immediateService = new ClientReleaseService(
                repo, storage, 5, 3, 0, 5, 30,
                Clock.fixed(Instant.ofEpochMilli(publishedAt), ZoneId.of("UTC")));
        assertTrue(immediateService.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", userByBucket[4]).isHasUpdate());

        ClientReleaseService singleBatchService = new ClientReleaseService(
                repo, storage, 5, 3, 10, 0, 30,
                Clock.fixed(Instant.ofEpochMilli(publishedAt), ZoneId.of("UTC")));
        assertTrue(singleBatchService.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", userByBucket[4]).isHasUpdate());

        // Missing/invalid client metadata returns null rather than throwing or guessing x64.
        assertNull(service.resolveHeartbeatUpdateSignal("unknown", "x64", "0.1.0-rc.80", userByBucket[0]));
        assertNull(service.resolveHeartbeatUpdateSignal("windows", null, "0.1.0-rc.80", userByBucket[0]));
        assertNull(service.resolveHeartbeatUpdateSignal("windows", "ia32", "0.1.0-rc.80", userByBucket[0]));
        assertNull(service.resolveHeartbeatUpdateSignal("windows", "x64", null, userByBucket[0]));
        assertNull(service.resolveHeartbeatUpdateSignal("windows", "x64", "not-semver", userByBucket[0]));
        assertNull(service.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", null));
    }

    @Test
    void heartbeatUpdateSignalMatchesCheckOfficialOnlyForceUpdateAndWithdrawBehavior() throws Exception {
        // Use window=0 to observe forceUpdate and withdraw transitions immediately at any timestamp.
        ClientReleaseService immediate = new ClientReleaseService(repo, storage, 5, 3, 0, 5, 30, clock);

        // Publish 3 official releases with a SemVer jump (rc.81, rc.82, rc.90), plus draft/withdrawn/gray noise.
        publishOfficial("windows", "x64", "0.1.0-rc.81");
        publishOfficial("windows", "x64", "0.1.0-rc.82");
        String draftNoise = uploadDraft("windows", "x64", "rc83.exe", "0.1.0-rc.83", "draft", "pkg");
        String withdrawnNoise = publishOfficial("windows", "x64", "0.1.0-rc.84");
        immediate.withdrawRelease(withdrawnNoise);
        String rc90 = publishOfficial("windows", "x64", "0.1.0-rc.90");
        String gray95 = uploadDraft("windows", "x64", "rc95.exe", "0.1.0-rc.95", "gray", "pkg");
        immediate.publishRelease(gray95, new ReleasePublishRequest("gray", Collections.singletonList(alice.getId())));

        // Despite version number jump rc.80 -> rc.90 and noise, only 3 official versions exist (> rc.80), so forceUpdate=false.
        ClientReleaseCheckResponse bobCheck3 = immediate.checkUpdate("windows", "x64", "0.1.0-rc.80", bob.getId());
        ClientPresenceService.UpdateSignal bobSignal3 = immediate.resolveHeartbeatUpdateSignal(
                "windows", "x64", "0.1.0-rc.80", bob.getId());
        assertFalse(bobCheck3.isForceUpdate());
        assertEquals(3, bobCheck3.getVersionsBehind());
        assertEquals(new ClientPresenceService.UpdateSignal(true, "0.1.0-rc.90", false, false), bobSignal3);

        // 4th official release (rc.91) published on immediate -> 4 official ahead -> forceUpdate=true in both /check and heartbeat.
        String rc91 = uploadDraft("windows", "x64", "rc91.exe", "0.1.0-rc.91", "notes-91", "pkg-91");
        immediate.publishRelease(rc91, new ReleasePublishRequest("all", null));
        ClientReleaseCheckResponse bobCheck4 = immediate.checkUpdate("windows", "x64", "0.1.0-rc.80", bob.getId());
        ClientPresenceService.UpdateSignal bobSignal4 = immediate.resolveHeartbeatUpdateSignal(
                "windows", "x64", "0.1.0-rc.80", bob.getId());
        assertTrue(bobCheck4.isForceUpdate());
        assertEquals(4, bobCheck4.getVersionsBehind());
        assertEquals(new ClientPresenceService.UpdateSignal(true, "0.1.0-rc.91", true, false), bobSignal4);

        // Alice (in gray rc.95 > rc.91) gets gray with forceUpdate=false.
        ClientPresenceService.UpdateSignal aliceGray = immediate.resolveHeartbeatUpdateSignal(
                "windows", "x64", "0.1.0-rc.80", alice.getId());
        assertEquals(new ClientPresenceService.UpdateSignal(true, "0.1.0-rc.95", false, true), aliceGray);

        // Withdraw rc.91 -> Bob falls back to hasUpdate=false and forceUpdate=false; Alice still gets gray rc.95 (forceUpdate=false).
        immediate.withdrawRelease(rc91);
        assertEquals(
                new ClientPresenceService.UpdateSignal(false, null, false, false),
                immediate.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()));
        assertEquals(
                new ClientPresenceService.UpdateSignal(true, "0.1.0-rc.95", false, true),
                immediate.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", alice.getId()));

        // Withdraw gray rc.95 -> Alice also falls back to hasUpdate=false.
        immediate.withdrawRelease(gray95);
        assertEquals(
                new ClientPresenceService.UpdateSignal(false, null, false, false),
                immediate.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", alice.getId()));

        assertNotNull(draftNoise);
        assertNotNull(rc90);
    }

    @Test
    void heartbeatCacheHitsWithinTtlExpiresAfterTtlAndInvalidatesOnMutations() throws Exception {
        ClientReleaseRepository spiedRepo = spy(repo);
        ClientReleaseService cached = new ClientReleaseService(spiedRepo, storage, 5, 3, 0, 5, 30, clock);

        String rc85 = uploadDraft("windows", "x64", "rc85.exe", "0.1.0-rc.85", "notes", "pkg-85");
        String rc86 = uploadDraft("windows", "x64", "rc86.exe", "0.1.0-rc.86", "notes", "pkg-86");
        cached.publishRelease(rc85, new ReleasePublishRequest("all", null));

        // 1st heartbeat warms cache (1 repo read); next 9 heartbeats within 29s reuse cached snapshot (0 extra DB queries).
        for (int i = 0; i < 10; i++) {
            clock.advanceMillis(i == 0 ? 0L : 2_900L);
            ClientPresenceService.UpdateSignal sig = cached.resolveHeartbeatUpdateSignal(
                    "windows", "x64", "0.1.0-rc.80", "u-user-" + i);
            assertEquals("0.1.0-rc.85", sig.getVersion());
        }
        verify(spiedRepo, times(1)).listActiveReleasesByTarget("windows", "x64");
        verify(spiedRepo, times(1)).listOfficialVersionsByTarget("windows", "x64");

        // Advance past 30s TTL -> next call reloads from repository.
        clock.advanceMillis(4_000L); // total elapsed = 9 * 2900 + 4000 = 30100 ms >= 30000 ms
        assertEquals("0.1.0-rc.85",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()).getVersion());
        verify(spiedRepo, times(2)).listActiveReleasesByTarget("windows", "x64");
        verify(spiedRepo, times(2)).listOfficialVersionsByTarget("windows", "x64");

        // Active invalidation on gray publish -> Bob still sees rc.85, Alice immediately sees gray rc.86 (no 30s wait).
        cached.publishRelease(rc86, new ReleasePublishRequest("gray", Collections.singletonList(alice.getId())));
        assertEquals("0.1.0-rc.86",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", alice.getId()).getVersion());
        assertEquals("0.1.0-rc.85",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()).getVersion());
        verify(spiedRepo, times(3)).listActiveReleasesByTarget("windows", "x64");

        // Active invalidation on gray user list update -> Bob immediately sees rc.86.
        cached.updateRelease(rc86, new ReleaseUpdateRequest(null, Arrays.asList(alice.getId(), bob.getId())));
        assertEquals("0.1.0-rc.86",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()).getVersion());
        verify(spiedRepo, times(4)).listActiveReleasesByTarget("windows", "x64");

        // Active invalidation on withdraw -> Bob immediately falls back to published rc.85.
        cached.withdrawRelease(rc86);
        assertEquals("0.1.0-rc.85",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()).getVersion());
        verify(spiedRepo, times(5)).listActiveReleasesByTarget("windows", "x64");

        // Active invalidation on deleteRelease and completeUpload.
        cached.deleteRelease(rc86);
        assertEquals("0.1.0-rc.85",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()).getVersion());
        verify(spiedRepo, times(6)).listActiveReleasesByTarget("windows", "x64");

        uploadDraft("windows", "x64", "rc87.exe", "0.1.0-rc.87", "notes", "pkg-87");
        // Upload via `service` wouldn't invalidate `cached`, so test completeUpload directly on `cached`:
        String upId = cached.initUpload(
                new com.tpcoworkhub.dto.ClientReleaseDto.UploadInitRequest("windows", "x64", "rc88.exe", 5L),
                "admin").getUploadId();
        cached.uploadChunk(upId, 0, new java.io.ByteArrayInputStream("pkg88".getBytes(StandardCharsets.UTF_8)), 5L);
        cached.completeUpload(
                upId,
                new com.tpcoworkhub.dto.ClientReleaseDto.UploadCompleteRequest("0.1.0-rc.88", "n", 1),
                "admin");
        assertEquals("0.1.0-rc.85",
                cached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId()).getVersion());
        verify(spiedRepo, times(7)).listActiveReleasesByTarget("windows", "x64");

        // ttl=0 disables caching completely.
        ClientReleaseRepository uncachedRepo = spy(repo);
        ClientReleaseService uncached = new ClientReleaseService(uncachedRepo, storage, 5, 3, 0, 5, 0, clock);
        uncached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId());
        uncached.resolveHeartbeatUpdateSignal("windows", "x64", "0.1.0-rc.80", bob.getId());
        verify(uncachedRepo, times(2)).listActiveReleasesByTarget("windows", "x64");
    }

    private void assertBatchOpenUpTo(String[] userByBucket, int maxOpenBucket) {
        for (int b = 0; b < userByBucket.length; b++) {
            ClientPresenceService.UpdateSignal sig = service.resolveHeartbeatUpdateSignal(
                    "windows", "x64", "0.1.0-rc.80", userByBucket[b]);
            if (b <= maxOpenBucket) {
                assertTrue(sig.isHasUpdate(), "Bucket " + b + " should be open at maxOpenBucket=" + maxOpenBucket);
                assertEquals("0.1.0-rc.85", sig.getVersion());
            } else {
                assertFalse(sig.isHasUpdate(), "Bucket " + b + " should still wait at maxOpenBucket=" + maxOpenBucket);
                assertNull(sig.getVersion());
            }
        }
    }

    @Test
    void supportsRange206PartialDownloads416InvalidRangesAndBlocksUnauthorizedDownloads() throws Exception {
        String adminAuth = bearer(admin);
        String aliceAuth = bearer(alice);
        String bobAuth = bearer(bob);

        byte[] content = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        String draftId = uploadDraftBytes("windows", "x64", "draft.exe", "0.2.0-rc.1", "draft", content);
        String grayId = uploadDraftBytes("windows", "x64", "gray.exe", "0.2.0-rc.2", "gray", content);

        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + grayId + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"gray\",\"grayUserIds\":[\"u-alice\"]}"))
                .andExpect(status().isOk());

        // Draft cannot be downloaded by any user -> 403
        mvc.perform(get("/tpcoworkapi/client-releases/" + draftId + "/download")
                        .header("Authorization", aliceAuth))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "no-store"));

        // Non-gray user Bob cannot download gray release -> 403
        mvc.perform(get("/tpcoworkapi/client-releases/" + grayId + "/download")
                        .header("Authorization", bobAuth))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "no-store"));

        // Non-existent release -> 404
        mvc.perform(get("/tpcoworkapi/client-releases/does-not-exist/download")
                        .header("Authorization", aliceAuth))
                .andExpect(status().isNotFound())
                .andExpect(header().string("Cache-Control", "no-store"));

        // Gray user Alice gets full 200 download
        mvc.perform(get("/tpcoworkapi/client-releases/" + grayId + "/download")
                        .header("Authorization", aliceAuth))
                .andExpect(status().isOk())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", Matchers.containsString("gray.exe")))
                .andExpect(content().bytes(content));

        // Partial Range: bytes=10-19 -> 206 Partial Content
        mvc.perform(get("/tpcoworkapi/client-releases/" + grayId + "/download")
                        .header("Authorization", aliceAuth)
                        .header("Range", "bytes=10-19"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Range", "bytes 10-19/" + content.length))
                .andExpect(header().longValue("Content-Length", 10L))
                .andExpect(content().bytes(Arrays.copyOfRange(content, 10, 20)));

        // Open-ended Range: bytes=52- -> 206 Partial Content
        mvc.perform(get("/tpcoworkapi/client-releases/" + grayId + "/download")
                        .header("Authorization", aliceAuth)
                        .header("Range", "bytes=52-"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 52-" + (content.length - 1) + "/" + content.length))
                .andExpect(content().bytes(Arrays.copyOfRange(content, 52, content.length)));

        // Suffix Range: bytes=-6 -> last 6 bytes
        mvc.perform(get("/tpcoworkapi/client-releases/" + grayId + "/download")
                        .header("Authorization", aliceAuth)
                        .header("Range", "bytes=-6"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes " + (content.length - 6) + "-" + (content.length - 1) + "/" + content.length))
                .andExpect(content().bytes(Arrays.copyOfRange(content, content.length - 6, content.length)));

        // Invalid / unsatisfiable ranges -> 416
        for (String badRange : new String[]{"bytes=9999-10000", "bytes=30-10", "bytes=abc-def", "items=0-5", "bytes=0-1,2-3"}) {
            mvc.perform(get("/tpcoworkapi/client-releases/" + grayId + "/download")
                            .header("Authorization", aliceAuth)
                            .header("Range", badRange))
                    .andExpect(status().isRequestedRangeNotSatisfiable())
                    .andExpect(header().string("Content-Range", "bytes */" + content.length))
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
    }

    @Test
    void rejectsDirtyPackagingSuffixOnUploadWhileAllowingLegacyDirtyRecordListingAndWithdraw() throws Exception {
        String adminAuth = bearer(admin);
        byte[] payload = "pkg-dirty-test".getBytes(StandardCharsets.UTF_8);

        for (String dirty : new String[]{"0.1.0-rc.90-win-x64-unsigned", "0.1.0-rc.90-unsigned", "0.1.0-rc.90-x64"}) {
            MvcResult initRes = mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"platform\":\"windows\",\"arch\":\"x64\",\"fileName\":\"tpcowork-0.1.0-rc.90-win-x64-unsigned.exe\",\"fileSize\":" + payload.length + "}"))
                    .andExpect(status().isOk())
                    .andReturn();
            String uploadId = json.readTree(initRes.getResponse().getContentAsString()).path("data").path("uploadId").asText();
            mvc.perform(put("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/chunks/0")
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_OCTET_STREAM)
                            .content(payload))
                    .andExpect(status().isOk());

            mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/complete")
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"version\":" + json.writeValueAsString(dirty)
                                    + ",\"releaseNotes\":\"bad\",\"totalChunks\":1}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(Matchers.containsString("unsigned")));
        }

        // Seed a historical dirty row directly in the repository (simulating pre-fix production data).
        String legacyId = "legacy-dirty-rc90";
        long now = clock.millis();
        repo.insertRelease(new ClientReleaseRepository.ReleaseRow(
                legacyId,
                "windows",
                "x64",
                "0.1.0-rc.90-win-x64-unsigned",
                "legacy row",
                "tpcowork-0.1.0-rc.90-win-x64-unsigned.exe",
                "windows/x64/" + legacyId + "/tpcowork-0.1.0-rc.90-win-x64-unsigned.exe",
                payload.length,
                sha256Hex(payload),
                ClientReleaseService.STATUS_PUBLISHED,
                Long.valueOf(now),
                "admin",
                now,
                now));

        // Admin list, detail, and withdraw must succeed on the historical dirty row.
        mvc.perform(get("/tpcoworkapi/admin/client-releases")
                        .header("Authorization", adminAuth)
                        .param("platform", "windows")
                        .param("arch", "x64"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].id").value(legacyId))
                .andExpect(jsonPath("$.data.items[0].version").value("0.1.0-rc.90-win-x64-unsigned"))
                .andExpect(jsonPath("$.data.items[0].status").value("published"));

        mvc.perform(get("/tpcoworkapi/admin/client-releases/" + legacyId)
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("0.1.0-rc.90-win-x64-unsigned"));

        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + legacyId + "/withdraw")
                        .header("Authorization", adminAuth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("withdrawn"))
                .andExpect(jsonPath("$.data.version").value("0.1.0-rc.90-win-x64-unsigned"));
    }

    @Test
    void paginatesAndSearchesUsersBeyond100AndEnforcesAdminRole() throws Exception {
        for (int i = 1; i <= 135; i++) {
            String id = String.format(Locale.ROOT, "u-emp-%03d", i);
            String username = String.format(Locale.ROOT, "emp%03d", i);
            String displayName = i == 125 ? "王测试专员" : ("员工" + i);
            repo.addUser(new ClientReleaseRepository.UserRow(id, username, displayName, "研发中心", "user"));
        }

        // Non-admin blocked from admin endpoints with 403.
        mvc.perform(get("/tpcoworkapi/admin/client-releases/users")
                        .header("Authorization", bearer(alice)))
                .andExpect(status().isForbidden());

        // Paginated query reaches beyond 100 users cleanly (138 total: admin + alice + bob + 135).
        mvc.perform(get("/tpcoworkapi/admin/client-releases/users")
                        .header("Authorization", bearer(admin))
                        .param("page", "3")
                        .param("pageSize", "50"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.total").value(138))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items.length()").value(38));

        // Search by display name finds user #125 beyond first 100.
        mvc.perform(get("/tpcoworkapi/admin/client-releases/users")
                        .header("Authorization", bearer(admin))
                        .param("q", "王测试"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value("u-emp-125"));
    }

    private String publishOfficial(String platform, String arch, String version) throws Exception {
        clock.advanceMillis(1000);
        String ext = "windows".equals(platform) ? ".exe" : ".deb";
        String id = uploadDraft(platform, arch, "cowork-" + version + ext, version, "notes-" + version, "pkg-" + version);
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + id + "/publish")
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("published"));
        return id;
    }

    private String uploadDraft(String platform, String arch, String fileName, String version, String notes, String body)
            throws Exception {
        return uploadDraftBytes(platform, arch, fileName, version, notes, body.getBytes(StandardCharsets.UTF_8));
    }

    private String uploadDraftBytes(String platform, String arch, String fileName, String version, String notes, byte[] payload)
            throws Exception {
        String adminAuth = bearer(admin);
        MvcResult initRes = mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/init")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"platform\":" + json.writeValueAsString(platform)
                                + ",\"arch\":" + json.writeValueAsString(arch)
                                + ",\"fileName\":" + json.writeValueAsString(fileName)
                                + ",\"fileSize\":" + payload.length + "}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode initData = json.readTree(initRes.getResponse().getContentAsString()).path("data");
        String uploadId = initData.path("uploadId").asText();
        int chunkSize = initData.path("chunkSize").asInt();
        int totalChunks = initData.path("totalChunks").asInt();

        for (int i = 0; i < totalChunks; i++) {
            int start = i * chunkSize;
            int end = Math.min(payload.length, start + chunkSize);
            mvc.perform(put("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/chunks/" + i)
                            .header("Authorization", adminAuth)
                            .contentType(MediaType.APPLICATION_OCTET_STREAM)
                            .content(Arrays.copyOfRange(payload, start, end)))
                    .andExpect(status().isOk());
        }

        MvcResult completeRes = mvc.perform(post("/tpcoworkapi/admin/client-releases/uploads/" + uploadId + "/complete")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":" + json.writeValueAsString(version)
                                + ",\"releaseNotes\":" + json.writeValueAsString(notes)
                                + ",\"totalChunks\":" + totalChunks + "}"))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(completeRes.getResponse().getContentAsString()).path("data").path("id").asText();
    }

    private String bearer(Users user) {
        return "Bearer " + tokens.issue(user);
    }

    private static Users makeUser(String id, String username, String role, String displayName, String department) {
        Users u = new Users();
        u.setId(id);
        u.setUsername(username);
        u.setRole(role);
        u.setDisplayName(displayName);
        u.setDepartment(department);
        return u;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.ROOT, "%02x", Integer.valueOf(b & 0xff)));
        }
        return sb.toString();
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        MutableClock(long initialMillis) {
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

    private static class InMemoryClientReleaseRepository implements ClientReleaseRepository {
        private final Map<String, ReleaseRow> releases = new LinkedHashMap<>();
        private final Map<String, Set<String>> grayUsers = new HashMap<>();
        private final Map<String, UserRow> users = new LinkedHashMap<>();

        void addUser(UserRow user) {
            users.put(user.getId(), user);
        }

        @Override
        public ReleaseRow findById(String id) {
            ReleaseRow r = releases.get(id);
            return r == null ? null : copy(r);
        }

        @Override
        public ReleaseRow findByTargetAndVersion(String platform, String arch, String version) {
            for (ReleaseRow r : releases.values()) {
                if (r.getPlatform().equals(platform) && r.getArch().equals(arch) && r.getVersion().equals(version)) {
                    return copy(r);
                }
            }
            return null;
        }

        @Override
        public long countReleases(String platform, String arch) {
            return filterReleases(platform, arch, false).size();
        }

        @Override
        public List<ReleaseRow> listReleasesPage(String platform, String arch, int limit, int offset) {
            List<ReleaseRow> all = filterReleases(platform, arch, false);
            if (offset >= all.size()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(all.subList(offset, Math.min(all.size(), offset + limit)));
        }

        @Override
        public List<ReleaseRow> listByTargetOrderedByCreatedDesc(String platform, String arch) {
            return filterReleases(platform, arch, true);
        }

        @Override
        public List<ReleaseRow> listRetainedByTargetOrderedByCreatedDesc(String platform, String arch) {
            return filterReleases(platform, arch, false);
        }

        @Override
        public List<ReleaseRow> listActiveCandidatesForUser(String platform, String arch, String userId) {
            List<ReleaseRow> result = new ArrayList<>();
            for (ReleaseRow r : releases.values()) {
                if (!r.getPlatform().equals(platform) || !r.getArch().equals(arch)) {
                    continue;
                }
                if ("published".equals(r.getStatus())) {
                    result.add(copy(r));
                } else if ("gray".equals(r.getStatus()) && isGrayUser(r.getId(), userId)) {
                    result.add(copy(r));
                }
            }
            return result;
        }

        @Override
        public List<ReleaseRow> listActiveReleasesByTarget(String platform, String arch) {
            List<ReleaseRow> result = new ArrayList<>();
            for (ReleaseRow r : releases.values()) {
                if (!r.getPlatform().equals(platform) || !r.getArch().equals(arch)) {
                    continue;
                }
                if ("published".equals(r.getStatus()) || "gray".equals(r.getStatus())) {
                    result.add(copy(r));
                }
            }
            return result;
        }

        @Override
        public List<String> listOfficialVersionsByTarget(String platform, String arch) {
            Set<String> result = new LinkedHashSet<>();
            for (ReleaseRow r : releases.values()) {
                if (!r.getPlatform().equals(platform) || !r.getArch().equals(arch)) {
                    continue;
                }
                if (("published".equals(r.getStatus())
                        || "archived".equals(r.getStatus())
                        || "purged".equals(r.getStatus()))
                        && r.getPublishedAt() != null) {
                    result.add(r.getVersion());
                }
            }
            return new ArrayList<>(result);
        }

        @Override
        public void insertRelease(ReleaseRow row) {
            releases.put(row.getId(), copy(row));
        }

        @Override
        public void updateReleaseNotes(String id, String releaseNotes, long updatedAt) {
            ReleaseRow r = releases.get(id);
            if (r != null) {
                r.setReleaseNotes(releaseNotes);
                r.setUpdatedAt(updatedAt);
            }
        }

        @Override
        public void updateReleaseStatus(String id, String status, Long publishedAt, long updatedAt) {
            ReleaseRow r = releases.get(id);
            if (r != null) {
                r.setStatus(status);
                r.setPublishedAt(publishedAt);
                r.setUpdatedAt(updatedAt);
            }
        }

        @Override
        public void archiveOtherPublished(String platform, String arch, String excludeReleaseId, long updatedAt) {
            for (ReleaseRow r : releases.values()) {
                if (r.getPlatform().equals(platform)
                        && r.getArch().equals(arch)
                        && "published".equals(r.getStatus())
                        && !r.getId().equals(excludeReleaseId)) {
                    r.setStatus("archived");
                    r.setUpdatedAt(updatedAt);
                }
            }
        }

        @Override
        public boolean deleteRelease(String id) {
            return releases.remove(id) != null;
        }

        @Override
        public Map<String, Integer> countGrayUsersByReleaseIds(Collection<String> releaseIds) {
            Map<String, Integer> out = new HashMap<>();
            for (String id : releaseIds) {
                out.put(id, Integer.valueOf(countGrayUsers(id)));
            }
            return out;
        }

        @Override
        public int countGrayUsers(String releaseId) {
            Set<String> set = grayUsers.get(releaseId);
            return set == null ? 0 : set.size();
        }

        @Override
        public boolean isGrayUser(String releaseId, String userId) {
            Set<String> set = grayUsers.get(releaseId);
            return set != null && set.contains(userId);
        }

        @Override
        public List<UserRow> listGrayUsers(String releaseId) {
            Set<String> set = grayUsers.get(releaseId);
            if (set == null || set.isEmpty()) {
                return Collections.emptyList();
            }
            List<UserRow> out = new ArrayList<>();
            for (String uid : set) {
                UserRow u = users.get(uid);
                if (u != null) {
                    out.add(u);
                }
            }
            out.sort(Comparator.comparing(UserRow::getUsername).thenComparing(UserRow::getId));
            return out;
        }

        @Override
        public List<String> listGrayUserIds(String releaseId) {
            Set<String> set = grayUsers.get(releaseId);
            return set == null || set.isEmpty() ? Collections.emptyList() : new ArrayList<>(set);
        }

        @Override
        public void replaceGrayUsers(String releaseId, List<String> userIds, long createdAt) {
            grayUsers.put(releaseId, new LinkedHashSet<>(userIds));
        }

        @Override
        public void deleteGrayUsersByReleaseId(String releaseId) {
            grayUsers.remove(releaseId);
        }

        @Override
        public long countUsers(String query) {
            return filterUsers(query).size();
        }

        @Override
        public List<UserRow> listUsersPage(String query, int limit, int offset) {
            List<UserRow> all = filterUsers(query);
            if (offset >= all.size()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(all.subList(offset, Math.min(all.size(), offset + limit)));
        }

        @Override
        public List<UserRow> findUsersByIds(Collection<String> userIds) {
            List<UserRow> out = new ArrayList<>();
            for (String id : userIds) {
                UserRow u = users.get(id);
                if (u != null) {
                    out.add(u);
                }
            }
            return out;
        }

        private List<ReleaseRow> filterReleases(String platform, String arch, boolean includePurged) {
            List<ReleaseRow> out = new ArrayList<>();
            for (ReleaseRow r : releases.values()) {
                if (!includePurged && "purged".equals(r.getStatus())) {
                    continue;
                }
                if (platform != null && !platform.isEmpty() && !r.getPlatform().equals(platform)) {
                    continue;
                }
                if (arch != null && !arch.isEmpty() && !r.getArch().equals(arch)) {
                    continue;
                }
                out.add(copy(r));
            }
            out.sort(Comparator.comparingLong(ReleaseRow::getCreatedAt).reversed()
                    .thenComparing(Comparator.comparing(ReleaseRow::getId).reversed()));
            return out;
        }

        private List<UserRow> filterUsers(String query) {
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            List<UserRow> out = new ArrayList<>();
            for (UserRow u : users.values()) {
                if (q.isEmpty()
                        || containsIgnoreCase(u.getUsername(), q)
                        || containsIgnoreCase(u.getDisplayName(), q)
                        || containsIgnoreCase(u.getDepartment(), q)) {
                    out.add(u);
                }
            }
            out.sort(Comparator.comparing(UserRow::getUsername).thenComparing(UserRow::getId));
            return out;
        }

        private static boolean containsIgnoreCase(String value, String needle) {
            return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
        }

        private static ReleaseRow copy(ReleaseRow r) {
            return new ReleaseRow(
                    r.getId(), r.getPlatform(), r.getArch(), r.getVersion(), r.getReleaseNotes(),
                    r.getFileName(), r.getStoragePath(), r.getFileSize(), r.getSha256(),
                    r.getStatus(), r.getPublishedAt(), r.getCreatedBy(), r.getCreatedAt(), r.getUpdatedAt());
        }
    }
}
