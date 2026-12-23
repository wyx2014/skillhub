package com.tpcoworkhub.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.SkillVersionFile;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.common.SkillFrontmatter;
import com.tpcoworkhub.common.SkillVersionNumber;
import com.tpcoworkhub.mapper.SkillVersionFileMapper;
import com.tpcoworkhub.mapper.SkillVersionMapper;
import com.tpcoworkhub.mapper.SkillsMapper;
import com.tpcoworkhub.mapper.UsersMapper;
import com.tpcoworkhub.security.ScanReport;
import com.tpcoworkhub.security.SecurityFinding;
import com.tpcoworkhub.security.Severity;
import com.tpcoworkhub.security.SkillSecurityScanner;
import com.tpcoworkhub.service.SkillsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class SkillsServiceImpl extends ServiceImpl<SkillsMapper, Skills> implements SkillsService {
    private static final long MAX_FILE_BYTES = 1024L * 1024L;
    private static final long MAX_TOTAL_BYTES = 10L * 1024L * 1024L;
    private static final int MAX_FILE_COUNT = 200;
    private static final String CANONICAL_README_PATH = "SKILL.md";
    private static final String TOOLBOX_MANIFEST_PATH = "toolbox.json";
    private static final String INSTALL_MARKER_NAME = ".toolbox-install.json";
    private static final Pattern RESOURCE_LINK_PATTERN =
            Pattern.compile("\\]\\(((?:scripts|references|assets)/[^)\\s]+)\\)");

    @Autowired
    private SkillVersionMapper skillVersionMapper;

    @Autowired
    private SkillVersionFileMapper skillVersionFileMapper;

    @Autowired
    private UsersMapper usersMapper;

    @Autowired
    private SkillSecurityScanner securityScanner;

    public static final int DEFAULT_POPULAR_CACHE_TTL_SECONDS = 60;

    /** Publishing is rejected when any finding is at or above this severity; "none" disables blocking. */
    @Value("${tpcoworkhub.security-scan.block-severity:critical}")
    private String blockSeverity = "critical";

    /** TTL for the shared public Top-50 popular skills snapshot; 0 disables caching. */
    @Value("${tpcoworkhub.skills.popular-cache-ttl-seconds:" + DEFAULT_POPULAR_CACHE_TTL_SECONDS + "}")
    private int popularCacheTtlSeconds = DEFAULT_POPULAR_CACHE_TTL_SECONDS;

    private Clock clock = Clock.systemUTC();
    private final Object popularCacheLock = new Object();
    private final AtomicLong popularCacheGeneration = new AtomicLong(0L);
    private volatile CachedPopularSnapshot popularCache;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public PopularSkillsResponse listPopularSkills(int limit) {
        int normalizedLimit = limit <= 0 ? DEFAULT_POPULAR_LIMIT : Math.min(limit, MAX_POPULAR_LIMIT);
        long ttlMs = popularCacheTtlSeconds <= 0 ? 0L : popularCacheTtlSeconds * 1000L;
        long now = clock.millis();
        if (ttlMs > 0L) {
            CachedPopularSnapshot cached = popularCache;
            if (isPopularSnapshotFresh(cached, now, ttlMs)) {
                return slicePopular(cached.items, normalizedLimit);
            }
        }
        synchronized (popularCacheLock) {
            long lockedNow = clock.millis();
            if (ttlMs > 0L) {
                CachedPopularSnapshot cached = popularCache;
                if (isPopularSnapshotFresh(cached, lockedNow, ttlMs)) {
                    return slicePopular(cached.items, normalizedLimit);
                }
            }
            long generationBeforeLoad = popularCacheGeneration.get();
            List<PopularSkillItem> snapshot = loadPopularSnapshotItems();
            if (ttlMs > 0L && popularCacheGeneration.get() == generationBeforeLoad) {
                popularCache = new CachedPopularSnapshot(clock.millis(), snapshot);
            }
            return slicePopular(snapshot, normalizedLimit);
        }
    }

    @Override
    public void invalidatePopularCache() {
        bumpAndEvictPopularCache();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    bumpAndEvictPopularCache();
                }
            });
        }
    }

    private void bumpAndEvictPopularCache() {
        popularCacheGeneration.incrementAndGet();
        popularCache = null;
    }

    private static boolean isPopularSnapshotFresh(CachedPopularSnapshot snapshot, long nowMs, long ttlMs) {
        if (snapshot == null) {
            return false;
        }
        long ageMs = nowMs - snapshot.loadedAtMs;
        return ageMs >= 0L && ageMs < ttlMs;
    }

    private static PopularSkillsResponse slicePopular(List<PopularSkillItem> snapshot, int limit) {
        if (snapshot == null || snapshot.isEmpty()) {
            return new PopularSkillsResponse(Collections.<PopularSkillItem>emptyList());
        }
        int end = Math.min(limit, snapshot.size());
        return new PopularSkillsResponse(Collections.unmodifiableList(new ArrayList<>(snapshot.subList(0, end))));
    }

    private List<PopularSkillItem> loadPopularSnapshotItems() {
        QueryWrapper<Skills> query = new QueryWrapper<Skills>()
                .select("id", "owner_user_id", "slug", "skill_name", "display_name", "name",
                        "summary", "description", "category", "tags", "version", "latest_version_id",
                        "download_count", "safety_level", "visibility", "approval_status",
                        "updated_at", "deleted_at")
                .isNull("deleted_at")
                .eq("visibility", "public")
                .eq("approval_status", "approved")
                .isNotNull("latest_version_id")
                .ne("latest_version_id", "")
                .last("ORDER BY COALESCE(download_count, 0) DESC, updated_at DESC, id ASC LIMIT " + MAX_POPULAR_LIMIT);
        List<Skills> rawSkills = list(query);
        if (rawSkills == null || rawSkills.isEmpty()) {
            return Collections.emptyList();
        }
        List<Skills> eligible = new ArrayList<>(Math.min(rawSkills.size(), MAX_POPULAR_LIMIT));
        for (Skills s : rawSkills) {
            if (s == null || s.getDeletedAt() != null) {
                continue;
            }
            if (!"public".equals(s.getVisibility()) || !"approved".equals(s.getApprovalStatus())) {
                continue;
            }
            if (trimToNull(s.getLatestVersionId()) == null) {
                continue;
            }
            eligible.add(s);
        }
        if (eligible.isEmpty()) {
            return Collections.emptyList();
        }
        Collections.sort(eligible, new Comparator<Skills>() {
            @Override
            public int compare(Skills a, Skills b) {
                int byDownloads = Long.compare(nonNegativeDownloadCount(b), nonNegativeDownloadCount(a));
                if (byDownloads != 0) {
                    return byDownloads;
                }
                int byUpdated = Long.compare(nullToZero(b.getUpdatedAt()), nullToZero(a.getUpdatedAt()));
                if (byUpdated != 0) {
                    return byUpdated;
                }
                String idA = a.getId() == null ? "" : a.getId();
                String idB = b.getId() == null ? "" : b.getId();
                return idA.compareTo(idB);
            }
        });
        if (eligible.size() > MAX_POPULAR_LIMIT) {
            eligible = new ArrayList<>(eligible.subList(0, MAX_POPULAR_LIMIT));
        }

        Set<String> ownerIds = new LinkedHashSet<>();
        Set<String> versionIds = new LinkedHashSet<>();
        for (Skills s : eligible) {
            String ownerId = trimToNull(s.getOwnerUserId());
            if (ownerId != null) {
                ownerIds.add(ownerId);
            }
            String versionId = trimToNull(s.getLatestVersionId());
            if (versionId != null) {
                versionIds.add(versionId);
            }
        }

        Map<String, String> ownerHandles = new HashMap<>();
        if (!ownerIds.isEmpty() && usersMapper != null) {
            List<Users> owners = usersMapper.selectList(new QueryWrapper<Users>()
                    .select("id", "username")
                    .in("id", ownerIds));
            if (owners != null) {
                for (Users owner : owners) {
                    if (owner != null && trimToNull(owner.getId()) != null) {
                        ownerHandles.put(owner.getId().trim(), trimToNull(owner.getUsername()));
                    }
                }
            }
        }

        Map<String, String> versionsById = new HashMap<>();
        if (!versionIds.isEmpty() && skillVersionMapper != null) {
            List<SkillVersion> versionRows = skillVersionMapper.selectList(new QueryWrapper<SkillVersion>()
                    .select("id", "version")
                    .in("id", versionIds)
                    .isNull("deleted_at"));
            if (versionRows != null) {
                for (SkillVersion v : versionRows) {
                    if (v != null && trimToNull(v.getId()) != null && trimToNull(v.getVersion()) != null) {
                        versionsById.put(v.getId().trim(), v.getVersion().trim());
                    }
                }
            }
        }

        List<PopularSkillItem> items = new ArrayList<>(eligible.size());
        for (Skills s : eligible) {
            String slug = trimToNull(s.getSlug());
            String skillName = trimToNull(s.getSkillName());
            if (skillName == null) {
                skillName = slug;
            }
            String displayName = trimToNull(s.getDisplayName());
            if (displayName == null) {
                displayName = trimToNull(s.getName());
            }
            if (displayName == null) {
                displayName = slug;
            }
            String summary = trimToNull(s.getSummary());
            if (summary == null) {
                summary = trimToNull(s.getDescription());
            }
            if (summary == null) {
                summary = "";
            }
            String category = trimToNull(s.getCategory());
            List<String> categories = category == null
                    ? Collections.<String>emptyList()
                    : Collections.singletonList(category);
            List<String> tags = parseNonEmptyTags(s.getTags());
            String latestVersionId = trimToNull(s.getLatestVersionId());
            String resolvedVersion = latestVersionId != null ? versionsById.get(latestVersionId) : null;
            if (resolvedVersion == null) {
                resolvedVersion = trimToNull(s.getVersion());
            }
            String ownerId = trimToNull(s.getOwnerUserId());
            String ownerHandle = ownerId != null ? ownerHandles.get(ownerId) : null;
            items.add(new PopularSkillItem(
                    s.getId(),
                    slug,
                    skillName,
                    displayName,
                    summary,
                    summary,
                    categories,
                    tags,
                    resolvedVersion,
                    latestVersionId,
                    nonNegativeDownloadCount(s),
                    s.getSafetyLevel(),
                    "public",
                    "approved",
                    s.getUpdatedAt(),
                    ownerHandle));
        }
        return Collections.unmodifiableList(items);
    }

    private static long nonNegativeDownloadCount(Skills skill) {
        if (skill == null || skill.getDownloadCount() == null) {
            return 0L;
        }
        long value = skill.getDownloadCount().longValue();
        return value < 0L ? 0L : value;
    }

    private static List<String> parseNonEmptyTags(String rawTags) {
        if (rawTags == null || rawTags.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String[] parts = rawTags.split("[,，]");
        List<String> tags = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                tags.add(trimmed);
            }
        }
        return Collections.unmodifiableList(tags);
    }

    private static final class CachedPopularSnapshot {
        private final long loadedAtMs;
        private final List<PopularSkillItem> items;

        private CachedPopularSnapshot(long loadedAtMs, List<PopularSkillItem> items) {
            this.loadedAtMs = loadedAtMs;
            this.items = items;
        }
    }

    @Override
    public IPage<Skills> pageByOwnerUserId(String ownerUserId, Integer pageNum, Integer pageSize) {
        Page<Skills> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<Skills> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Skills::getOwnerUserId, ownerUserId)
                    .isNull(Skills::getDeletedAt)
                    .orderByDesc(Skills::getUpdatedAt);
        IPage<Skills> result = page(page, queryWrapper);
        if (result != null && result.getRecords() != null) {
            for (Skills skill : result.getRecords()) {
                resolveSkillName(skill);
            }
        }
        return result;
    }

    @Override
    public boolean addSkill(Skills skills) {
        boolean saved = save(skills);
        if (saved) {
            invalidatePopularCache();
        }
        return saved;
    }

    @Override
    public boolean updateSkill(Skills skills) {
        boolean updated = updateById(skills);
        if (updated) {
            invalidatePopularCache();
        }
        return updated;
    }

    @Override
    @Transactional
    public PublishResult publish(AuthUser user, PublishRequest request, MultipartFile[] files) {
        if (user == null) {
            throw new SecurityException("请先登录再发布技能");
        }
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("至少上传一个文件");
        }
        if (files.length > MAX_FILE_COUNT) {
            throw new IllegalArgumentException("文件数量不能超过 " + MAX_FILE_COUNT);
        }
        String targetSkillId = trimToNull(request.getSkillId());
        String targetOwnerHandle = trimToNull(request.getOwnerHandle());
        String slug = cleanSlug(request.getSlug());
        String displayName = trimToNull(request.getDisplayName());
        String version = trimToNull(request.getVersion());
        if (targetSkillId == null && slug == null) {
            throw new IllegalArgumentException("slug 不能为空");
        }
        if (displayName == null) {
            throw new IllegalArgumentException("名称不能为空");
        }
        if (version == null) {
            version = "1.0.0";
        }
        SkillVersionNumber.validate(version);
        if (displayName.length() > 128 || (slug != null && slug.length() > 128)) {
            throw new IllegalArgumentException("名称和标识符不能超过 128 个字符");
        }
        if ((request.getChangelog() != null && request.getChangelog().length() > 512)
                || (request.getSummary() != null && request.getSummary().length() > 512)) {
            throw new IllegalArgumentException("简介和更新日志不能超过 512 个字符");
        }
        if (request.getTags() != null && request.getTags().length() > 128) {
            throw new IllegalArgumentException("标签总长度不能超过 128 个字符");
        }

        List<PreparedFile> prepared = prepareFiles(files);

        // 同一发布者的发布串行化，并从数据库重新校验当前角色，避免使用过期的管理员令牌越权更新。
        Users publisher = usersMapper.selectOne(new LambdaQueryWrapper<Users>()
                .eq(Users::getId, user.getId()).last("FOR UPDATE"));
        if (publisher == null) {
            throw new SecurityException("当前账号不存在，请重新登录");
        }
        boolean publisherIsAdmin = "admin".equalsIgnoreCase(publisher.getRole());

        Skills skill;
        boolean creatingNewSkill = false;
        String previousVisibility = null;
        if (targetSkillId != null) {
            skill = getOne(new LambdaQueryWrapper<Skills>()
                    .eq(Skills::getId, targetSkillId)
                    .last("FOR UPDATE"), false);
            if (skill == null || skill.getDeletedAt() != null) {
                throw new IllegalArgumentException("技能不存在或已被删除");
            }
            boolean isOwner = user.getId().equals(skill.getOwnerUserId());
            if (!isOwner && !publisherIsAdmin) {
                throw new SecurityException("仅作者本人和管理员可以发布新版本");
            }
            if (targetOwnerHandle != null && skill.getOwnerUserId() != null) {
                Users existingOwner = usersMapper.selectById(skill.getOwnerUserId());
                if (existingOwner != null && !targetOwnerHandle.equals(existingOwner.getUsername())) {
                    throw new IllegalArgumentException("目标技能归属不匹配，请刷新页面后重试");
                }
            }
            if (slug != null && !slug.equals(skill.getSlug())) {
                throw new IllegalArgumentException("更新已有技能时不能修改技能标识符");
            }
            slug = skill.getSlug();
            previousVisibility = skill.getVisibility();
        } else if (targetOwnerHandle != null && !targetOwnerHandle.equals(user.getUsername())) {
            if (!publisherIsAdmin) {
                throw new SecurityException("仅作者本人和管理员可以发布新版本");
            }
            Users targetOwner = usersMapper.selectOne(new LambdaQueryWrapper<Users>()
                    .eq(Users::getUsername, targetOwnerHandle));
            if (targetOwner == null) {
                throw new IllegalArgumentException("技能不存在或已被删除");
            }
            skill = getByOwnerAndSlug(targetOwner.getId(), slug);
            if (skill == null) {
                throw new IllegalArgumentException("技能不存在或已被删除");
            }
            previousVisibility = skill.getVisibility();
        } else {
            skill = getByOwnerAndSlug(user.getId(), slug);
            if (skill != null) {
                previousVisibility = skill.getVisibility();
            } else {
                creatingNewSkill = true;
            }
        }

        if (!creatingNewSkill && request.isPreserveExistingFiles() && skill.getLatestVersionId() != null) {
            prepared = mergeWithPreviousVersionFiles(prepared, skill.getLatestVersionId());
        }

        // 在最终完整版本文件集合上执行桌面端契约校验与安全扫描，确保可直接下载安装。
        SkillFrontmatter.ParsedFrontmatter frontmatter = validatePreparedBundle(prepared);
        String readmePath = CANONICAL_README_PATH;
        String fingerprint = fingerprint(prepared);
        ScanReport scan = securityScanner.scan(contentMap(prepared));
        enforceScanPolicy(scan);

        String skillName = frontmatter.getName();
        String fallbackSummary = summarizeFrontmatterDescription(frontmatter.getDescription());
        String requestedVisibility = trimToNull(request.getVisibility());
        String targetVisibility = requestedVisibility != null
                ? requestedVisibility
                : (!creatingNewSkill && trimToNull(previousVisibility) != null ? previousVisibility.trim() : "private");
        if ("public".equalsIgnoreCase(targetVisibility)) {
            String previousSkillName = skill == null ? null : trimToNull(skill.getSkillName());
            boolean enteringPublic = creatingNewSkill || !"public".equalsIgnoreCase(previousVisibility);
            boolean renamedSkillName = !creatingNewSkill && previousSkillName != null && skillName != null
                    && !previousSkillName.equalsIgnoreCase(skillName);
            if (enteringPublic || renamedSkillName) {
                assertNoPublicSkillConflict(skill == null ? null : skill.getId(), slug, skillName, false);
            }
        }

        long now = System.currentTimeMillis();
        if (creatingNewSkill) {
            skill = new Skills();
            skill.setOwnerUserId(user.getId());
            skill.setSlug(slug);
            skill.setSkillName(skillName);
            skill.setName(displayName);
            skill.setDisplayName(displayName);
            skill.setDescription(defaultString(request.getSummary(), fallbackSummary));
            skill.setSummary(skill.getDescription());
            skill.setVisibility(targetVisibility);
            skill.setCategory(defaultString(request.getCategory(), "general"));
            skill.setTags(request.getTags());
            skill.setApprovalStatus(defaultString(request.getApprovalStatus(), "pending"));
            skill.setCreatedAt(now);
            skill.setUpdatedAt(now);
            save(skill);
        }

        SkillVersion duplicateVersion = getVersion(skill.getId(), version);
        if (duplicateVersion != null) {
            throw new IllegalArgumentException("版本 v" + version + " 已存在，请使用新的版本号；历史版本不可覆盖");
        }
        // 文件相同也可以发布新版本，版本号与文件指纹表达不同含义。
        // 已撤回的版本同样参与比较：版本号只增不减，撤回后也不能用更低的版本号“补位”。
        for (SkillVersion previous : skillVersionMapper.selectList(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skill.getId()))) {
            if (SkillVersionNumber.isValid(previous.getVersion())
                    && SkillVersionNumber.compare(version, previous.getVersion()) <= 0) {
                throw new IllegalArgumentException("新版本号必须高于已发布版本 v" + previous.getVersion());
            }
        }

        SkillVersion skillVersion = new SkillVersion();
        skillVersion.setSkillId(skill.getId());
        skillVersion.setVersion(version);
        skillVersion.setChangelog(defaultString(request.getChangelog(), ""));
        skillVersion.setFingerprint(fingerprint);
        skillVersion.setReadmePath(readmePath);
        skillVersion.setCreatedBy(user.getId());
        skillVersion.setCreatedAt(now);
        applyScan(skillVersion, scan);
        skillVersionMapper.insert(skillVersion);

        for (PreparedFile file : prepared) {
            SkillVersionFile row = new SkillVersionFile();
            row.setVersionId(skillVersion.getId());
            row.setPath(file.path);
            row.setSize((long) file.bytes.length);
            row.setSha256(file.sha256);
            row.setContentType(file.contentType);
            row.setContent(file.content);
            row.setCreatedAt(now);
            skillVersionFileMapper.insert(row);
        }

        skill.setSkillName(skillName);
        skill.setName(displayName);
        skill.setDisplayName(displayName);
        skill.setDescription(defaultString(request.getSummary(), fallbackSummary));
        skill.setSummary(skill.getDescription());
        skill.setVisibility(targetVisibility);
        skill.setCategory(defaultString(request.getCategory(), "general"));
        skill.setTags(request.getTags());
        // 重新发布版本时，重置为待审核
        skill.setApprovalStatus(defaultString(request.getApprovalStatus(), "pending"));
        skill.setRejectionReason("");
        skill.setLatestVersionId(skillVersion.getId());
        skill.setVersion(version);
        skill.setCurrentVersion((skill.getCurrentVersion() == null ? 0L : skill.getCurrentVersion()) + 1L);
        skill.setVersionTrackingEnabled(1L);
        copySafety(skillVersion, skill);
        skill.setUpdatedAt(now);
        updateById(skill);
        invalidatePopularCache();

        return new PublishResult("published", skill.getId(), skillVersion.getId(), fingerprint, prepared.size(),
                scan.getLevel(), scan.getScore(), skillName);
    }

    @Override
    public SkillDetail detail(AuthUser user, String id) {
        Skills skill = getOwnedSkill(user, id);
        resolveSkillName(skill);
        SkillVersion latest = skill.getLatestVersionId() == null ? null : skillVersionMapper.selectById(skill.getLatestVersionId());
        List<FileMeta> files = latest == null ? Collections.<FileMeta>emptyList() : fileMetas(latest.getId());
        return new SkillDetail(skill, latest, files);
    }

    @Override
    public List<SkillVersion> versions(AuthUser user, String skillId) {
        getOwnedSkill(user, skillId);
        LambdaQueryWrapper<SkillVersion> query = new LambdaQueryWrapper<>();
        query.eq(SkillVersion::getSkillId, skillId)
                .isNull(SkillVersion::getDeletedAt)
                .orderByDesc(SkillVersion::getCreatedAt);
        return skillVersionMapper.selectList(query);
    }

    @Override
    public FileContent fileContent(AuthUser user, String versionId, String path) {
        SkillVersion version = skillVersionMapper.selectById(versionId);
        if (version == null || version.getDeletedAt() != null) {
            throw new IllegalArgumentException("版本不存在");
        }
        getOwnedSkill(user, version.getSkillId());
        LambdaQueryWrapper<SkillVersionFile> query = new LambdaQueryWrapper<>();
        query.eq(SkillVersionFile::getVersionId, versionId).eq(SkillVersionFile::getPath, path);
        SkillVersionFile file = skillVersionFileMapper.selectOne(query);
        if (file == null) {
            throw new IllegalArgumentException("文件不存在");
        }
        return new FileContent(file.getPath(), file.getSize(), file.getSha256(), file.getContentType(), file.getContent());
    }

    @Override
    public boolean softDelete(AuthUser user, String id) {
        Skills skill = getById(id);
        if (skill == null || skill.getDeletedAt() != null) {
            throw new SecurityException("技能不存在或已被删除");
        }
        boolean isOwner = user != null && user.getId().equals(skill.getOwnerUserId());
        boolean isAdmin = isCurrentAdmin(user);
        if (!isOwner && !isAdmin) {
            throw new SecurityException("仅作者本人和管理员有权限删除此技能");
        }
        skill.setDeletedAt(System.currentTimeMillis());
        skill.setUpdatedAt(skill.getDeletedAt());
        boolean updated = updateById(skill);
        if (updated) {
            invalidatePopularCache();
        }
        return updated;
    }

    @Override
    public void repairSummaries() {
        List<Skills> allSkills = list();
        for (Skills s : allSkills) {
            if (s.getLatestVersionId() == null) continue;
            SkillVersion version = skillVersionMapper.selectById(s.getLatestVersionId());
            if (version == null) continue;

            LambdaQueryWrapper<SkillVersionFile> query = new LambdaQueryWrapper<>();
            query.eq(SkillVersionFile::getVersionId, version.getId());
            List<SkillVersionFile> dbFiles = skillVersionFileMapper.selectList(query);

            List<PreparedFile> prepared = new ArrayList<>();
            for (SkillVersionFile f : dbFiles) {
                prepared.add(new PreparedFile(f.getPath(), new byte[0], f.getContent(), "", ""));
            }

            String summary = extractSummary(prepared, version.getReadmePath());
            String resolvedSkillName = SkillFrontmatter.resolveSkillName(
                    findFileContent(prepared, version.getReadmePath()), s.getSlug());
            if (resolvedSkillName != null) {
                s.setSkillName(resolvedSkillName);
            }
            s.setDescription(summary);
            s.setSummary(summary);
            s.setUpdatedAt(System.currentTimeMillis());
            updateById(s);
        }
        invalidatePopularCache();
    }

    @Override
    public String resolveSkillName(Skills skill) {
        if (skill == null) {
            return null;
        }
        String stored = trimToNull(skill.getSkillName());
        if (stored != null) {
            return stored;
        }
        String extracted = extractSkillNameFromVersion(skill.getLatestVersionId());
        String resolved = extracted != null ? extracted : trimToNull(skill.getSlug());
        if (resolved != null) {
            skill.setSkillName(resolved);
        }
        return resolved;
    }

    @Override
    @Transactional
    public void approveSkill(AuthUser user, String skillId, boolean acknowledgeRisk) {
        if (user == null) {
            throw new SecurityException("仅管理员可操作");
        }
        Users reviewer = usersMapper == null ? null : usersMapper.selectById(user.getId());
        if (reviewer == null || !"admin".equalsIgnoreCase(reviewer.getRole())) {
            throw new SecurityException("仅管理员可操作");
        }
        if (trimToNull(skillId) == null) {
            throw new IllegalArgumentException("skillId is required");
        }
        Skills skill = getOne(new LambdaQueryWrapper<Skills>()
                .eq(Skills::getId, skillId)
                .last("FOR UPDATE"), false);
        if (skill == null || skill.getDeletedAt() != null) {
            throw new IllegalArgumentException("技能不存在");
        }
        if (skill.getLatestVersionId() != null) {
            SkillVersion latest = ensureScanned(skill.getLatestVersionId());
            if ("danger".equals(latest.getSafetyLevel()) && !acknowledgeRisk) {
                throw new IllegalArgumentException("该技能当前版本存在高危安全问题，请查看扫描报告并确认风险后再通过审核");
            }
        }
        String resolvedSkillName = resolveSkillName(skill);
        if ("public".equalsIgnoreCase(skill.getVisibility())) {
            assertNoPublicSkillConflict(skill.getId(), skill.getSlug(), resolvedSkillName, true);
        }
        if (resolvedSkillName != null) {
            skill.setSkillName(resolvedSkillName);
        }
        skill.setApprovalStatus("approved");
        skill.setRejectionReason("");
        skill.setUpdatedAt(System.currentTimeMillis());
        updateById(skill);
        invalidatePopularCache();
    }

    // ------------------------------------------------------------ 版本管理

    @Override
    @Transactional
    public VersionChange withdrawVersion(AuthUser user, String versionId) {
        SkillVersion version = requireActiveVersion(versionId);
        Skills skill = lockManageableSkill(user, version.getSkillId());
        List<SkillVersion> remaining = new ArrayList<>();
        for (SkillVersion candidate : activeVersions(skill.getId())) {
            if (!candidate.getId().equals(versionId)) remaining.add(candidate);
        }
        if (remaining.isEmpty()) {
            throw new IllegalArgumentException("这是该技能仅剩的版本，无法撤回；如需下架请删除整个技能");
        }
        long now = System.currentTimeMillis();
        SkillVersion withdrawn = new SkillVersion();
        withdrawn.setId(versionId);
        withdrawn.setDeletedAt(now);
        skillVersionMapper.updateById(withdrawn);

        if (versionId.equals(skill.getLatestVersionId())) {
            switchCurrent(user, skill, highestVersion(remaining), now);
        } else {
            invalidatePopularCache();
        }
        return new VersionChange(skill.getId(), skill.getLatestVersionId(), skill.getVersion(), skill.getApprovalStatus());
    }

    @Override
    @Transactional
    public VersionChange setCurrentVersion(AuthUser user, String versionId) {
        SkillVersion version = requireActiveVersion(versionId);
        Skills skill = lockManageableSkill(user, version.getSkillId());
        if (!versionId.equals(skill.getLatestVersionId())) {
            switchCurrent(user, skill, version, System.currentTimeMillis());
        }
        return new VersionChange(skill.getId(), skill.getLatestVersionId(), skill.getVersion(), skill.getApprovalStatus());
    }

    @Override
    public VersionDiff diffVersions(AuthUser user, String fromVersionId, String toVersionId) {
        SkillVersion from = requireActiveVersion(fromVersionId);
        SkillVersion to = requireActiveVersion(toVersionId);
        if (!from.getSkillId().equals(to.getSkillId())) {
            throw new IllegalArgumentException("只能对比同一技能的版本");
        }
        getOwnedSkill(user, from.getSkillId());

        Map<String, FileMeta> before = new LinkedHashMap<>();
        for (FileMeta file : fileMetas(from.getId())) before.put(file.getPath(), file);
        List<FileMeta> added = new ArrayList<>();
        List<FileChange> modified = new ArrayList<>();
        int unchanged = 0;
        for (FileMeta file : fileMetas(to.getId())) {
            FileMeta old = before.remove(file.getPath());
            if (old == null) {
                added.add(file);
            } else if (!old.getSha256().equals(file.getSha256())) {
                modified.add(new FileChange(file.getPath(), old.getSize(), file.getSize()));
            } else {
                unchanged++;
            }
        }
        return new VersionDiff(new VersionRef(from.getId(), from.getVersion()), new VersionRef(to.getId(), to.getVersion()),
                added, new ArrayList<>(before.values()), modified, unchanged);
    }

    // ------------------------------------------------------------ 安全扫描

    @Override
    public ScanReport scanReport(AuthUser user, String versionId) {
        SkillVersion version = requireActiveVersion(versionId);
        getOwnedSkill(user, version.getSkillId());
        return readReport(ensureScanned(version));
    }

    @Override
    public ScanReport rescanVersion(AuthUser user, String versionId) {
        SkillVersion version = requireActiveVersion(versionId);
        requireManageable(user, getById(version.getSkillId()));
        return readReport(scanAndStore(version));
    }

    @Override
    public int rescanAll(AuthUser user) {
        if (!isCurrentAdmin(user)) {
            throw new SecurityException("仅管理员可操作");
        }
        List<SkillVersion> all = skillVersionMapper.selectList(new LambdaQueryWrapper<SkillVersion>()
                .select(SkillVersion::getId, SkillVersion::getSkillId)
                .isNull(SkillVersion::getDeletedAt));
        for (SkillVersion version : all) {
            scanAndStore(version);
        }
        return all.size();
    }

    @Override
    public SkillVersion ensureScanned(String versionId) {
        SkillVersion version = skillVersionMapper.selectById(versionId);
        if (version == null) {
            throw new IllegalArgumentException("版本不存在");
        }
        return ensureScanned(version);
    }

    private SkillVersion ensureScanned(SkillVersion version) {
        boolean current = version.getScannedAt() != null && version.getSafetyReport() != null
                && SkillSecurityScanner.VERSION.equals(version.getScannerVersion());
        return current ? version : scanAndStore(version);
    }

    private SkillVersion scanAndStore(SkillVersion version) {
        Map<String, String> contents = new LinkedHashMap<>();
        for (SkillVersionFile file : skillVersionFileMapper.selectList(new LambdaQueryWrapper<SkillVersionFile>()
                .eq(SkillVersionFile::getVersionId, version.getId()).orderByAsc(SkillVersionFile::getPath))) {
            contents.put(file.getPath(), file.getContent());
        }
        ScanReport report = securityScanner.scan(contents);
        SkillVersion update = new SkillVersion();
        update.setId(version.getId());
        applyScan(update, report);
        skillVersionMapper.updateById(update);
        applyScan(version, report);

        // 只有当前版本的扫描结果会同步到技能，用于列表和审核展示。
        Skills skill = getById(version.getSkillId());
        if (skill != null && version.getId().equals(skill.getLatestVersionId())) {
            Skills safety = new Skills();
            safety.setId(skill.getId());
            copySafety(version, safety);
            updateById(safety);
            invalidatePopularCache();
        }
        return version;
    }

    private void enforceScanPolicy(ScanReport scan) {
        Severity threshold = Severity.parseOrNull(blockSeverity);
        if (threshold == null) return;
        List<SecurityFinding> blocking = new ArrayList<>();
        for (SecurityFinding finding : scan.getFindings()) {
            if (Severity.valueOf(finding.getSeverity().toUpperCase(Locale.ROOT)).atLeast(threshold)) {
                blocking.add(finding);
            }
        }
        if (blocking.isEmpty()) return;
        StringBuilder message = new StringBuilder("安全扫描未通过，发现 ").append(blocking.size()).append(" 个必须处理的问题：");
        for (int i = 0; i < Math.min(3, blocking.size()); i++) {
            SecurityFinding finding = blocking.get(i);
            if (i > 0) message.append("；");
            message.append(finding.getPath()).append(':').append(finding.getLine()).append(' ').append(finding.getTitle());
        }
        if (blocking.size() > 3) message.append(" 等");
        message.append("。请修改后重新发布。");
        throw new IllegalArgumentException(message.toString());
    }

    private void applyScan(SkillVersion version, ScanReport report) {
        version.setSafetyLevel(report.getLevel());
        version.setSafetyScore(report.getScore());
        version.setScannerVersion(report.getScannerVersion());
        version.setScannedAt(report.getScannedAt());
        try {
            version.setSafetyReport(JSON.writeValueAsString(report));
        } catch (Exception e) {
            throw new IllegalStateException("保存扫描结果失败", e);
        }
    }

    /** Mirrors a version's scan summary onto the skill (skills.safety_report holds only the per-severity counts). */
    private void copySafety(SkillVersion version, Skills skill) {
        skill.setSafetyLevel(version.getSafetyLevel());
        skill.setSafetyScore(version.getSafetyScore() == null ? null : version.getSafetyScore().longValue());
        skill.setSafetyScannedAt(version.getScannedAt());
        ScanReport report = version.getSafetyReport() == null ? null : readReport(version);
        try {
            skill.setSafetyReport(report == null ? null : JSON.writeValueAsString(report.getCounts()));
        } catch (Exception e) {
            skill.setSafetyReport(null);
        }
    }

    private ScanReport readReport(SkillVersion version) {
        try {
            return JSON.readValue(version.getSafetyReport(), ScanReport.class);
        } catch (Exception e) {
            throw new IllegalStateException("读取扫描结果失败", e);
        }
    }

    private void switchCurrent(AuthUser user, Skills skill, SkillVersion target, long now) {
        target = ensureScanned(target);
        skill.setLatestVersionId(target.getId());
        skill.setVersion(target.getVersion());
        String resolvedSkillName = extractSkillNameFromVersion(target.getId());
        if (resolvedSkillName != null) {
            skill.setSkillName(resolvedSkillName);
        } else if (trimToNull(skill.getSlug()) != null) {
            skill.setSkillName(trimToNull(skill.getSlug()));
        }
        // 公开内容发生变化：作者操作需重新审核，管理员操作保留原审核状态（回库校验当前角色）。
        if (!isCurrentAdmin(user)) {
            skill.setApprovalStatus("pending");
            skill.setRejectionReason("");
        }
        copySafety(target, skill);
        skill.setUpdatedAt(now);
        updateById(skill);
        invalidatePopularCache();
    }

    private SkillVersion requireActiveVersion(String versionId) {
        SkillVersion version = versionId == null ? null : skillVersionMapper.selectById(versionId);
        if (version == null || version.getDeletedAt() != null) {
            throw new IllegalArgumentException("版本不存在或已撤回");
        }
        return version;
    }

    private List<SkillVersion> activeVersions(String skillId) {
        return skillVersionMapper.selectList(new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId)
                .isNull(SkillVersion::getDeletedAt));
    }

    private SkillVersion highestVersion(List<SkillVersion> versions) {
        SkillVersion best = null;
        for (SkillVersion candidate : versions) {
            if (best == null) {
                best = candidate;
                continue;
            }
            boolean bothValid = SkillVersionNumber.isValid(candidate.getVersion()) && SkillVersionNumber.isValid(best.getVersion());
            int byNumber = bothValid ? SkillVersionNumber.compare(candidate.getVersion(), best.getVersion()) : 0;
            if (byNumber > 0 || (byNumber == 0 && nullToZero(candidate.getCreatedAt()) > nullToZero(best.getCreatedAt()))) {
                best = candidate;
            }
        }
        return best;
    }

    /** Loads the skill row with a write lock so concurrent publish/withdraw/rollback don't race on latest_version_id. */
    private Skills lockManageableSkill(AuthUser user, String skillId) {
        Skills skill = getOne(new LambdaQueryWrapper<Skills>().eq(Skills::getId, skillId).last("FOR UPDATE"), false);
        requireManageable(user, skill);
        return skill;
    }

    private void requireManageable(AuthUser user, Skills skill) {
        if (skill == null || skill.getDeletedAt() != null) {
            throw new IllegalArgumentException("技能不存在或已被删除");
        }
        boolean isOwner = user != null && user.getId().equals(skill.getOwnerUserId());
        if (!isOwner && !isCurrentAdmin(user)) {
            throw new SecurityException("仅作者本人和管理员可以管理版本");
        }
    }

    private boolean isCurrentAdmin(AuthUser user) {
        if (user == null || trimToNull(user.getId()) == null || usersMapper == null) {
            return false;
        }
        Users current = usersMapper.selectById(user.getId());
        return current != null && "admin".equalsIgnoreCase(current.getRole());
    }

    private static long nullToZero(Long value) {
        return value == null ? 0L : value;
    }

    private static Map<String, String> contentMap(List<PreparedFile> files) {
        Map<String, String> contents = new LinkedHashMap<>();
        for (PreparedFile file : files) contents.put(file.path, file.content);
        return contents;
    }

    private Skills getOwnedSkill(AuthUser user, String id) {
        Skills skill = getById(id);
        if (skill == null || skill.getDeletedAt() != null) {
            throw new SecurityException("无权访问该技能");
        }
        boolean isOwner = user != null && user.getId().equals(skill.getOwnerUserId());
        boolean isAdmin = isCurrentAdmin(user);
        if (isOwner || isAdmin || ("public".equals(skill.getVisibility()) && "approved".equals(skill.getApprovalStatus()))) {
            return skill;
        }
        throw new SecurityException("无权访问该技能");
    }

    private Skills getByOwnerAndSlug(String ownerUserId, String slug) {
        LambdaQueryWrapper<Skills> query = new LambdaQueryWrapper<>();
        query.eq(Skills::getOwnerUserId, ownerUserId)
                .eq(Skills::getSlug, slug)
                .isNull(Skills::getDeletedAt)
                .last("LIMIT 1 FOR UPDATE");
        return getOne(query, false);
    }

    /**
     * Checks that no other public skill shares the same slug or canonical skillName (case-insensitive).
     * When {@code approvedOnly} is false, blocks against both approved and pending public skills so in-review
     * entries cannot be duplicated; rejected and soft-deleted rows never block.
     */
    private void assertNoPublicSkillConflict(String excludeSkillId, String slug, String skillName, boolean approvedOnly) {
        LambdaQueryWrapper<Skills> query = new LambdaQueryWrapper<Skills>()
                .isNull(Skills::getDeletedAt)
                .eq(Skills::getVisibility, "public");
        if (approvedOnly) {
            query.eq(Skills::getApprovalStatus, "approved");
        } else {
            query.and(w -> w.isNull(Skills::getApprovalStatus)
                    .or().ne(Skills::getApprovalStatus, "rejected"));
        }
        if (trimToNull(excludeSkillId) != null) {
            query.ne(Skills::getId, excludeSkillId);
        }
        List<Skills> publicSkills = list(query);
        if (publicSkills == null || publicSkills.isEmpty()) {
            return;
        }
        String normalizedSlug = trimToNull(slug);
        String normalizedSkillName = trimToNull(skillName);
        for (Skills other : publicSkills) {
            if (other == null || other.getDeletedAt() != null) {
                continue;
            }
            if (excludeSkillId != null && excludeSkillId.equals(other.getId())) {
                continue;
            }
            if (!"public".equalsIgnoreCase(other.getVisibility())) {
                continue;
            }
            if (approvedOnly) {
                if (!"approved".equalsIgnoreCase(other.getApprovalStatus())) {
                    continue;
                }
            } else if ("rejected".equalsIgnoreCase(other.getApprovalStatus())) {
                continue;
            }
            String otherSlug = trimToNull(other.getSlug());
            String otherSkillName = resolveSkillName(other);
            boolean slugConflict = normalizedSlug != null && otherSlug != null
                    && normalizedSlug.equalsIgnoreCase(otherSlug);
            boolean nameConflict = normalizedSkillName != null && otherSkillName != null
                    && normalizedSkillName.equalsIgnoreCase(otherSkillName);
            if (slugConflict || nameConflict) {
                String ownerName = resolveOwnerHandle(other.getOwnerUserId());
                String displaySlug = otherSlug != null ? otherSlug : otherSkillName;
                if (slugConflict) {
                    throw new IllegalArgumentException(
                            "公开技能库中已存在标识符为 " + displaySlug + " 的技能（作者：" + ownerName
                                    + "），请由原作者或管理员在原技能页面发布新版本，不要重复创建");
                }
                throw new IllegalArgumentException(
                        "公开技能库中已存在同名技能「" + otherSkillName + "」（对应技能 " + displaySlug
                                + "，作者：" + ownerName + "），请由原作者或管理员在原技能页面发布新版本，不要重复创建");
            }
        }
    }

    private String resolveOwnerHandle(String ownerUserId) {
        if (trimToNull(ownerUserId) != null && usersMapper != null) {
            Users owner = usersMapper.selectById(ownerUserId);
            if (owner != null && trimToNull(owner.getUsername()) != null) {
                return owner.getUsername().trim();
            }
        }
        return "未知作者";
    }

    private String extractSkillNameFromVersion(String versionId) {
        if (trimToNull(versionId) == null || skillVersionFileMapper == null) {
            return null;
        }
        String readmePath = null;
        if (skillVersionMapper != null) {
            SkillVersion version = skillVersionMapper.selectById(versionId);
            if (version != null) {
                readmePath = trimToNull(version.getReadmePath());
            }
        }
        if (readmePath != null) {
            SkillVersionFile readmeFile = skillVersionFileMapper.selectOne(new LambdaQueryWrapper<SkillVersionFile>()
                    .eq(SkillVersionFile::getVersionId, versionId)
                    .eq(SkillVersionFile::getPath, readmePath)
                    .last("LIMIT 1"));
            if (readmeFile != null) {
                return SkillFrontmatter.extractName(readmeFile.getContent());
            }
        }
        List<SkillVersionFile> versionFiles = skillVersionFileMapper.selectList(new LambdaQueryWrapper<SkillVersionFile>()
                .eq(SkillVersionFile::getVersionId, versionId));
        if (versionFiles != null) {
            for (SkillVersionFile file : versionFiles) {
                if (file != null && file.getPath() != null) {
                    String lower = file.getPath().toLowerCase(Locale.ROOT);
                    if ("skill.md".equals(lower) || "skills.md".equals(lower)) {
                        return SkillFrontmatter.extractName(file.getContent());
                    }
                }
            }
        }
        return null;
    }

    private String findFileContent(List<PreparedFile> files, String path) {
        if (path == null) {
            return null;
        }
        for (PreparedFile file : files) {
            if (path.equals(file.path)) {
                return file.content;
            }
        }
        return null;
    }

    private SkillVersion getVersion(String skillId, String version) {
        LambdaQueryWrapper<SkillVersion> query = new LambdaQueryWrapper<>();
        query.eq(SkillVersion::getSkillId, skillId)
                .eq(SkillVersion::getVersion, version)
                .last("LIMIT 1");
        return skillVersionMapper.selectOne(query);
    }

    private List<FileMeta> fileMetas(String versionId) {
        LambdaQueryWrapper<SkillVersionFile> query = new LambdaQueryWrapper<>();
        query.eq(SkillVersionFile::getVersionId, versionId).orderByAsc(SkillVersionFile::getPath);
        List<FileMeta> result = new ArrayList<>();
        for (SkillVersionFile file : skillVersionFileMapper.selectList(query)) {
            result.add(new FileMeta(file.getPath(), file.getSize(), file.getSha256(), file.getContentType()));
        }
        return result;
    }

    private List<PreparedFile> prepareFiles(MultipartFile[] files) {
        Map<String, PreparedFile> prepared = new LinkedHashMap<>();
        Map<String, String> seenCanonical = new LinkedHashMap<>();
        long total = 0;
        for (MultipartFile file : files) {
            String path = sanitizePath(file.getOriginalFilename());
            if (path == null) {
                continue;
            }
            checkAndRecordCanonicalPath(seenCanonical, path);
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (Exception e) {
                throw new IllegalArgumentException("读取文件失败: " + path);
            }
            if (shouldStripBom(path)) {
                bytes = stripUtf8Bom(bytes);
            }
            if (bytes.length > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("单文件不能超过 1MB: " + path);
            }
            total += bytes.length;
            if (total > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("总文件大小不能超过 10MB");
            }
            String content = decodeText(bytes, path);
            prepared.put(path, new PreparedFile(path, bytes, content, sha256(bytes), contentType(file, path)));
        }
        if (prepared.isEmpty()) {
            throw new IllegalArgumentException("没有可发布的文本文件");
        }
        List<PreparedFile> result = new ArrayList<>(prepared.values());
        Collections.sort(result, Comparator.comparing(file -> file.path));
        return result;
    }

    /**
     * Merges newly uploaded files on top of the previous version's snapshot when incremental preservation is enabled.
     * Uploaded files override previous entries with the same exact or NFC/case-folded path.
     */
    private List<PreparedFile> mergeWithPreviousVersionFiles(List<PreparedFile> uploaded, String previousVersionId) {
        List<SkillVersionFile> previousRows = skillVersionFileMapper.selectList(
                new LambdaQueryWrapper<SkillVersionFile>()
                        .eq(SkillVersionFile::getVersionId, previousVersionId)
                        .orderByAsc(SkillVersionFile::getPath));
        if (previousRows == null || previousRows.isEmpty()) {
            return uploaded;
        }
        Map<String, PreparedFile> mergedByCanonical = new LinkedHashMap<>();
        Map<String, String> seenCanonical = new LinkedHashMap<>();
        long total = 0;
        for (PreparedFile file : uploaded) {
            String canonical = canonicalPathKey(file.path);
            mergedByCanonical.put(canonical, file);
            seenCanonical.put(canonical, file.path);
            total += file.bytes.length;
        }
        for (SkillVersionFile existingFile : previousRows) {
            if (existingFile == null || existingFile.getPath() == null) {
                continue;
            }
            String path = sanitizePath(existingFile.getPath());
            if (path == null) {
                continue;
            }
            String canonical = canonicalPathKey(path);
            if (mergedByCanonical.containsKey(canonical)) {
                continue;
            }
            checkPathPrefixConflict(seenCanonical, canonical, path);
            String rawContent = existingFile.getContent() == null ? "" : existingFile.getContent();
            byte[] bytes = rawContent.getBytes(StandardCharsets.UTF_8);
            if (shouldStripBom(path)) {
                bytes = stripUtf8Bom(bytes);
            }
            if (bytes.length > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("单文件不能超过 1MB: " + path);
            }
            if (mergedByCanonical.size() + 1 > MAX_FILE_COUNT) {
                throw new IllegalArgumentException("文件数量不能超过 " + MAX_FILE_COUNT);
            }
            total += bytes.length;
            if (total > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("总文件大小不能超过 10MB");
            }
            String content = decodeText(bytes, path);
            String ct = existingFile.getContentType();
            if (ct == null || ct.trim().isEmpty()) {
                ct = path.toLowerCase(Locale.ROOT).endsWith(".md") ? "text/markdown" : "text/plain";
            }
            mergedByCanonical.put(canonical, new PreparedFile(path, bytes, content, sha256(bytes), ct));
            seenCanonical.put(canonical, path);
        }
        List<PreparedFile> result = new ArrayList<>(mergedByCanonical.values());
        Collections.sort(result, Comparator.comparing(file -> file.path));
        return result;
    }

    /**
     * Enforces desktop TP Cowork installability on the complete version bundle before writing to the database:
     * exact root SKILL.md, strict YAML frontmatter, relative Markdown resource links (excluding code blocks),
     * and toolbox.json requiredFiles/checksums.
     */
    private SkillFrontmatter.ParsedFrontmatter validatePreparedBundle(List<PreparedFile> prepared) {
        Map<String, PreparedFile> fileMap = new LinkedHashMap<>();
        for (PreparedFile file : prepared) {
            fileMap.put(file.path, file);
        }
        PreparedFile readme = fileMap.get(CANONICAL_README_PATH);
        if (readme == null) {
            String wrongEntry = findCaseVariantReadmePath(prepared);
            if (wrongEntry != null) {
                throw new IllegalArgumentException(
                        "技能根目录必须包含精确命名的 SKILL.md 文件（当前为 " + wrongEntry + "，请重命名为大写 SKILL.md）");
            }
            throw new IllegalArgumentException("技能根目录必须包含精确命名的 SKILL.md 文件");
        }
        SkillFrontmatter.ParsedFrontmatter frontmatter = SkillFrontmatter.parseAndValidate(readme.content);
        validateMarkdownResourceLinks(frontmatter.getBody(), fileMap);
        PreparedFile toolbox = fileMap.get(TOOLBOX_MANIFEST_PATH);
        if (toolbox != null) {
            validateToolboxManifest(toolbox.content, fileMap);
        }
        return frontmatter;
    }

    private void validateMarkdownResourceLinks(String body, Map<String, PreparedFile> fileMap) {
        if (body == null || body.isEmpty()) {
            return;
        }
        String stripped = stripMarkdownCode(body);
        Matcher matcher = RESOURCE_LINK_PATTERN.matcher(stripped);
        Set<String> missing = new LinkedHashSet<>();
        while (matcher.find()) {
            String rawRef = matcher.group(1);
            int hashIdx = rawRef.indexOf('#');
            String withoutHash = hashIdx >= 0 ? rawRef.substring(0, hashIdx) : rawRef;
            String decoded = decodeUriComponent(withoutHash, rawRef);
            validateSafeResourcePath(decoded, "SKILL.md 中引用的资源路径不合法");
            if (!fileMap.containsKey(decoded)) {
                missing.add(decoded);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(
                    "SKILL.md 引用了缺失的资源文件：" + String.join("、", missing)
                            + "。请一并上传这些文件，或在升级时勾选保留上一版本未重新上传的文件");
        }
    }

    private void validateToolboxManifest(String content, Map<String, PreparedFile> fileMap) {
        JsonNode root;
        try {
            root = JSON.readTree(content);
        } catch (Exception e) {
            throw new IllegalArgumentException("toolbox.json 格式无效，必须是合法的 JSON 对象");
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("toolbox.json 格式无效，必须是合法的 JSON 对象");
        }
        JsonNode requiredNode = root.get("requiredFiles");
        if (requiredNode == null || !requiredNode.isArray()) {
            throw new IllegalArgumentException("toolbox.json 缺少合法的 requiredFiles 数组");
        }
        Set<String> missingRequired = new LinkedHashSet<>();
        for (JsonNode item : requiredNode) {
            if (!item.isTextual()) {
                throw new IllegalArgumentException("toolbox.json 的 requiredFiles 只能包含字符串路径");
            }
            String reqPath = item.asText();
            validateSafeResourcePath(reqPath, "toolbox.json 中的文件路径不合法");
            if (!fileMap.containsKey(reqPath)) {
                missingRequired.add(reqPath);
            }
        }
        if (!missingRequired.isEmpty()) {
            throw new IllegalArgumentException(
                    "toolbox.json 的 requiredFiles 声明了缺失的文件：" + String.join("、", missingRequired));
        }

        JsonNode checksumsNode = root.get("checksums");
        if (checksumsNode != null) {
            if (!checksumsNode.isObject()) {
                throw new IllegalArgumentException("toolbox.json 的 checksums 必须是路径到 SHA-256 的映射对象");
            }
            Set<String> missingChecksumFiles = new LinkedHashSet<>();
            Set<String> mismatchedChecksumFiles = new LinkedHashSet<>();
            Iterator<Map.Entry<String, JsonNode>> fields = checksumsNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String targetPath = entry.getKey();
                JsonNode hashNode = entry.getValue();
                if (!hashNode.isTextual()) {
                    throw new IllegalArgumentException("toolbox.json 中文件 " + targetPath + " 的校验和必须是字符串");
                }
                validateSafeResourcePath(targetPath, "toolbox.json 中的文件路径不合法");
                PreparedFile actual = fileMap.get(targetPath);
                if (actual == null) {
                    missingChecksumFiles.add(targetPath);
                } else if (!actual.sha256.equals(hashNode.asText())) {
                    mismatchedChecksumFiles.add(targetPath);
                }
            }
            if (!missingChecksumFiles.isEmpty()) {
                throw new IllegalArgumentException(
                        "toolbox.json 的 checksums 引用了不存在的文件：" + String.join("、", missingChecksumFiles));
            }
            if (!mismatchedChecksumFiles.isEmpty()) {
                throw new IllegalArgumentException(
                        "toolbox.json 文件校验和不一致：" + String.join("、", mismatchedChecksumFiles)
                                + "。修改文件后请同步更新或移除 toolbox.json 中的 checksums");
            }
        }
    }

    /**
     * Validates an uploaded path against TP Cowork {@code safeResource()} and SkillHub dotfile rules.
     * Returns {@code null} only for benign ignored OS/tooling entries; unsafe paths throw {@link IllegalArgumentException}.
     */
    private String sanitizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        if (rawPath.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("文件路径不能包含空字符：" + rawPath);
        }
        if (rawPath.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("文件路径不能包含反斜杠：" + rawPath);
        }
        if (rawPath.indexOf(':') >= 0) {
            throw new IllegalArgumentException("文件路径不能包含冒号 :：" + rawPath);
        }
        if (rawPath.startsWith("/") || rawPath.endsWith("/")) {
            throw new IllegalArgumentException("文件路径不能为绝对路径或目录：" + rawPath);
        }
        if (INSTALL_MARKER_NAME.equalsIgnoreCase(rawPath)) {
            throw new IllegalArgumentException("文件路径不能包含受保护文件 .toolbox-install.json：" + rawPath);
        }
        String[] segments = rawPath.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("文件路径不合法（不能包含空段、. 或 ..）：" + rawPath);
            }
            if (".git".equalsIgnoreCase(segment)) {
                throw new IllegalArgumentException("文件路径不能包含 .git：" + rawPath);
            }
            if (INSTALL_MARKER_NAME.equalsIgnoreCase(segment)) {
                throw new IllegalArgumentException("文件路径不能包含受保护文件 .toolbox-install.json：" + rawPath);
            }
        }
        if (shouldIgnore(rawPath, segments)) {
            return null;
        }
        for (String segment : segments) {
            if (segment.startsWith(".")) {
                throw new IllegalArgumentException("文件路径不能包含隐藏文件或目录：" + rawPath);
            }
        }
        return rawPath;
    }

    private void validateSafeResourcePath(String path, String errorPrefix) {
        if (path == null || path.isEmpty() || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0
                || path.indexOf(':') >= 0 || path.startsWith("/") || path.endsWith("/")
                || INSTALL_MARKER_NAME.equalsIgnoreCase(path)) {
            throw new IllegalArgumentException(errorPrefix + "：" + path);
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || ".git".equalsIgnoreCase(segment) || INSTALL_MARKER_NAME.equalsIgnoreCase(segment)) {
                throw new IllegalArgumentException(errorPrefix + "：" + path);
            }
        }
    }

    private boolean shouldIgnore(String path, String[] segments) {
        if ("skill-card.md".equalsIgnoreCase(path)) {
            return true;
        }
        for (String segment : segments) {
            String lower = segment.toLowerCase(Locale.ROOT);
            if ("node_modules".equals(lower) || "__pycache__".equals(lower)
                    || ".clawhub".equals(lower) || ".clawdhub".equals(lower)
                    || ".ds_store".equals(lower) || "thumbs.db".equals(lower) || "desktop.ini".equals(lower)) {
                return true;
            }
        }
        return false;
    }

    private static String canonicalPathKey(String path) {
        return Normalizer.normalize(path, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    private static void checkAndRecordCanonicalPath(Map<String, String> seenCanonical, String path) {
        String canonical = canonicalPathKey(path);
        String existing = seenCanonical.get(canonical);
        if (existing != null) {
            throw new IllegalArgumentException("存在重复或大小写/规范化冲突的文件路径：" + existing + " 与 " + path);
        }
        checkPathPrefixConflict(seenCanonical, canonical, path);
        seenCanonical.put(canonical, path);
    }

    private static void checkPathPrefixConflict(Map<String, String> seenCanonical, String canonical, String path) {
        for (Map.Entry<String, String> entry : seenCanonical.entrySet()) {
            String other = entry.getKey();
            if (canonical.startsWith(other + "/") || other.startsWith(canonical + "/")) {
                throw new IllegalArgumentException("存在文件路径与目录名冲突：" + entry.getValue() + " 与 " + path);
            }
        }
    }

    private static boolean shouldStripBom(String path) {
        return CANONICAL_README_PATH.equals(path) || TOOLBOX_MANIFEST_PATH.equals(path);
    }

    private static byte[] stripUtf8Bom(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return Arrays.copyOfRange(bytes, 3, bytes.length);
        }
        return bytes;
    }

    private static String findCaseVariantReadmePath(List<PreparedFile> files) {
        for (PreparedFile file : files) {
            String lower = file.path.toLowerCase(Locale.ROOT);
            if (("skill.md".equals(lower) || "skills.md".equals(lower)) && !CANONICAL_README_PATH.equals(file.path)) {
                return file.path;
            }
        }
        return null;
    }

    /** Strips CommonMark fenced code blocks (``` / ~~~) and inline code spans (`...`) before scanning Markdown links. */
    private static String stripMarkdownCode(String markdown) {
        String[] lines = markdown.split("\n", -1);
        StringBuilder withoutFences = new StringBuilder(markdown.length());
        boolean inFence = false;
        char fenceChar = 0;
        int fenceLen = 0;
        for (int idx = 0; idx < lines.length; idx++) {
            if (idx > 0) {
                withoutFences.append('\n');
            }
            String rawLine = lines[idx];
            String line = (!rawLine.isEmpty() && rawLine.charAt(rawLine.length() - 1) == '\r')
                    ? rawLine.substring(0, rawLine.length() - 1)
                    : rawLine;
            String trimmedPrefix = stripLeadingWhitespaceAndQuotes(line);
            if (!inFence) {
                if (trimmedPrefix.length() >= 3
                        && (trimmedPrefix.charAt(0) == '`' || trimmedPrefix.charAt(0) == '~')) {
                    char candidate = trimmedPrefix.charAt(0);
                    int run = countLeadingChar(trimmedPrefix, candidate);
                    String info = trimmedPrefix.substring(run);
                    if (run >= 3 && (candidate == '~' || info.indexOf('`') < 0)) {
                        inFence = true;
                        fenceChar = candidate;
                        fenceLen = run;
                        continue;
                    }
                }
                withoutFences.append(line);
            } else {
                if (trimmedPrefix.length() >= fenceLen && trimmedPrefix.charAt(0) == fenceChar) {
                    int run = countLeadingChar(trimmedPrefix, fenceChar);
                    if (run >= fenceLen && trimmedPrefix.substring(run).trim().isEmpty()) {
                        inFence = false;
                    }
                }
            }
        }
        return stripInlineCodeSpans(withoutFences.toString());
    }

    private static String stripLeadingWhitespaceAndQuotes(String line) {
        int i = 0;
        int len = line.length();
        while (i < len) {
            char c = line.charAt(i);
            if (c == ' ' || c == '\t' || c == '>') {
                i++;
            } else {
                break;
            }
        }
        return line.substring(i);
    }

    private static int countLeadingChar(String text, char target) {
        int i = 0;
        while (i < text.length() && text.charAt(i) == target) {
            i++;
        }
        return i;
    }

    private static String stripInlineCodeSpans(String text) {
        StringBuilder out = new StringBuilder(text.length());
        int len = text.length();
        int i = 0;
        while (i < len) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < len && text.charAt(i + 1) == '`') {
                out.append(c).append('`');
                i += 2;
                continue;
            }
            if (c == '`') {
                int run = 0;
                while (i + run < len && text.charAt(i + run) == '`') {
                    run++;
                }
                int close = findMatchingBacktickRun(text, i + run, run);
                if (close >= 0) {
                    out.append(' ');
                    i = close + run;
                } else {
                    out.append(text, i, i + run);
                    i += run;
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int findMatchingBacktickRun(String text, int from, int targetRun) {
        int len = text.length();
        int i = from;
        while (i < len) {
            if (text.charAt(i) == '`') {
                int run = 0;
                while (i + run < len && text.charAt(i + run) == '`') {
                    run++;
                }
                if (run == targetRun) {
                    return i;
                }
                i += run;
            } else {
                i++;
            }
        }
        return -1;
    }

    /** Percent-decodes a URI path component without turning '+' into space (matches JS {@code decodeURIComponent}). */
    private static String decodeUriComponent(String encoded, String rawForError) {
        StringBuilder result = new StringBuilder(encoded.length());
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int len = encoded.length();
        for (int i = 0; i < len; i++) {
            char c = encoded.charAt(i);
            if (c == '%') {
                if (i + 2 >= len) {
                    throw new IllegalArgumentException("SKILL.md 中引用的资源路径编码无效：" + rawForError);
                }
                int hi = Character.digit(encoded.charAt(i + 1), 16);
                int lo = Character.digit(encoded.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    throw new IllegalArgumentException("SKILL.md 中引用的资源路径编码无效：" + rawForError);
                }
                buffer.write((hi << 4) | lo);
                i += 2;
            } else {
                flushUtf8Buffer(buffer, result, rawForError);
                result.append(c);
            }
        }
        flushUtf8Buffer(buffer, result, rawForError);
        return result.toString();
    }

    private static void flushUtf8Buffer(ByteArrayOutputStream buffer, StringBuilder target, String rawForError) {
        if (buffer.size() == 0) {
            return;
        }
        try {
            target.append(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(buffer.toByteArray())));
            buffer.reset();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("SKILL.md 中引用的资源路径编码无效：" + rawForError);
        }
    }

    private static String summarizeFrontmatterDescription(String description) {
        if (description == null) {
            return "";
        }
        String collapsed = description.trim().replaceAll("\\s+", " ");
        return collapsed.length() > 512 ? collapsed.substring(0, 512) : collapsed;
    }

    private String decodeText(byte[] bytes, String path) {
        for (byte b : bytes) {
            if (b == 0) {
                throw new IllegalArgumentException("只支持文本文件: " + path);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("只支持 UTF-8 文本文件: " + path);
        }
    }

    private String fingerprint(List<PreparedFile> files) {
        StringBuilder payload = new StringBuilder();
        for (PreparedFile file : files) {
            payload.append(file.path).append(':').append(file.sha256).append('\n');
        }
        return sha256(payload.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(bytes);
            StringBuilder builder = new StringBuilder();
            for (byte b : hashed) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (Exception e) {
            throw new IllegalStateException("sha256 failed", e);
        }
    }

    private String extractSummary(List<PreparedFile> files, String readmePath) {
        for (PreparedFile file : files) {
            if (!file.path.equals(readmePath)) continue;
            boolean inFrontmatter = false;
            for (String line : file.content.split("\\r?\\n")) {
                String trimmed = line.trim();
                if (trimmed.equals("---")) {
                    inFrontmatter = !inFrontmatter;
                    continue;
                }
                if (inFrontmatter) {
                    if (trimmed.toLowerCase(Locale.ROOT).startsWith("description:")) {
                        String desc = trimmed.substring("description:".length()).trim();
                        // 移除两侧的引号（如果有）
                        if (desc.startsWith("\"") && desc.endsWith("\"") && desc.length() > 1) {
                            desc = desc.substring(1, desc.length() - 1);
                        } else if (desc.startsWith("'") && desc.endsWith("'") && desc.length() > 1) {
                            desc = desc.substring(1, desc.length() - 1);
                        }
                        return desc.length() > 120 ? desc.substring(0, 120) : desc;
                    }
                    continue;
                }
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    return trimmed.length() > 120 ? trimmed.substring(0, 120) : trimmed;
                }
            }
        }
        return "";
    }

    private String contentType(MultipartFile file, String path) {
        String type = file.getContentType();
        if (type != null && !type.trim().isEmpty()) {
            return type;
        }
        return path.toLowerCase(Locale.ROOT).endsWith(".md") ? "text/markdown" : "text/plain";
    }

    private String cleanSlug(String value) {
        String slug = trimToNull(value);
        if (slug == null) return null;
        slug = slug.toLowerCase(Locale.ROOT);
        if (!slug.matches("[a-z0-9]+(?:-[a-z0-9]+)*")) {
            throw new IllegalArgumentException("slug 必须为小写字母数字和短横线");
        }
        return slug;
    }

    private String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String defaultString(String value, String fallback) {
        String trimmed = trimToNull(value);
        return trimmed == null ? fallback : trimmed;
    }

    private static class PreparedFile {
        private final String path;
        private final byte[] bytes;
        private final String content;
        private final String sha256;
        private final String contentType;

        private PreparedFile(String path, byte[] bytes, String content, String sha256, String contentType) {
            this.path = path;
            this.bytes = bytes;
            this.content = content;
            this.sha256 = sha256;
            this.contentType = contentType;
        }
    }
}
