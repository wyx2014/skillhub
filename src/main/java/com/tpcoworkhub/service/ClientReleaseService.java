package com.tpcoworkhub.service;

import com.tpcoworkhub.common.ClientReleaseSemver;
import com.tpcoworkhub.dto.ClientReleaseDto.ChunkUploadResponse;
import com.tpcoworkhub.dto.ClientReleaseDto.ClientReleaseCheckResponse;
import com.tpcoworkhub.dto.ClientReleaseDto.ClientReleaseInfo;
import com.tpcoworkhub.dto.ClientReleaseDto.GrayUserView;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseAdminDetail;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseAdminItem;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleasePageView;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleasePublishRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseUpdateRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.ReleaseUserPageView;
import com.tpcoworkhub.dto.ClientReleaseDto.UploadCompleteRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.UploadInitRequest;
import com.tpcoworkhub.dto.ClientReleaseDto.UploadInitResponse;
import com.tpcoworkhub.service.ClientReleaseRepository.ReleaseRow;
import com.tpcoworkhub.service.ClientReleaseRepository.UserRow;
import com.tpcoworkhub.service.ClientReleaseStorageService.AssembledPackage;
import com.tpcoworkhub.service.ClientReleaseStorageService.StorageException;
import com.tpcoworkhub.service.ClientReleaseStorageService.UploadSession;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates desktop client release publishing, gray rollout, SemVer update resolution,
 * download authorization, and per-(platform, arch) retention pruning.
 */
@Service
public class ClientReleaseService {

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_GRAY = "gray";
    public static final String STATUS_PUBLISHED = "published";
    public static final String STATUS_ARCHIVED = "archived";
    public static final String STATUS_PURGED = "purged";
    public static final String STATUS_WITHDRAWN = "withdrawn";

    public static final String PUBLISH_MODE_GRAY = "gray";
    public static final String PUBLISH_MODE_ALL = "all";

    private static final int MAX_RELEASE_NOTES_LENGTH = 20000;
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_USER_QUERY_LENGTH = 200;
    public static final int DEFAULT_FORCE_UPDATE_MAX_LAG = 3;

    private final ClientReleaseRepository repository;
    private final ClientReleaseStorageService storage;
    private final int maxRetainedPerTarget;
    private final int forceUpdateMaxLag;
    private final Clock clock;
    private final ConcurrentHashMap<String, Object> targetLocks = new ConcurrentHashMap<>();

    @Autowired
    public ClientReleaseService(
            ClientReleaseRepository repository,
            ClientReleaseStorageService storage,
            @Value("${tpcoworkhub.releases.max-retained-per-target:5}") int maxRetainedPerTarget,
            @Value("${tpcoworkhub.releases.force-update-max-lag:3}") int forceUpdateMaxLag) {
        this(repository, storage, maxRetainedPerTarget, forceUpdateMaxLag, Clock.systemUTC());
    }

    public ClientReleaseService(
            ClientReleaseRepository repository,
            ClientReleaseStorageService storage,
            int maxRetainedPerTarget,
            Clock clock) {
        this(repository, storage, maxRetainedPerTarget, DEFAULT_FORCE_UPDATE_MAX_LAG, clock);
    }

