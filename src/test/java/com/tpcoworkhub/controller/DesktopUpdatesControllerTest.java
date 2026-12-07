package com.tpcoworkhub.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DesktopUpdatesControllerTest {

    @TempDir
    Path tempDir;

    private MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        Path winDir = Files.createDirectories(tempDir.resolve("win-x64"));
        Files.write(winDir.resolve("nightly.yml"),
                "version: 0.1.0-rc.73\npath: tpcowork-0.1.0-rc.73-win-x64-unsigned.exe\n".getBytes(StandardCharsets.UTF_8));
        Files.write(winDir.resolve("tpcowork-0.1.0-rc.73-win-x64-unsigned.exe"),
                new byte[]{0x4d, 0x5a, 0x01, 0x02});
        Files.write(winDir.resolve("secret.txt"),
                "should-not-be-served".getBytes(StandardCharsets.UTF_8));

        Path linuxDir = Files.createDirectories(tempDir.resolve("linux-x64"));
        Files.write(linuxDir.resolve("latest-linux.yml"),
                "version: 0.1.0\npath: tpcowork-0.1.0-linux-x64.deb\nsha512: abc\n".getBytes(StandardCharsets.UTF_8));

        mvc = MockMvcBuilders.standaloneSetup(new DesktopUpdatesController(tempDir.toString())).build();
    }

    @Test
    void servesManifestsWithNoStoreHeadersAndYamlContentType() throws Exception {
        mvc.perform(get("/api/updates/win-x64/nightly.yml"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith("text/yaml"))
                .andExpect(content().string(containsString("version: 0.1.0-rc.73")));

        mvc.perform(get("/api/updates/linux-x64/latest-linux.yml"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("tpcowork-0.1.0-linux-x64.deb")));
    }

    @Test
    void servesInstallerBinaryArtifacts() throws Exception {
        mvc.perform(get("/api/updates/win-x64/tpcowork-0.1.0-rc.73-win-x64-unsigned.exe"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
                .andExpect(content().bytes(new byte[]{0x4d, 0x5a, 0x01, 0x02}));
    }

    @Test
    void rejectsUnknownTargetsInvalidExtensionsTraversalAndMissingFiles() throws Exception {
        mvc.perform(get("/api/updates/unknown-os/nightly.yml")).andExpect(status().isNotFound());
        mvc.perform(get("/api/updates/win-x64/secret.txt")).andExpect(status().isNotFound());
        mvc.perform(get("/api/updates/win-x64/..nightly.yml")).andExpect(status().isNotFound());
        mvc.perform(get("/api/updates/win-x64/missing.yml")).andExpect(status().isNotFound());
    }
}
