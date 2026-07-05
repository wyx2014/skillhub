package com.prompthub.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.prompthub.auth.AuthUser;
import com.prompthub.entity.SkillVersion;
import com.prompthub.entity.SkillVersionFile;
import com.prompthub.entity.Skills;
import com.prompthub.mapper.SkillVersionFileMapper;
import com.prompthub.mapper.SkillVersionMapper;
import com.prompthub.mapper.SkillsMapper;
import com.prompthub.service.SkillsService;
import org.springframework.beans.factory.annotation.Autowired;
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

    @Override
    public IPage<Skills> pageByOwnerUserId(String ownerUserId, Integer pageNum, Integer pageSize) {
        Page<Skills> page = new Page<>(pageNum, pageSize);
        LambdaQueryWrapper<Skills> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Skills::getOwnerUserId, ownerUserId)
                    .isNull(Skills::getDeletedAt)
                    .orderByDesc(Skills::getUpdatedAt);
        return page(page, queryWrapper);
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
        if (files == null || files.length == 0) {
            throw new IllegalArgumentException("至少上传一个文件");
        }
        if (files.length > MAX_FILE_COUNT) {
            throw new IllegalArgumentException("文件数量不能超过 " + MAX_FILE_COUNT);
        }
        String slug = cleanSlug(request.getSlug());
        String displayName = trimToNull(request.getDisplayName());
        String version = trimToNull(request.getVersion());
        if (slug == null) {
            throw new IllegalArgumentException("slug 不能为空");
        }
        if (displayName == null) {
            throw new IllegalArgumentException("名称不能为空");
        }
        if (version == null) {
            version = "1.0.0";
        }

        List<PreparedFile> prepared = prepareFiles(files);
        String readmePath = findReadmePath(prepared);
        if (readmePath == null) {
            throw new IllegalArgumentException("根目录必须包含 SKILL.md");
        }
        String fingerprint = fingerprint(prepared);

        Skills skill = getByOwnerAndSlug(user.getId(), slug);
        long now = System.currentTimeMillis();
        if (skill == null) {
            skill = new Skills();
            skill.setOwnerUserId(user.getId());
            skill.setSlug(slug);
            skill.setName(displayName);
            skill.setDisplayName(displayName);
            skill.setDescription(extractSummary(prepared, readmePath));
            skill.setSummary(skill.getDescription());
            skill.setVisibility(defaultString(request.getVisibility(), "private"));
            skill.setCategory(defaultString(request.getCategory(), "general"));
            skill.setTags(request.getTags());
            skill.setApprovalStatus(defaultString(request.getApprovalStatus(), "pending"));
            skill.setCreatedAt(now);
            skill.setUpdatedAt(now);
            save(skill);
        } else if (skill.getLatestVersionId() != null) {
            SkillVersion latest = skillVersionMapper.selectById(skill.getLatestVersionId());
            if (latest != null && fingerprint.equals(latest.getFingerprint())) {
                return new PublishResult("unchanged", skill.getId(), latest.getId(), fingerprint, prepared.size());
            }
        }

        SkillVersion duplicateVersion = getVersion(skill.getId(), version);
        if (duplicateVersion != null) {
            throw new IllegalArgumentException("版本已存在");
        }

        SkillVersion skillVersion = new SkillVersion();
        skillVersion.setSkillId(skill.getId());
        skillVersion.setVersion(version);
        skillVersion.setChangelog(defaultString(request.getChangelog(), ""));
        skillVersion.setFingerprint(fingerprint);
        skillVersion.setReadmePath(readmePath);
        skillVersion.setCreatedBy(user.getId());
        skillVersion.setCreatedAt(now);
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

        skill.setName(displayName);
        skill.setDisplayName(displayName);
        skill.setDescription(extractSummary(prepared, readmePath));
        skill.setSummary(skill.getDescription());
        skill.setVisibility(defaultString(request.getVisibility(), "private"));
        skill.setCategory(defaultString(request.getCategory(), "general"));
        skill.setTags(request.getTags());
        // 重新发布版本时，重置为待审核
        skill.setApprovalStatus(defaultString(request.getApprovalStatus(), "pending"));
        skill.setLatestVersionId(skillVersion.getId());
        skill.setUpdatedAt(now);
        updateById(skill);

        return new PublishResult("published", skill.getId(), skillVersion.getId(), fingerprint, prepared.size());
    }

    @Override
    public SkillDetail detail(AuthUser user, String id) {
        Skills skill = getOwnedSkill(user, id);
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
            s.setDescription(summary);
            s.setSummary(summary);
            s.setUpdatedAt(System.currentTimeMillis());
            updateById(s);
        }
    }

    private Skills getOwnedSkill(AuthUser user, String id) {
        Skills skill = getById(id);
        if (skill == null || skill.getDeletedAt() != null) {
            throw new SecurityException("无权访问该技能");
        }
        if ("public".equals(skill.getVisibility())) {
            return skill;
        }
        if (user == null || !user.getId().equals(skill.getOwnerUserId())) {
            throw new SecurityException("无权访问该技能");
        }
        return skill;
    }

    private Skills getByOwnerAndSlug(String ownerUserId, String slug) {
        LambdaQueryWrapper<Skills> query = new LambdaQueryWrapper<>();
        query.eq(Skills::getOwnerUserId, ownerUserId)
                .eq(Skills::getSlug, slug)
                .isNull(Skills::getDeletedAt)
                .last("LIMIT 1");
        return getOne(query, false);
    }

    private SkillVersion getVersion(String skillId, String version) {
        LambdaQueryWrapper<SkillVersion> query = new LambdaQueryWrapper<>();
        query.eq(SkillVersion::getSkillId, skillId)
                .eq(SkillVersion::getVersion, version)
                .isNull(SkillVersion::getDeletedAt)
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
            if (file.isEmpty()) {
                continue;
            }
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
