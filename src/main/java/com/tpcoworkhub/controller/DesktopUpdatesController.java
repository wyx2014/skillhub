package com.tpcoworkhub.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Serves desktop auto-update manifests and installer artifacts for electron-updater and LinuxDebUpdater.
 * Files are read from {@code <storage-dir>/<target>/<filename>} without requiring bearer authentication.
 */
@RestController
@RequestMapping("/api/updates")
public class DesktopUpdatesController {

    private static final Set<String> ALLOWED_TARGETS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList("win-x64", "linux-x64", "darwin-arm64", "darwin-x64")
    ));

    private static final Set<String> ALLOWED_EXTENSIONS = Collections.unmodifiableSet(new HashSet<>(
            Arrays.asList(".yml", ".yaml", ".json", ".exe", ".blockmap", ".deb", ".dmg", ".zip", ".sha256")
    ));

    private static final Pattern SAFE_FILENAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,254}$");

    private final Path storageRoot;

    public DesktopUpdatesController(
            @Value("${tpcoworkhub.updates.storage-dir:./data/updates}") String storageDir) {
        this.storageRoot = Paths.get(storageDir).toAbsolutePath().normalize();
    }

    @GetMapping("/{target}/{filename:.+}")
    public ResponseEntity<Resource> download(
            @PathVariable("target") String target,
            @PathVariable("filename") String filename) {
        if (!ALLOWED_TARGETS.contains(target) || !isAllowedFilename(filename)) {
            return ResponseEntity.notFound().build();
        }
        Path targetDir = storageRoot.resolve(target).normalize();
        if (!targetDir.startsWith(storageRoot)) {
            return ResponseEntity.notFound().build();
        }
        Path file = targetDir.resolve(filename).normalize();
        if (!file.startsWith(targetDir) || Files.isSymbolicLink(file) || !Files.isRegularFile(file)) {
            return ResponseEntity.notFound().build();
        }

        String lower = filename.toLowerCase(Locale.ROOT);
        boolean isManifest = lower.endsWith(".yml") || lower.endsWith(".yaml") || lower.endsWith(".json");
        MediaType contentType = resolveMediaType(lower);
        CacheControl cacheControl = isManifest
                ? CacheControl.noStore().mustRevalidate()
                : CacheControl.maxAge(1, TimeUnit.HOURS).cachePublic();

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(contentType)
                .cacheControl(cacheControl);
        if (isManifest) {
            builder.header(HttpHeaders.PRAGMA, "no-cache");
        }
        return builder.body(new FileSystemResource(file));
    }

    private static boolean isAllowedFilename(String filename) {
        if (filename == null || filename.contains("..") || !SAFE_FILENAME.matcher(filename).matches()) {
            return false;
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String ext : ALLOWED_EXTENSIONS) {
            if (lower.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static MediaType resolveMediaType(String lowerFilename) {
        if (lowerFilename.endsWith(".yml") || lowerFilename.endsWith(".yaml")) {
            return MediaType.parseMediaType("text/yaml;charset=UTF-8");
        }
        if (lowerFilename.endsWith(".json")) {
            return MediaType.APPLICATION_JSON;
        }
        if (lowerFilename.endsWith(".sha256")) {
            return MediaType.TEXT_PLAIN;
        }
        return MediaType.APPLICATION_OCTET_STREAM;
    }
}
