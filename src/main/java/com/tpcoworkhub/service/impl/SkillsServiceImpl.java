package com.tpcoworkhub.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class SkillsServiceImpl extends ServiceImpl<SkillsMapper, Skills> implements SkillsService {
    private static final long MAX_FILE_BYTES = 1024L * 1024L;
    private static final long MAX_TOTAL_BYTES = 10L * 1024L * 1024L;
    private static final int MAX_FILE_COUNT = 200;

    @Autowired
    private SkillVersionMapper skillVersionMapper;

    @Autowired
    private SkillVersionFileMapper skillVersionFileMapper;

    @Autowired
    private UsersMapper usersMapper;

    @Autowired
    private SkillSecurityScanner securityScanner;

    /** Publishing is rejected when any finding is at or above this severity; "none" disables blocking. */
    @Value("${tpcoworkhub.security-scan.block-severity:critical}")
    private String blockSeverity = "critical";

    private static final ObjectMapper JSON = new ObjectMapper();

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
        return save(skills);
    }

    @Override
    public boolean updateSkill(Skills skills) {
        return updateById(skills);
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
        String readmePath = findReadmePath(prepared);
        if (readmePath == null) {
            throw new IllegalArgumentException("根目录必须包含 SKILL.md");
        }
        String readmeContent = findFileContent(prepared, readmePath);
        String fingerprint = fingerprint(prepared);
        // 在写库之前扫描，严重问题（如泄露的密钥）直接拒绝发布。
        ScanReport scan = securityScanner.scan(contentMap(prepared));
        enforceScanPolicy(scan);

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

        String skillName = SkillFrontmatter.resolveSkillName(readmeContent, slug);
        String targetVisibility = defaultString(request.getVisibility(), "private");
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
            skill.setDescription(extractSummary(prepared, readmePath));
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
        skill.setDescription(defaultString(request.getSummary(), extractSummary(prepared, readmePath)));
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
        boolean isAdmin = user != null && "admin".equalsIgnoreCase(user.getRole());
        if (!isOwner && !isAdmin) {
            throw new SecurityException("仅作者本人和管理员有权限删除此技能");
        }
        skill.setDeletedAt(System.currentTimeMillis());
        skill.setUpdatedAt(skill.getDeletedAt());
        return updateById(skill);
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
        if (!isAdmin(user)) {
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
        // 公开内容发生变化：作者操作需重新审核，管理员操作保留原审核状态。
        if (!isAdmin(user)) {
            skill.setApprovalStatus("pending");
            skill.setRejectionReason("");
        }
        copySafety(target, skill);
        skill.setUpdatedAt(now);
        updateById(skill);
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
        if (!isOwner && !isAdmin(user)) {
            throw new SecurityException("仅作者本人和管理员可以管理版本");
        }
    }

    private static boolean isAdmin(AuthUser user) {
        return user != null && "admin".equalsIgnoreCase(user.getRole());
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
        boolean isAdmin = user != null && "admin".equalsIgnoreCase(user.getRole());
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
        long total = 0;
        for (MultipartFile file : files) {
            String path = sanitizePath(file.getOriginalFilename());
            if (path == null || shouldIgnore(path)) {
                continue;
            }
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (Exception e) {
                throw new IllegalArgumentException("读取文件失败: " + path);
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

    private String sanitizePath(String rawPath) {
        if (rawPath == null) return null;
        String normalized = rawPath.replace("\\", "/").replaceAll("^/+", "").replaceAll("^\\./+", "");
        if (normalized.isEmpty() || normalized.endsWith("/")) return null;
        String[] segments = normalized.split("/");
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment) || segment.startsWith(".")) {
                return null;
            }
        }
        return normalized;
    }

    private boolean shouldIgnore(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if ("skill-card.md".equals(lower)) return true;
        String[] segments = lower.split("/");
        for (String segment : segments) {
            if (".git".equals(segment) || "node_modules".equals(segment) ||
                    ".clawhub".equals(segment) || ".clawdhub".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private String decodeText(byte[] bytes, String path) {
        for (byte b : bytes) {
            if (b == 0) {
                throw new IllegalArgumentException("只支持文本文件: " + path);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("只支持 UTF-8 文本文件: " + path);
        }
    }

    private String findReadmePath(List<PreparedFile> files) {
        for (PreparedFile file : files) {
            String lower = file.path.toLowerCase(Locale.ROOT);
            if ("skill.md".equals(lower) || "skills.md".equals(lower)) {
                return file.path;
            }
        }
        return null;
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
