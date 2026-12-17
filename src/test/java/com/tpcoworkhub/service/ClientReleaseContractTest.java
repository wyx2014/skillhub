package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.controller.ClientReleaseAdminController;
import com.tpcoworkhub.controller.ClientReleaseController;
import com.tpcoworkhub.entity.Users;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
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
import static org.mockito.Mockito.mock;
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

        // Alice (in gray list) sees rc.100 (higher than published rc.84) with isGray=true.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", aliceAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.83"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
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
                .andExpect(jsonPath("$.data.release.version").value("0.1.0-rc.100"));

        // Bob (not in gray list) sees published rc.84 with isGray=false.
        mvc.perform(get("/tpcoworkapi/client-releases/check")
                        .header("Authorization", bobAuth)
                        .param("platform", "windows")
                        .param("arch", "x64")
                        .param("currentVersion", "0.1.0-rc.83"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUpdate").value(true))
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

        // Publishing v6 as all archives v1; if we upload v7 (draft) then v1 (now archived oldest) gets pruned!
        Path v1Disk = storage.resolveSafePath(repo.findById(v1).getStoragePath());
        mvc.perform(post("/tpcoworkapi/admin/client-releases/" + v6 + "/publish")
                        .header("Authorization", adminAuth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"all\"}"))
                .andExpect(status().isOk());
        assertEquals("archived", repo.findById(v1).getStatus());

        clock.advanceMillis(1000);
        String v7 = uploadDraft("windows", "x64", "v7.exe", "0.1.0-rc.7", "v7", "content-v7");
        assertNull(repo.findById(v1), "Previously archived oldest v1 must now be pruned");
        assertFalse(Files.exists(v1Disk), "Archived v1 disk file must be deleted on prune");
        assertNotNull(repo.findById(v2), "Gray v2 remains protected");
        assertNotNull(repo.findById(v6), "Published v6 remains protected");
        assertNotNull(repo.findById(v7));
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

    private static final class InMemoryClientReleaseRepository implements ClientReleaseRepository {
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
            return filterReleases(platform, arch).size();
        }

        @Override
        public List<ReleaseRow> listReleasesPage(String platform, String arch, int limit, int offset) {
            List<ReleaseRow> all = filterReleases(platform, arch);
            if (offset >= all.size()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(all.subList(offset, Math.min(all.size(), offset + limit)));
        }

        @Override
        public List<ReleaseRow> listByTargetOrderedByCreatedDesc(String platform, String arch) {
            return filterReleases(platform, arch);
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

        private List<ReleaseRow> filterReleases(String platform, String arch) {
            List<ReleaseRow> out = new ArrayList<>();
            for (ReleaseRow r : releases.values()) {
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
