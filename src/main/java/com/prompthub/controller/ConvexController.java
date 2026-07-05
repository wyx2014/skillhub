package com.prompthub.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.prompthub.auth.AuthUser;
import com.prompthub.auth.TokenService;
import com.prompthub.entity.SkillVersion;
import com.prompthub.entity.Skills;
import com.prompthub.entity.Users;
import com.prompthub.service.SkillsService;
import com.prompthub.service.UsersService;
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
@RequestMapping("/api/convex")
public class ConvexController {

    @Autowired
    private SkillsService skillsService;

    @Autowired
    private UsersService usersService;

    @Autowired
    private TokenService tokenService;

    @Autowired
    private com.prompthub.mapper.SkillVersionFileMapper skillVersionFileMapper;

    @Autowired
    private com.prompthub.mapper.SkillVersionMapper skillVersionMapper;

    private static final Map<String, UploadedFile> tempUploads = new ConcurrentHashMap<>();

    private List<Map<String, Object>> getVersionFiles(String versionId) {
        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.prompthub.entity.SkillVersionFile> query = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
        query.eq(com.prompthub.entity.SkillVersionFile::getVersionId, versionId).orderByAsc(com.prompthub.entity.SkillVersionFile::getPath);
        List<com.prompthub.entity.SkillVersionFile> dbFiles = skillVersionFileMapper.selectList(query);
        List<Map<String, Object>> filesList = new ArrayList<>();
        for (com.prompthub.entity.SkillVersionFile f : dbFiles) {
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

        com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.prompthub.entity.SkillVersionFile> query = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>();
        query.eq(com.prompthub.entity.SkillVersionFile::getVersionId, versionId).orderByAsc(com.prompthub.entity.SkillVersionFile::getPath);
        List<com.prompthub.entity.SkillVersionFile> files = skillVersionFileMapper.selectList(query);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (com.prompthub.entity.SkillVersionFile file : files) {
                zip.putNextEntry(new ZipEntry(file.getPath()));
                zip.write(file.getContent().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }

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
                   : ex instanceof IllegalArgumentException ? 400 : 500;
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
            List<Map<String, Object>> page = new ArrayList<>();
            for (Skills s : list) {
                boolean isOwner = user != null && user.getId().equals(s.getOwnerUserId());
                boolean isAdmin = user != null && "admin".equalsIgnoreCase(user.getRole());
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
                            Map<String, Object> vMap = new HashMap<>();
                            vMap.put("_id", versionObj.getId());
                            vMap.put("version", versionObj.getVersion());
                            vMap.put("readmePath", versionObj.getReadmePath());
                            vMap.put("changelog", versionObj.getChangelog());
                            vMap.put("fingerprint", versionObj.getFingerprint());
                            vMap.put("createdAt", versionObj.getCreatedAt());
                            vMap.put("files", getVersionFiles(versionObj.getId()));
                            entry.put("latestVersion", vMap);
                        }
                    } catch (Exception ignored) {}
                }
                
                Users owner = usersService.getById(s.getOwnerUserId());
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
            String slug = (String) args.get("slug");
            String ownerHandle = (String) args.get("ownerHandle");
            if (slug == null) {
                return null;
            }
            
            LambdaQueryWrapper<Skills> query = new LambdaQueryWrapper<Skills>().eq(Skills::getSlug, slug).isNull(Skills::getDeletedAt);
            if (ownerHandle != null && !ownerHandle.isEmpty()) {
                Users owner = usersService.getOne(new LambdaQueryWrapper<Users>().eq(Users::getUsername, ownerHandle));
                if (owner != null) {
                    query.eq(Skills::getOwnerUserId, owner.getId());
                }
            }
            Skills s = skillsService.getOne(query, false);
            if (s == null) {
                return null;
            }
            
            boolean isOwner = user != null && user.getId().equals(s.getOwnerUserId());
            boolean isAdmin = user != null && "admin".equalsIgnoreCase(user.getRole());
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
                        Map<String, Object> vMap = new HashMap<>();
                        vMap.put("_id", versionObj.getId());
                        vMap.put("version", versionObj.getVersion());
                        vMap.put("readmePath", versionObj.getReadmePath());
                        vMap.put("changelog", versionObj.getChangelog());
                        vMap.put("fingerprint", versionObj.getFingerprint());
                        vMap.put("createdAt", versionObj.getCreatedAt());
                        vMap.put("files", getVersionFiles(versionObj.getId()));
                        entry.put("latestVersion", vMap);
                    }
                } catch (Exception ignored) {}
            }
            
            Users owner = usersService.getById(s.getOwnerUserId());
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
            List<Map<String, Object>> mapped = new ArrayList<>();
            for (SkillVersion v : versions) {
                Map<String, Object> vMap = new HashMap<>();
                vMap.put("_id", v.getId());
                vMap.put("skillId", v.getSkillId());
                vMap.put("version", v.getVersion());
                vMap.put("readmePath", v.getReadmePath());
                vMap.put("changelog", v.getChangelog());
                vMap.put("fingerprint", v.getFingerprint());
                vMap.put("createdAt", v.getCreatedAt());
                vMap.put("files", getVersionFiles(v.getId()));
                mapped.add(vMap);
            }
            return mapped;
        }

        if ("stars:isStarred".equals(path)) {
            return false;
        }

        if ("skills:listPendingReview".equals(path)) {
            if (user == null || !"admin".equalsIgnoreCase(user.getRole())) {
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
                Map<String, Object> entry = new HashMap<>();
                Map<String, Object> skillMap = mapSkill(s);
                skillMap.put("approvalStatus", s.getApprovalStatus());
                entry.put("skill", skillMap);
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
            urlRes.put("url", "/api/convex/upload");
            return urlRes;
        }

        if ("skills:approve".equals(path)) {
            if (user == null || !"admin".equalsIgnoreCase(user.getRole())) {
                throw new SecurityException("仅管理员可操作");
            }
            String skillId = (String) args.get("skillId");
            if (skillId == null) throw new IllegalArgumentException("skillId is required");
            Skills s = skillsService.getById(skillId);
            if (s == null || s.getDeletedAt() != null) throw new IllegalArgumentException("技能不存在");
            s.setApprovalStatus("approved");
            s.setUpdatedAt(System.currentTimeMillis());
            skillsService.updateById(s);
            return true;
        }

        if ("skills:reject".equals(path)) {
            if (user == null || !"admin".equalsIgnoreCase(user.getRole())) {
                throw new SecurityException("仅管理员可操作");
            }
            String skillId = (String) args.get("skillId");
            String reason = (String) args.getOrDefault("reason", "");
            if (skillId == null) throw new IllegalArgumentException("skillId is required");
            Skills s = skillsService.getById(skillId);
            if (s == null || s.getDeletedAt() != null) throw new IllegalArgumentException("技能不存在");
            s.setApprovalStatus("rejected");
            s.setUpdatedAt(System.currentTimeMillis());
            skillsService.updateById(s);
            return true;
        }

        if ("admin:repairHistoricalSummaries".equals(path)) {
            if (user == null || !"admin".equalsIgnoreCase(user.getRole())) {
                throw new SecurityException("仅管理员可操作该修复接口");
            }
            skillsService.repairSummaries();
            return true;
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
            String slug = (String) args.get("slug");
            String displayName = (String) args.get("displayName");
            String version = (String) args.get("version");
            String changelog = (String) args.get("changelog");
            List<?> filesList = (List<?>) args.get("files");
            
            SkillsService.PublishRequest publishRequest = new SkillsService.PublishRequest();
            publishRequest.setSlug(slug);
            publishRequest.setDisplayName(displayName);
            publishRequest.setVersion(version);
            publishRequest.setChangelog(changelog);
            publishRequest.setVisibility("public");
            publishRequest.setCategory("general");
            publishRequest.setApprovalStatus("pending");
            
            List<MultipartFile> multipartFiles = new ArrayList<>();
            for (Object fObj : filesList) {
                Map<?, ?> fMap = (Map<?, ?>) fObj;
                String filePath = (String) fMap.get("path");
                String storageId = (String) fMap.get("storageId");
                String contentType = (String) fMap.get("contentType");
                
                UploadedFile uploaded = tempUploads.get(storageId);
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
            
            Map<String, Object> res = new HashMap<>();
            res.put("status", publishRes.getStatus());
            res.put("skillId", publishRes.getSkillId());
            res.put("versionId", publishRes.getVersionId());
            res.put("fingerprint", publishRes.getFingerprint());
            res.put("fileCount", publishRes.getFileCount());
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

    private Map<String, Object> mapSkill(Skills s) {
        Map<String, Object> m = new HashMap<>();
        m.put("_id", s.getId());
        m.put("slug", s.getSlug());
        m.put("displayName", s.getDisplayName());
        m.put("summary", s.getSummary());
        m.put("description", s.getDescription());
        m.put("visibility", s.getVisibility());
        m.put("approvalStatus", s.getApprovalStatus());
        m.put("createdAt", s.getCreatedAt());
        m.put("updatedAt", s.getUpdatedAt());
        m.put("tags", s.getTags() != null ? Arrays.asList(s.getTags().split(",")) : Collections.emptyList());
        m.put("categories", s.getCategory() != null ? Collections.singletonList(s.getCategory()) : Collections.emptyList());
        return m;
    }
}
