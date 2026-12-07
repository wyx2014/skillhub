package com.tpcoworkhub.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.auth.TokenService;
import com.tpcoworkhub.common.SkillAuthManifest;
import com.tpcoworkhub.entity.SkillVersion;
import com.tpcoworkhub.entity.Skills;
import com.tpcoworkhub.entity.Users;
import com.tpcoworkhub.service.SkillsService;
import com.tpcoworkhub.service.UsersService;
import com.tpcoworkhub.service.impl.SkillsServiceImpl;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/tpcoworkapi/convex")
public class ConvexController {

    @Autowired
    private SkillsService skillsService;

    @Autowired
    private UsersService usersService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private com.tpcoworkhub.mapper.SkillVersionFileMapper skillVersionFileMapper;

    @Autowired
    private com.tpcoworkhub.mapper.SkillVersionMapper skillVersionMapper;

    private static final Map<String, UploadedFile> tempUploads = new ConcurrentHashMap<>();

    private List<Map<String, Object>> getVersionFiles(String versionId) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.tpcoworkhub.entity.SkillVersionFile> query = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
        query.eq(com.tpcoworkhub.entity.SkillVersionFile::getVersionId, versionId).orderByAsc(com.tpcoworkhub.entity.SkillVersionFile::getPath);
        List<com.tpcoworkhub.entity.SkillVersionFile> dbFiles = skillVersionFileMapper.selectList(query);
        List<Map<String, Object>> filesList = new ArrayList<>();
        for (com.tpcoworkhub.entity.SkillVersionFile f : dbFiles) {
            Map<String, Object> fMap = new HashMap<>();
            fMap.put("path", f.getPath());
            fMap.put("size", f.getSize());
            fMap.put("sha256", f.getSha256());
            fMap.put("contentType", f.getContentType());
            filesList.add(fMap);
        }
        return filesList;
    }

    public static class UploadedFile {
        private final String name;
        private final byte[] bytes;
        private final String contentType;
        
        public UploadedFile(String name, byte[] bytes, String contentType) {
            this.name = name;
            this.bytes = bytes;
            this.contentType = contentType;
        }
    }

    public static class ByteArrayMultipartFile implements MultipartFile {
        private final String name;
        private final String originalFilename;
        private final String contentType;
        private final byte[] content;

        public ByteArrayMultipartFile(String name, String originalFilename, String contentType, byte[] content) {
            this.name = name;
            this.originalFilename = originalFilename;
            this.contentType = contentType;
            this.content = content;
        }

        @Override
        public String getName() { return name; }
        @Override
        public String getOriginalFilename() { return originalFilename; }
        @Override
        public String getContentType() { return contentType; }
        @Override
        public boolean isEmpty() { return content == null || content.length == 0; }
        @Override
        public long getSize() { return content.length; }
        @Override
        public byte[] getBytes() throws IOException { return content; }
        @Override
        public InputStream getInputStream() throws IOException { return new ByteArrayInputStream(content); }
        @Override
        public void transferTo(java.io.File dest) throws IOException, IllegalStateException {
            throw new UnsupportedOperationException();
        }
    }

    @Data
    public static class ConvexRequest {
        private String path;
        private Map<String, Object> args;
    }

    @PostMapping("/upload")
    public Map<String, String> upload(HttpServletRequest request) throws Exception {
        byte[] bytes = readAllBytes(request.getInputStream());
        String storageId = UUID.randomUUID().toString();
        String contentType = request.getContentType();
        String filename = "file-" + storageId;
        
        tempUploads.put(storageId, new UploadedFile(filename, bytes, contentType));
        
        Map<String, String> res = new HashMap<>();
        res.put("storageId", storageId);
        return res;
    }

    @GetMapping("/skill-version-download")
    public ResponseEntity<byte[]> downloadVersion(@RequestParam String versionId, @RequestParam(required = false) String name, HttpServletRequest request) throws Exception {
        AuthUser user = getOptionalUser(request);
        SkillVersion version = skillVersionMapper.selectById(versionId);
        if (version == null || version.getDeletedAt() != null) {
            return ResponseEntity.notFound().build();
        }
        skillsService.versions(user, version.getSkillId());

        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.tpcoworkhub.entity.SkillVersionFile> query = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
        query.eq(com.tpcoworkhub.entity.SkillVersionFile::getVersionId, versionId).orderByAsc(com.tpcoworkhub.entity.SkillVersionFile::getPath);
        List<com.tpcoworkhub.entity.SkillVersionFile> files = skillVersionFileMapper.selectList(query);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (com.tpcoworkhub.entity.SkillVersionFile file : files) {
                zip.putNextEntry(new ZipEntry(file.getPath()));
                zip.write(file.getContent().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        skillsService.update(new UpdateWrapper<Skills>().eq("id", version.getSkillId())
                .setSql("download_count = COALESCE(download_count, 0) + 1"));

        String filename = (name == null || name.trim().isEmpty() ? "skill" : name.replaceAll("[^a-zA-Z0-9._-]+", "-")) + "-v" + version.getVersion() + ".zip";
        String encoded = URLEncoder.encode(filename, "UTF-8").replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + encoded)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(bytes.toByteArray());
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleException(Exception ex) {
        Map<String, Object> err = new HashMap<>();
        err.put("error", ex.getMessage() != null ? ex.getMessage() : "Internal server error");
        int status = ex instanceof SecurityException ? 403
                   : ex instanceof IllegalArgumentException ? 400
                   : ex instanceof org.springframework.dao.DataIntegrityViolationException ? 409 : 500;
        if (status == 409) err.put("error", "该版本已存在，请刷新后使用新的版本号");
        return ResponseEntity.status(status).body(err);
    }

    @PostMapping("/query")
    public Object query(@RequestBody ConvexRequest request, HttpServletRequest servletRequest) {
        AuthUser user = getOptionalUser(servletRequest);
        String path = request.getPath();
        Map<String, Object> args = request.getArgs() != null ? request.getArgs() : new HashMap<>();

        if ("users:me".equals(path)) {
            if (user == null) {
                return null;
            }
            Users dbUser = usersService.getById(user.getId());
            if (dbUser == null) {
                return null;
            }
            Map<String, Object> userMap = new HashMap<>();
            userMap.put("_id", dbUser.getId());
            userMap.put("_creationTime", dbUser.getCreatedAt());
            userMap.put("username", dbUser.getUsername());
            userMap.put("role", dbUser.getRole());
            userMap.put("name", dbUser.getUsername());
            userMap.put("email", dbUser.getUsername() + "@local.dev");
            return userMap;
        }

        if ("publishers:listMine".equals(path)) {
            if (user == null) {
                return Collections.emptyList();
            }
            Map<String, Object> pub = new HashMap<>();
            pub.put("_id", "pub-" + user.getId());
            pub.put("name", user.getUsername());
            pub.put("displayName", user.getUsername());
            pub.put("role", user.getRole());
            pub.put("isOfficial", "admin".equalsIgnoreCase(user.getRole()));
            return Collections.singletonList(pub);
        }

        if ("publishers:getMyProfileHandle".equals(path)) {
            if (user == null) {
                return null;
            }
            return user.getUsername();
        }

        if ("appMeta:getDeploymentInfo".equals(path)) {
            Map<String, Object> info = new HashMap<>();
            info.put("actualBuildSha", "local-dev-sha");
            info.put("drift", false);
            return info;
        }

        if ("skills:listPublicPageV4".equals(path) || "skills:list".equals(path) || "skills:listPublicTrendingPage".equals(path)) {
            List<Skills> list = skillsService.list(
                new LambdaQueryWrapper<Skills>()
                    .isNull(Skills::getDeletedAt)
                    .orderByDesc(Skills::getUpdatedAt)
            );
            boolean isAdmin = isCurrentAdmin(user);
            List<Map<String, Object>> page = new ArrayList<>();
            for (Skills s : list) {
                boolean isOwner = user != null && user.getId().equals(s.getOwnerUserId());
                boolean isApproved = "approved".equals(s.getApprovalStatus());
                // 首页只展示：已通过审核的公开技能，或是自己的技能（包括待审）
                if (!isApproved && !isOwner && !isAdmin) {
                    continue;
                }
                if (!"public".equals(s.getVisibility()) && !isOwner && !isAdmin) {
                    continue;
                }
                Map<String, Object> entry = new HashMap<>();
                entry.put("skill", mapSkill(s));
                
                if (s.getLatestVersionId() != null) {
                    try {
                        SkillsService.SkillDetail detail = skillsService.detail(user, s.getId());
                        SkillVersion versionObj = detail.getLatestVersion();
                        if (versionObj != null) {
                            entry.put("latestVersion", mapVersion(versionObj, s));
                        }
                    } catch (Exception ignored) {}
                }
                
                Users owner = s.getOwnerUserId() == null ? null : usersService.getById(s.getOwnerUserId());
                if (owner != null) {
                    entry.put("ownerHandle", owner.getUsername());
                    Map<String, Object> oMap = new HashMap<>();
                    oMap.put("_id", owner.getId());
                    oMap.put("username", owner.getUsername());
                    entry.put("owner", oMap);
                }
                page.add(entry);
            }
            Map<String, Object> res = new HashMap<>();
            res.put("page", page);
            res.put("items", page);
            res.put("hasMore", false);
            res.put("nextCursor", null);
            return res;
        }

        if ("skills:getBySlug".equals(path) || "skills:getBySlugForStaff".equals(path)) {
            String skillId = trimToNull(asStringArg(args.get("skillId")));
            String slug = trimToNull(asStringArg(args.get("slug")));
            String ownerHandle = trimToNull(asStringArg(args.get("ownerHandle")));
            Skills s;
            if (skillId != null) {
                s = skillsService.getById(skillId);
                if (s == null || s.getDeletedAt() != null) {
                    return null;
                }
                if (slug != null && !slug.equals(s.getSlug())) {
                    return null;
                }
                if (ownerHandle != null) {
                    Users existingOwner = s.getOwnerUserId() == null ? null : usersService.getById(s.getOwnerUserId());
                    if (existingOwner == null || !ownerHandle.equals(existingOwner.getUsername())) {
                        return null;
                    }
                }
            } else {
                if (slug == null) {
                    return null;
                }
                LambdaQueryWrapper<Skills> query = new LambdaQueryWrapper<Skills>().eq(Skills::getSlug, slug).isNull(Skills::getDeletedAt);
                if (ownerHandle != null) {
                    Users owner = usersService.getOne(new LambdaQueryWrapper<Users>().eq(Users::getUsername, ownerHandle));
                    if (owner != null) {
                        query.eq(Skills::getOwnerUserId, owner.getId());
                    } else {
                        return null;
                    }
                }
                s = skillsService.getOne(query, false);
                if (s == null) {
                    return null;
                }
            }
            
            boolean isOwner = user != null && user.getId().equals(s.getOwnerUserId());
            boolean isAdmin = isCurrentAdmin(user);
            // 待审核和已拒绝的技能，只有作者和管理员可见
            if (!"approved".equals(s.getApprovalStatus()) && !isOwner && !isAdmin) {
                return null;
            }
            if (!"public".equals(s.getVisibility()) && !isOwner && !isAdmin) {
                return null;
            }
            
            Map<String, Object> entry = new HashMap<>();
            entry.put("skill", mapSkill(s));
            
            if (s.getLatestVersionId() != null) {
                try {
                    SkillsService.SkillDetail detail = skillsService.detail(user, s.getId());
                    SkillVersion versionObj = detail.getLatestVersion();
                    if (versionObj != null) {
                        entry.put("latestVersion", mapVersion(versionObj, s));
                    }
                } catch (Exception ignored) {}
            }
            
            Users owner = s.getOwnerUserId() == null ? null : usersService.getById(s.getOwnerUserId());
            if (owner != null) {
                entry.put("ownerHandle", owner.getUsername());
                Map<String, Object> oMap = new HashMap<>();
                oMap.put("_id", owner.getId());
                oMap.put("username", owner.getUsername());
                entry.put("owner", oMap);
            }
            return entry;
        }

        if ("skills:listVersions".equals(path)) {
            String skillId = (String) args.get("skillId");
            if (skillId == null) {
                return Collections.emptyList();
            }
            List<SkillVersion> versions = skillsService.versions(user, skillId);
            Skills parentSkill = skillsService.getById(skillId);
            List<Map<String, Object>> mapped = new ArrayList<>();
            for (SkillVersion v : versions) {
                mapped.add(mapVersion(v, parentSkill));
            }
            return mapped;
        }

        if ("skills:diffVersions".equals(path)) {
            return skillsService.diffVersions(user, requireArg(args, "fromVersionId"), requireArg(args, "toVersionId"));
        }

        if ("skills:getScanReport".equals(path)) {
            return skillsService.scanReport(user, requireArg(args, "versionId"));
        }

        if ("stars:isStarred".equals(path)) {
            return false;
        }

        if ("skills:listPendingReview".equals(path)) {
            if (!isCurrentAdmin(user)) {
                throw new SecurityException("仅管理员可访问");
            }
            List<Skills> list = skillsService.list(
                new LambdaQueryWrapper<Skills>()
                    .isNull(Skills::getDeletedAt)
                    .and(w -> w.eq(Skills::getApprovalStatus, "pending")
                               .or().isNull(Skills::getApprovalStatus))
                    .eq(Skills::getVisibility, "public")
                    .orderByDesc(Skills::getUpdatedAt)
            );
            List<Map<String, Object>> result = new ArrayList<>();
            for (Skills s : list) {
                // 历史数据可能尚未扫描，审核前补扫，保证管理员看到的是当前规则的结果。
                SkillVersion latest = null;
                if (s.getLatestVersionId() != null) {
                    try {
                        latest = skillsService.ensureScanned(s.getLatestVersionId());
                        if (latest != null) {
                            s.setSafetyLevel(latest.getSafetyLevel());
                            s.setSafetyScore(latest.getSafetyScore() == null ? null : latest.getSafetyScore().longValue());
                        }
                    } catch (Exception ignored) {}
                    if (latest == null) {
                        latest = skillVersionMapper.selectById(s.getLatestVersionId());
                    }
                }
                Map<String, Object> entry = new HashMap<>();
                Map<String, Object> skillMap = mapSkill(s);
                skillMap.put("approvalStatus", s.getApprovalStatus());
                entry.put("skill", skillMap);
                if (latest != null) {
                    entry.put("latestVersion", mapVersion(latest, s));
                }
                SkillVersion previousApproved = findPreviousApprovedAuthVersion(s.getId(), latest == null ? null : latest.getId());
                SkillAuthManifest previousManifest = previousApproved == null
                        ? null
                        : SkillAuthManifest.fromJsonOrNull(previousApproved.getAuthManifestJson());
                String latestManifestJson = latest == null ? null : trimToNull(latest.getAuthManifestJson());
                String previousManifestJson = previousApproved == null ? null : trimToNull(previousApproved.getAuthManifestJson());
                entry.put("previousApprovedAuthManifest", previousManifest);
                entry.put("authManifestChanged", !Objects.equals(latestManifestJson, previousManifestJson));
                Users skillOwner = usersService.getById(s.getOwnerUserId());
                if (skillOwner != null) {
                    entry.put("ownerHandle", skillOwner.getUsername());
                    Map<String, Object> oMap = new HashMap<>();
                    oMap.put("_id", skillOwner.getId());
                    oMap.put("username", skillOwner.getUsername());
                    entry.put("owner", oMap);
                }
                result.add(entry);
            }
            return result;
        }

        if ("skills:listAuthVersions".equals(path)) {
            return skillsService.listAuthGrantVersions(user);
        }

        return null;
    }

    @PostMapping("/mutation")
    public Object mutation(@RequestBody ConvexRequest request, HttpServletRequest servletRequest) {
        AuthUser user = getOptionalUser(servletRequest);
        String path = request.getPath();
        Map<String, Object> args = request.getArgs() != null ? request.getArgs() : new HashMap<>();

        if ("users:ensure".equals(path)) {
            if (user == null) {
                throw new IllegalArgumentException("Unauthorized");
            }
            Users dbUser = usersService.getById(user.getId());
            Map<String, Object> userMap = new HashMap<>();
            userMap.put("_id", dbUser.getId());
            userMap.put("username", dbUser.getUsername());
            userMap.put("role", dbUser.getRole());
            return userMap;
        }

        if ("stars:toggle".equals(path)) {
            return true;
        }

        if ("skills:setOwnedSkillSoftDeleted".equals(path)) {
            String id = (String) args.get("skillId");
            if (id == null) {
                throw new IllegalArgumentException("skillId is required");
            }
            skillsService.softDelete(user, id);
            return true;
        }

        if ("uploads:generateUploadUrl".equals(path)) {
            Map<String, Object> urlRes = new HashMap<>();
            urlRes.put("url", "/tpcoworkapi/convex/upload");
            return urlRes;
        }

        if ("skills:approve".equals(path)) {
            boolean acknowledgeRisk = asBooleanArg(args.get("acknowledgeRisk"));
            boolean approveAuthGrant = asBooleanArg(args.get("approveAuthGrant"));
            if (approveAuthGrant) {
                skillsService.approveSkill(user, asStringArg(args.get("skillId")), acknowledgeRisk, true);
            } else {
                skillsService.approveSkill(user, asStringArg(args.get("skillId")), acknowledgeRisk);
            }
            return true;
        }

        if ("skills:revokeAuthGrant".equals(path)) {
            return skillsService.revokeAuthGrant(user, requireArg(args, "versionId"));
        }

        if ("skills:reject".equals(path)) {
            if (!isCurrentAdmin(user)) {
                throw new SecurityException("仅管理员可操作");
            }
            String skillId = (String) args.get("skillId");
            String reason = args.get("reason") == null ? "" : String.valueOf(args.get("reason")).trim();
            if (reason.length() > 512) throw new IllegalArgumentException("拒绝理由不能超过 512 个字符");
            if (skillId == null) throw new IllegalArgumentException("skillId is required");
            Skills s = skillsService.getById(skillId);
            if (s == null || s.getDeletedAt() != null) throw new IllegalArgumentException("技能不存在");
            s.setApprovalStatus("rejected");
            s.setRejectionReason(reason);
            s.setUpdatedAt(System.currentTimeMillis());
            skillsService.updateById(s);
            return true;
        }

        if ("admin:repairHistoricalSummaries".equals(path)) {
            if (!isCurrentAdmin(user)) {
                throw new SecurityException("仅管理员可操作该修复接口");
            }
            skillsService.repairSummaries();
            return true;
        }

        if ("skills:withdrawVersion".equals(path)) {
            return skillsService.withdrawVersion(user, requireArg(args, "versionId"));
        }

        if ("skills:setCurrentVersion".equals(path)) {
            return skillsService.setCurrentVersion(user, requireArg(args, "versionId"));
        }

        if ("skills:rescanVersion".equals(path)) {
            return skillsService.rescanVersion(user, requireArg(args, "versionId"));
        }

        if ("admin:rescanAllVersions".equals(path)) {
            Map<String, Object> res = new HashMap<>();
            res.put("scanned", skillsService.rescanAll(user));
            return res;
        }

        return true;
    }

    @PostMapping("/action")
    public Object action(@RequestBody ConvexRequest request, HttpServletRequest servletRequest) {
        AuthUser user = getOptionalUser(servletRequest);
        String path = request.getPath();
        Map<String, Object> args = request.getArgs() != null ? request.getArgs() : new HashMap<>();

        if ("skills:getReadme".equals(path)) {
            String versionId = (String) args.get("versionId");
            if (versionId == null) {
                throw new IllegalArgumentException("versionId is required");
            }
            SkillsService.FileContent readme = null;
            try {
                readme = skillsService.fileContent(user, versionId, "SKILL.md");
            } catch (Exception ignored) {}
            if (readme == null) {
                try {
                    readme = skillsService.fileContent(user, versionId, "skills.md");
                } catch (Exception ignored) {}
            }
            if (readme == null) {
                throw new IllegalArgumentException("SKILL.md not found");
            }
            Map<String, Object> res = new HashMap<>();
            res.put("path", readme.getPath());
            res.put("text", readme.getContent());
            return res;
        }

        if ("skills:getFileText".equals(path)) {
            String versionId = (String) args.get("versionId");
            String filePath = (String) args.get("path");
            if (versionId == null || filePath == null) {
                throw new IllegalArgumentException("versionId and path are required");
            }
            SkillsService.FileContent fc = skillsService.fileContent(user, versionId, filePath);
            if (fc == null) {
                throw new IllegalArgumentException("File not found");
            }
            Map<String, Object> res = new HashMap<>();
            res.put("path", fc.getPath());
            res.put("text", fc.getContent());
            res.put("size", fc.getSize());
            res.put("sha256", fc.getSha256());
            return res;
        }

        if ("skills:publishVersion".equals(path)) {
            if (user == null) throw new SecurityException("请先登录再发布技能");
            String skillId = trimToNull(asStringArg(args.get("skillId")));
            String ownerHandle = trimToNull(asStringArg(args.get("ownerHandle")));
            if (ownerHandle != null && !user.getUsername().equals(ownerHandle) && !isCurrentAdmin(user)) {
                throw new SecurityException("仅作者本人和管理员可以发布新版本");
            }
            String slug = asStringArg(args.get("slug"));
            String displayName = asStringArg(args.get("displayName"));
            String version = asStringArg(args.get("version"));
            String changelog = asStringArg(args.get("changelog"));
            List<?> filesList = (List<?>) args.get("files");
            if (filesList == null || filesList.isEmpty()) throw new IllegalArgumentException("至少上传一个文件");
            
            SkillsService.PublishRequest publishRequest = new SkillsService.PublishRequest();
            publishRequest.setSkillId(skillId);
            publishRequest.setOwnerHandle(ownerHandle);
            publishRequest.setSlug(slug);
            publishRequest.setDisplayName(displayName);
            publishRequest.setVersion(version);
            publishRequest.setChangelog(changelog);
            publishRequest.setSummary(asStringArg(args.get("summary")));
            publishRequest.setVisibility("public");
            publishRequest.setCategory(asStringArg(args.getOrDefault("category", "general")));
            Object tags = args.get("tags");
            if (tags instanceof List) {
                List<String> tagValues = new ArrayList<>();
                for (Object tag : (List<?>) tags) tagValues.add(String.valueOf(tag));
                publishRequest.setTags(String.join(",", tagValues));
            } else if (tags instanceof String) {
                publishRequest.setTags((String) tags);
            }
            publishRequest.setApprovalStatus("pending");
            publishRequest.setPreserveExistingFiles(asBooleanArg(args.get("preserveExistingFiles")));
            
            List<MultipartFile> multipartFiles = new ArrayList<>();
            for (Object fObj : filesList) {
                Map<?, ?> fMap = (Map<?, ?>) fObj;
                String filePath = (String) fMap.get("path");
                String storageId = (String) fMap.get("storageId");
                String contentType = (String) fMap.get("contentType");
                
                UploadedFile uploaded = tempUploads.get(storageId);
                if (uploaded == null) throw new IllegalArgumentException("上传文件已失效，请重新上传：" + filePath);
                if (uploaded != null) {
                    multipartFiles.add(new ByteArrayMultipartFile(
                        "files",
                        filePath,
                        contentType != null ? contentType : uploaded.contentType,
                        uploaded.bytes
                    ));
                }
            }
            
            SkillsService.PublishResult publishRes = skillsService.publish(
                user,
                publishRequest,
                multipartFiles.toArray(new MultipartFile[0])
            );
            for (Object fObj : filesList) {
                tempUploads.remove(((Map<?, ?>) fObj).get("storageId"));
            }
            
            Map<String, Object> res = new HashMap<>();
            res.put("status", publishRes.getStatus());
            res.put("skillId", publishRes.getSkillId());
            res.put("versionId", publishRes.getVersionId());
            res.put("fingerprint", publishRes.getFingerprint());
            res.put("fileCount", publishRes.getFileCount());
            res.put("safetyLevel", publishRes.getSafetyLevel());
            res.put("safetyScore", publishRes.getSafetyScore());
            res.put("skillName", publishRes.getSkillName());
            return res;
        }

        return null;
    }

    private AuthUser getOptionalUser(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
        return tokenService.verify(token);
    }

    private byte[] readAllBytes(InputStream inputStream) throws Exception {
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        int nRead;
        byte[] data = new byte[1024];
        while ((nRead = inputStream.read(data, 0, data.length)) != -1) {
            buffer.write(data, 0, nRead);
        }
        buffer.flush();
        return buffer.toByteArray();
    }

    private boolean isCurrentAdmin(AuthUser user) {
        if (user == null) {
            return false;
        }
        Users dbUser = usersService.getById(user.getId());
        return dbUser != null && "admin".equalsIgnoreCase(dbUser.getRole());
    }

    private static String asStringArg(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static boolean asBooleanArg(Object value) {
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        return value instanceof String && "true".equalsIgnoreCase(((String) value).trim());
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private Map<String, Object> mapSkill(Skills s) {
        Map<String, Object> m = new HashMap<>();
        m.put("_id", s.getId());
        m.put("slug", s.getSlug());
        m.put("skillName", skillsService.resolveSkillName(s));
        m.put("displayName", s.getDisplayName());
        m.put("summary", s.getSummary());
        m.put("description", s.getDescription());
        m.put("visibility", s.getVisibility());
        m.put("approvalStatus", s.getApprovalStatus());
        m.put("rejectionReason", s.getRejectionReason());
        m.put("createdAt", s.getCreatedAt());
        m.put("updatedAt", s.getUpdatedAt());
        m.put("latestVersionId", s.getLatestVersionId());
        m.put("version", s.getVersion());
        m.put("starCount", s.getStarCount() == null ? 0 : s.getStarCount());
        m.put("downloadCount", s.getDownloadCount() == null ? 0 : s.getDownloadCount());
        m.put("trendingScore", s.getTrendingScore() == null ? 0 : s.getTrendingScore());
        m.put("featured", s.getFeatured() != null && s.getFeatured() == 1L);
        m.put("tags", s.getTags() != null ? Arrays.asList(s.getTags().split(",")) : Collections.emptyList());
        m.put("categories", s.getCategory() != null ? Collections.singletonList(s.getCategory()) : Collections.emptyList());
        m.put("safetyLevel", s.getSafetyLevel());
        m.put("safetyScore", s.getSafetyScore());
        return m;
    }

    private SkillVersion findPreviousApprovedAuthVersion(String skillId, String excludeVersionId) {
        if (skillId == null || skillVersionMapper == null) {
            return null;
        }
        LambdaQueryWrapper<SkillVersion> query = new LambdaQueryWrapper<SkillVersion>()
                .eq(SkillVersion::getSkillId, skillId)
                .isNull(SkillVersion::getDeletedAt)
                .eq(SkillVersion::getAuthGrantStatus, "approved");
        if (excludeVersionId != null) {
            query.ne(SkillVersion::getId, excludeVersionId);
        }
        query.orderByDesc(SkillVersion::getAuthApprovedAt)
                .orderByDesc(SkillVersion::getCreatedAt)
                .last("LIMIT 1");
        return skillVersionMapper.selectOne(query);
    }

    private Map<String, Object> mapVersion(SkillVersion v, Skills parentSkill) {
        Map<String, Object> vMap = new HashMap<>();
        vMap.put("_id", v.getId());
        vMap.put("skillId", v.getSkillId());
        vMap.put("version", v.getVersion());
        vMap.put("readmePath", v.getReadmePath());
        vMap.put("changelog", v.getChangelog());
        vMap.put("fingerprint", v.getFingerprint());
        vMap.put("createdAt", v.getCreatedAt());
        vMap.put("safetyLevel", v.getSafetyLevel());
        vMap.put("safetyScore", v.getSafetyScore());
        vMap.put("scannedAt", v.getScannedAt());
        SkillAuthManifest manifest = v.getAuthManifest() != null
                ? v.getAuthManifest()
                : SkillAuthManifest.fromJsonOrNull(v.getAuthManifestJson());
        String grantStatus = SkillsServiceImpl.normalizeAuthGrantStatus(v.getAuthGrantStatus());
        String attestation = null;
        if ("approved".equals(grantStatus) && parentSkill != null
                && "approved".equals(parentSkill.getApprovalStatus())
                && parentSkill.getDeletedAt() == null && v.getDeletedAt() == null) {
            attestation = v.getAuthAttestation() != null
                    ? v.getAuthAttestation()
                    : skillsService.buildAuthAttestation(parentSkill, v);
        }
        vMap.put("authManifest", manifest);
        vMap.put("authGrantStatus", grantStatus);
        vMap.put("authApprovedBy", v.getAuthApprovedBy());
        vMap.put("authApprovedAt", v.getAuthApprovedAt());
        vMap.put("authAttestation", attestation);
        vMap.put("files", getVersionFiles(v.getId()));
        return vMap;
    }

    private static String requireArg(Map<String, Object> args, String name) {
        Object value = args.get(name);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return (String) value;
    }
}