    public ClientReleaseService(
            ClientReleaseRepository repository,
            ClientReleaseStorageService storage,
            int maxRetainedPerTarget,
            int forceUpdateMaxLag,
            Clock clock) {
        if (maxRetainedPerTarget <= 0) {
            throw new IllegalArgumentException("max-retained-per-target must be positive");
        }
        if (forceUpdateMaxLag <= 0) {
            throw new IllegalArgumentException("force-update-max-lag must be positive");
        }
        this.repository = repository;
        this.storage = storage;
        this.maxRetainedPerTarget = maxRetainedPerTarget;
        this.forceUpdateMaxLag = forceUpdateMaxLag;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) {
            super(message);
        }
    }

    public static class ConflictException extends RuntimeException {
        public ConflictException(String message) {
            super(message);
        }
    }

    public static class ForbiddenException extends RuntimeException {
        public ForbiddenException(String message) {
            super(message);
        }
    }

    @Data
    @AllArgsConstructor
    public static class DownloadTarget {
        private ReleaseRow release;
        private Path filePath;
        private long fileSize;
    }

    public UploadInitResponse initUpload(UploadInitRequest request, String adminUsername) throws IOException {
        if (request == null) {
            throw new IllegalArgumentException("请求参数不能为空");
        }
        long fileSize = request.getFileSize() == null ? -1L : request.getFileSize().longValue();
        UploadSession session = storage.initUpload(
                request.getPlatform(),
                request.getArch(),
                request.getFileName(),
                fileSize,
                adminUsername);
        return new UploadInitResponse(
                session.getUploadId(),
                session.getChunkSize(),
                session.getTotalChunks(),
                session.getFileName(),
                session.getPlatform(),
                session.getArch(),
                session.getExpectedFileSize());
    }

    public ChunkUploadResponse uploadChunk(String uploadId, int index, InputStream body, long contentLength)
            throws IOException {
        long written = storage.saveChunk(uploadId, index, body, contentLength);
        return new ChunkUploadResponse(uploadId, index, written);
    }

    @Transactional
    public ReleaseAdminDetail completeUpload(String uploadId, UploadCompleteRequest request, String adminUsername)
            throws IOException {
        if (request == null) {
            throw new IllegalArgumentException("请求参数不能为空");
        }
        UploadSession session = storage.loadUploadSession(uploadId);
        String version = request.getVersion() == null ? "" : request.getVersion().trim();
        ClientReleaseSemver.validate(version);
        String releaseNotes = normalizeReleaseNotes(request.getReleaseNotes());

        synchronized (lockForTarget(session.getPlatform(), session.getArch())) {
            if (repository.findByTargetAndVersion(session.getPlatform(), session.getArch(), version) != null) {
                throw new ConflictException("该平台架构下已存在版本号 " + version);
            }
            String releaseId = UUID.randomUUID().toString();
            AssembledPackage assembled = storage.assembleUpload(uploadId, releaseId, request.getTotalChunks());
            long now = clock.millis();
            ReleaseRow row = new ReleaseRow(
                    releaseId,
                    session.getPlatform(),
                    session.getArch(),
                    version,
                    releaseNotes,
                    session.getFileName(),
                    assembled.getStoragePath(),
                    assembled.getFileSize(),
                    assembled.getSha256(),
                    STATUS_DRAFT,
                    null,
                    truncateCreatedBy(adminUsername),
                    now,
                    now);
            try {
                repository.insertRelease(row);
            } catch (DuplicateKeyException e) {
                storage.deletePackageQuietly(assembled.getStoragePath());
                throw new ConflictException("该平台架构下已存在版本号 " + version);
            } catch (RuntimeException e) {
                storage.deletePackageQuietly(assembled.getStoragePath());
                throw e;
            }
            storage.deleteUploadSessionQuietly(uploadId);
            pruneExcessReleases(session.getPlatform(), session.getArch(), releaseId);
            return buildDetail(row, Collections.<UserRow>emptyList());
        }
    }

    public ReleasePageView listReleases(String platform, String arch, Integer pageParam, Integer sizeParam) {
        String normalizedPlatform = normalizeOptionalPlatform(platform);
        String normalizedArch = normalizeOptionalArch(arch);
        int size = clampPageSize(sizeParam);
        int page = pageParam == null || pageParam.intValue() < 1 ? 1 : pageParam.intValue();
        long total = repository.countReleases(normalizedPlatform, normalizedArch);
        int totalPages = total == 0L ? 1 : (int) ((total + size - 1L) / size);
        int effectivePage = Math.min(page, totalPages);
        int offset = (effectivePage - 1) * size;

        List<ReleaseRow> rows = total == 0L
                ? Collections.<ReleaseRow>emptyList()
                : repository.listReleasesPage(normalizedPlatform, normalizedArch, size, offset);
        List<String> releaseIds = new ArrayList<>(rows.size());
        for (ReleaseRow row : rows) {
            releaseIds.add(row.getId());
        }
        Map<String, Integer> grayCounts = repository.countGrayUsersByReleaseIds(releaseIds);
        List<ReleaseAdminItem> items = new ArrayList<>(rows.size());
        for (ReleaseRow row : rows) {
            Integer cnt = grayCounts.get(row.getId());
            items.add(toAdminItem(row, cnt == null ? 0 : cnt.intValue()));
        }
        return new ReleasePageView(items, total, effectivePage, size, totalPages);
    }

    public ReleaseAdminDetail getReleaseDetail(String id) {
        ReleaseRow row = requireNonPurgedRelease(id);
        return buildDetail(row, repository.listGrayUsers(id));
    }

    @Transactional
    public ReleaseAdminDetail updateRelease(String id, ReleaseUpdateRequest request) {
        if (request == null || (request.getReleaseNotes() == null && request.getGrayUserIds() == null)) {
            throw new IllegalArgumentException("请提供需要更新的发行说明或灰度用户名单");
        }
        ReleaseRow row = requireRelease(id);
        if (STATUS_PURGED.equals(row.getStatus())) {
            throw new IllegalArgumentException("已清理的历史版本不支持编辑");
        }
        long now = clock.millis();

        if (request.getGrayUserIds() != null) {
            List<String> normalizedIds = validateAndNormalizeGrayUsers(request.getGrayUserIds());
            if (STATUS_GRAY.equals(row.getStatus()) && normalizedIds.isEmpty()) {
                throw new IllegalArgumentException("灰度发布中的版本至少保留 1 位测试用户");
            }
            repository.replaceGrayUsers(id, normalizedIds, now);
            row.setUpdatedAt(now);
        }
        if (request.getReleaseNotes() != null) {
            String notes = normalizeReleaseNotes(request.getReleaseNotes());
            repository.updateReleaseNotes(id, notes, now);
            row.setReleaseNotes(notes);
            row.setUpdatedAt(now);
        } else {
            repository.updateReleaseNotes(id, row.getReleaseNotes(), now);
        }
        return buildDetail(row, repository.listGrayUsers(id));
    }

    @Transactional
    public ReleaseAdminDetail publishRelease(String id, ReleasePublishRequest request) {
        if (request == null || request.getMode() == null || request.getMode().trim().isEmpty()) {
            throw new IllegalArgumentException("发布模式 mode 不能为空，仅支持 gray 或 all");
        }
        String mode = request.getMode().trim().toLowerCase(Locale.ROOT);
        if (!PUBLISH_MODE_GRAY.equals(mode) && !PUBLISH_MODE_ALL.equals(mode)) {
            throw new IllegalArgumentException("发布模式 mode 仅支持 gray 或 all");
        }

        ReleaseRow initial = requireRelease(id);
        if (STATUS_PURGED.equals(initial.getStatus())) {
            throw new IllegalArgumentException("已清理的历史版本不支持发布");
        }
        synchronized (lockForTarget(initial.getPlatform(), initial.getArch())) {
            ReleaseRow row = requireRelease(id);
            if (STATUS_PURGED.equals(row.getStatus())) {
                throw new IllegalArgumentException("已清理的历史版本不支持发布");
            }
            Path diskFile = storage.resolveSafePath(row.getStoragePath());
            if (!Files.isRegularFile(diskFile)) {
                throw new ConflictException("安装包文件缺失，无法发布该版本");
            }

            long now = clock.millis();
            if (PUBLISH_MODE_GRAY.equals(mode)) {
                if (request.getGrayUserIds() != null) {
                    List<String> normalizedIds = validateAndNormalizeGrayUsers(request.getGrayUserIds());
                    if (normalizedIds.isEmpty()) {
                        throw new IllegalArgumentException("灰度发布至少需要选择 1 位测试用户");
                    }
                    repository.replaceGrayUsers(id, normalizedIds, now);
                } else if (repository.countGrayUsers(id) <= 0) {
                    throw new IllegalArgumentException("灰度发布至少需要选择 1 位测试用户");
                }
                repository.updateReleaseStatus(id, STATUS_GRAY, Long.valueOf(now), now);
                row.setStatus(STATUS_GRAY);
                row.setPublishedAt(Long.valueOf(now));
                row.setUpdatedAt(now);
                return buildDetail(row, repository.listGrayUsers(id));
            }

            repository.archiveOtherPublished(row.getPlatform(), row.getArch(), id, now);
            repository.updateReleaseStatus(id, STATUS_PUBLISHED, Long.valueOf(now), now);
            row.setStatus(STATUS_PUBLISHED);
            row.setPublishedAt(Long.valueOf(now));
            row.setUpdatedAt(now);
            pruneExcessReleases(row.getPlatform(), row.getArch(), id);
            return buildDetail(row, repository.listGrayUsers(id));
        }
    }

    @Transactional
    public ReleaseAdminDetail withdrawRelease(String id) {
        ReleaseRow initial = requireRelease(id);
        if (STATUS_PURGED.equals(initial.getStatus())) {
            throw new IllegalArgumentException("已清理的历史版本不支持撤回");
        }
        synchronized (lockForTarget(initial.getPlatform(), initial.getArch())) {
            ReleaseRow row = requireRelease(id);
            if (STATUS_PURGED.equals(row.getStatus())) {
                throw new IllegalArgumentException("已清理的历史版本不支持撤回");
            }
            if (!isActiveStatus(row.getStatus())) {
                throw new IllegalArgumentException("仅已发布或灰度中的版本可执行撤回");
            }
            long now = clock.millis();
            repository.updateReleaseStatus(id, STATUS_WITHDRAWN, row.getPublishedAt(), now);
            row.setStatus(STATUS_WITHDRAWN);
            row.setUpdatedAt(now);
            return buildDetail(row, repository.listGrayUsers(id));
        }
    }

    @Transactional
    public void deleteRelease(String id) {
        ReleaseRow initial = requireNonPurgedRelease(id);
        String storagePathToDelete;
        synchronized (lockForTarget(initial.getPlatform(), initial.getArch())) {
            ReleaseRow row = requireNonPurgedRelease(id);
            if (isActiveStatus(row.getStatus())) {
                throw new ConflictException("生效中的版本不能直接删除，请先撤回");
            }
            repository.deleteGrayUsersByReleaseId(id);
            repository.deleteRelease(id);
            storagePathToDelete = row.getStoragePath();
        }
        storage.deletePackageQuietly(storagePathToDelete);
    }

    public ReleaseUserPageView listUsersPage(String rawQuery, Integer pageParam, Integer pageSizeParam) {
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.length() > MAX_USER_QUERY_LENGTH) {
            query = query.substring(0, MAX_USER_QUERY_LENGTH);
        }
        int pageSize = clampPageSize(pageSizeParam);
        int page = pageParam == null || pageParam.intValue() < 1 ? 1 : pageParam.intValue();
        long total = repository.countUsers(query);
        int totalPages = total == 0L ? 1 : (int) ((total + pageSize - 1L) / pageSize);
        int effectivePage = Math.min(page, totalPages);
        int offset = (effectivePage - 1) * pageSize;

        List<UserRow> rows = total == 0L
                ? Collections.<UserRow>emptyList()
                : repository.listUsersPage(query, pageSize, offset);
        List<GrayUserView> items = new ArrayList<>(rows.size());
        for (UserRow u : rows) {
            items.add(toGrayUserView(u));
        }
        return new ReleaseUserPageView(items, total, effectivePage, pageSize, totalPages);
    }

    public ClientReleaseCheckResponse checkUpdate(String platform, String arch, String currentVersion, String userId) {
        String normalizedPlatform = ClientReleaseStorageService.normalizePlatform(platform);
        String normalizedArch = ClientReleaseStorageService.normalizeArch(arch);
        String normalizedVersion = ClientReleaseSemver.normalizeClientVersion(currentVersion);

        List<ReleaseRow> candidates = repository.listActiveCandidatesForUser(normalizedPlatform, normalizedArch, userId);
        ReleaseRow best = null;
        for (ReleaseRow candidate : candidates) {
            if (!ClientReleaseSemver.isValid(candidate.getVersion())) {
                continue;
            }
            if (ClientReleaseSemver.compare(candidate.getVersion(), normalizedVersion) <= 0) {
                continue;
            }
            if (best == null || ClientReleaseSemver.compare(candidate.getVersion(), best.getVersion()) > 0) {
                best = candidate;
            }
        }
        if (best == null) {
            return new ClientReleaseCheckResponse(false, null, false, 0);
        }
        boolean isGray = STATUS_GRAY.equals(best.getStatus());
        int versionsBehind = calculateVersionsBehind(normalizedPlatform, normalizedArch, normalizedVersion);
        boolean forceUpdate = !isGray && versionsBehind > forceUpdateMaxLag;
        return new ClientReleaseCheckResponse(
                true,
                new ClientReleaseInfo(
                        best.getId(),
                        best.getVersion(),
                        best.getPlatform(),
                        best.getArch(),
                        best.getFileName(),
                        best.getFileSize(),
                        best.getSha256(),
                        best.getReleaseNotes() == null ? "" : best.getReleaseNotes(),
                        best.getPublishedAt(),
                        isGray),
                forceUpdate,
                versionsBehind);
    }

    /**
     * Counts deduplicated official releases ({@code published}, {@code archived}, or {@code purged} with non-null
     * {@code published_at}) for {@code (platform, arch)} whose SemVer precedence is strictly greater than
     * {@code normalizedCurrentVersion}. Never counts {@code draft}, {@code withdrawn}, or {@code gray}.
     */
    private int calculateVersionsBehind(String platform, String arch, String normalizedCurrentVersion) {
        List<String> officialVersions = repository.listOfficialVersionsByTarget(platform, arch);
        if (officialVersions == null || officialVersions.isEmpty()) {
            return 0;
        }
        Set<String> distinctOfficialAhead = new HashSet<>();
        for (String version : officialVersions) {
            if (!ClientReleaseSemver.isValid(version)) {
                continue;
            }
            if (ClientReleaseSemver.compare(version, normalizedCurrentVersion) <= 0) {
                continue;
            }
            distinctOfficialAhead.add(ClientReleaseSemver.canonicalPrecedence(version));
        }
        return distinctOfficialAhead.size();
    }

    public DownloadTarget resolveDownloadForUser(String releaseId, String userId) throws IOException {
        ReleaseRow row = requireRelease(releaseId);
        if (STATUS_PURGED.equals(row.getStatus())) {
            throw new NotFoundException("安装包已自动清理");
        }
        boolean allowed = STATUS_PUBLISHED.equals(row.getStatus())
                || (STATUS_GRAY.equals(row.getStatus()) && repository.isGrayUser(releaseId, userId));
        if (!allowed) {
            throw new ForbiddenException("无权下载该版本安装包");
        }
        Path path;
        try {
            path = storage.resolveSafePath(row.getStoragePath());
        } catch (StorageException e) {
            throw new NotFoundException("安装包文件不存在");
        }
        if (!Files.isRegularFile(path)) {
            throw new NotFoundException("安装包文件不存在");
        }
        return new DownloadTarget(row, path, Files.size(path));
    }

    /**
     * Retains at most {@code maxRetainedPerTarget} package-bearing releases ({@code status <> 'purged'}) per
     * (platform, arch) ordered by created_at DESC. Active releases (published / gray) and {@code protectedReleaseId}
     * are never auto-pruned. Among inactive releases, {@code draft} and {@code withdrawn} are deleted completely
     * before older {@code archived} official releases; pruned {@code archived} releases have their disk package and
     * gray list removed while transitioning DB {@code status} to {@code purged} so official history remains accurate.
     */
    private void pruneExcessReleases(String platform, String arch, String protectedReleaseId) {
        List<ReleaseRow> retained = repository.listRetainedByTargetOrderedByCreatedDesc(platform, arch);
        int excess = retained.size() - maxRetainedPerTarget;
        if (excess <= 0) {
            return;
        }
        List<String> pathsToDelete = new ArrayList<>();
        int handled = pruneInactivePass(retained, protectedReleaseId, false, excess, pathsToDelete);
        if (handled < excess) {
            pruneInactivePass(retained, protectedReleaseId, true, excess - handled, pathsToDelete);
        }
        for (String storagePath : pathsToDelete) {
            storage.deletePackageQuietly(storagePath);
        }
    }

    private int pruneInactivePass(
            List<ReleaseRow> orderedDesc,
            String protectedReleaseId,
            boolean archivedPass,
            int limit,
            List<String> pathsToDelete) {
        int handled = 0;
        long now = clock.millis();
        for (int i = orderedDesc.size() - 1; i >= 0 && handled < limit; i--) {
            ReleaseRow candidate = orderedDesc.get(i);
            String status = candidate.getStatus();
            if (isActiveStatus(status) || STATUS_PURGED.equals(status)) {
                continue;
            }
            if (protectedReleaseId != null && protectedReleaseId.equals(candidate.getId())) {
                continue;
            }
            boolean isArchived = STATUS_ARCHIVED.equals(status);
            if (isArchived != archivedPass) {
                continue;
            }
            repository.deleteGrayUsersByReleaseId(candidate.getId());
            if (archivedPass) {
                repository.updateReleaseStatus(candidate.getId(), STATUS_PURGED, candidate.getPublishedAt(), now);
                pathsToDelete.add(candidate.getStoragePath());
                handled++;
            } else if (repository.deleteRelease(candidate.getId())) {
                pathsToDelete.add(candidate.getStoragePath());
                handled++;
            }
        }
        return handled;
    }

    private List<String> validateAndNormalizeGrayUsers(List<String> rawIds) {
        LinkedHashSet<String> dedup = new LinkedHashSet<>();
        for (String raw : rawIds) {
            if (raw == null || raw.trim().isEmpty()) {
                throw new IllegalArgumentException("灰度用户 ID 不能为空");
            }
            dedup.add(raw.trim());
        }
        if (dedup.isEmpty()) {
            return Collections.emptyList();
        }
        List<UserRow> found = repository.findUsersByIds(dedup);
        Set<String> foundIds = new HashSet<>(found.size());
        for (UserRow u : found) {
            foundIds.add(u.getId());
        }
        for (String id : dedup) {
            if (!foundIds.contains(id)) {
                throw new IllegalArgumentException("存在无效的灰度用户 ID：" + id);
            }
        }
        return new ArrayList<>(dedup);
    }

    private ReleaseRow requireRelease(String id) {
        if (id == null || id.trim().isEmpty()) {
            throw new NotFoundException("版本不存在");
        }
        ReleaseRow row = repository.findById(id.trim());
        if (row == null) {
            throw new NotFoundException("版本不存在");
        }
        return row;
    }

    private ReleaseRow requireNonPurgedRelease(String id) {
        ReleaseRow row = requireRelease(id);
        if (STATUS_PURGED.equals(row.getStatus())) {
            throw new NotFoundException("版本不存在或安装包已清理");
        }
        return row;
    }

    private Object lockForTarget(String platform, String arch) {
        String key = platform + ":" + arch;
        Object existing = targetLocks.get(key);
        if (existing != null) {
            return existing;
        }
        Object created = new Object();
        Object raced = targetLocks.putIfAbsent(key, created);
        return raced != null ? raced : created;
    }

    private static boolean isActiveStatus(String status) {
        return STATUS_PUBLISHED.equals(status) || STATUS_GRAY.equals(status);
    }

    private static String normalizeOptionalPlatform(String raw) {
        if (raw == null || raw.trim().isEmpty() || "all".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        return ClientReleaseStorageService.normalizePlatform(raw);
    }

    private static String normalizeOptionalArch(String raw) {
        if (raw == null || raw.trim().isEmpty() || "all".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        return ClientReleaseStorageService.normalizeArch(raw);
    }

    private static String normalizeReleaseNotes(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_RELEASE_NOTES_LENGTH) {
            throw new IllegalArgumentException("发行说明长度不能超过 " + MAX_RELEASE_NOTES_LENGTH + " 字符");
        }
        return trimmed;
    }

    private static String truncateCreatedBy(String username) {
        if (username == null) {
            return null;
        }
        String trimmed = username.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    private static int clampPageSize(Integer raw) {
        if (raw == null || raw.intValue() <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(raw.intValue(), MAX_PAGE_SIZE);
    }

    private static ReleaseAdminItem toAdminItem(ReleaseRow row, int grayUserCount) {
        return new ReleaseAdminItem(
                row.getId(),
                row.getPlatform(),
                row.getArch(),
                row.getVersion(),
                row.getReleaseNotes() == null ? "" : row.getReleaseNotes(),
                row.getFileName(),
                row.getFileSize(),
                row.getSha256(),
                row.getStatus(),
                row.getPublishedAt(),
                row.getCreatedBy(),
                row.getCreatedAt(),
                row.getUpdatedAt(),
                grayUserCount);
    }

    private static ReleaseAdminDetail buildDetail(ReleaseRow row, List<UserRow> grayUsers) {
        List<GrayUserView> userViews = new ArrayList<>(grayUsers.size());
        List<String> userIds = new ArrayList<>(grayUsers.size());
        for (UserRow u : grayUsers) {
            userViews.add(toGrayUserView(u));
            userIds.add(u.getId());
        }
        return new ReleaseAdminDetail(
                row.getId(),
                row.getPlatform(),
                row.getArch(),
                row.getVersion(),
                row.getReleaseNotes() == null ? "" : row.getReleaseNotes(),
                row.getFileName(),
                row.getFileSize(),
                row.getSha256(),
                row.getStatus(),
                row.getPublishedAt(),
                row.getCreatedBy(),
                row.getCreatedAt(),
                row.getUpdatedAt(),
                userViews.size(),
                userIds,
                userViews);
    }

    private static GrayUserView toGrayUserView(UserRow u) {
        return new GrayUserView(
                u.getId(),
                u.getUsername(),
                u.getDisplayName() == null ? "" : u.getDisplayName(),
                u.getDepartment() == null ? "" : u.getDepartment(),
                u.getRole() == null ? "user" : u.getRole());
    }
}
