package com.tpcoworkhub.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Request and response DTOs for desktop client release management and update check contracts. */
public final class ClientReleaseDto {

    private ClientReleaseDto() {
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UploadInitRequest {
        private String platform;
        private String arch;
        private String fileName;
        private Long fileSize;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UploadInitResponse {
        private String uploadId;
        private long chunkSize;
        private int totalChunks;
        private String fileName;
        private String platform;
        private String arch;
        private long fileSize;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChunkUploadResponse {
        private String uploadId;
        private int index;
        private long size;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class UploadCompleteRequest {
        private String version;
        private String releaseNotes;
        private Integer totalChunks;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReleaseUpdateRequest {
        private String releaseNotes;
        private List<String> grayUserIds;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReleasePublishRequest {
        private String mode;
        private List<String> grayUserIds;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GrayUserView {
        private String id;
        private String username;
        private String displayName;
        private String department;
        private String role;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReleaseAdminItem {
        private String id;
        private String platform;
        private String arch;
        private String version;
        private String releaseNotes;
        private String fileName;
        private long fileSize;
        private String sha256;
        private String status;
        private Long publishedAt;
        private String createdBy;
        private long createdAt;
        private long updatedAt;
        private int grayUserCount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReleaseAdminDetail {
        private String id;
        private String platform;
        private String arch;
        private String version;
        private String releaseNotes;
        private String fileName;
        private long fileSize;
        private String sha256;
        private String status;
        private Long publishedAt;
        private String createdBy;
        private long createdAt;
        private long updatedAt;
        private int grayUserCount;
        private List<String> grayUserIds;
        private List<GrayUserView> grayUsers;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReleasePageView {
        private List<ReleaseAdminItem> items;
        private long total;
        private int page;
        private int size;
        private int totalPages;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ReleaseUserPageView {
        private List<GrayUserView> items;
        private long total;
        private int page;
        private int pageSize;
        private int totalPages;
    }

    public static class ClientReleaseInfo {
        private final String id;
        private final String version;
        private final String platform;
        private final String arch;
        private final String fileName;
        private final long fileSize;
        private final String sha256;
        private final String releaseNotes;
        private final Long publishedAt;
        @JsonProperty("isGray")
        private final boolean gray;

        public ClientReleaseInfo(
                String id,
                String version,
                String platform,
                String arch,
                String fileName,
                long fileSize,
                String sha256,
                String releaseNotes,
                Long publishedAt,
                boolean gray) {
            this.id = id;
            this.version = version;
            this.platform = platform;
            this.arch = arch;
            this.fileName = fileName;
            this.fileSize = fileSize;
            this.sha256 = sha256;
            this.releaseNotes = releaseNotes;
            this.publishedAt = publishedAt;
            this.gray = gray;
        }

        public String getId() {
            return id;
        }

        public String getVersion() {
            return version;
        }

        public String getPlatform() {
            return platform;
        }

        public String getArch() {
            return arch;
        }

        public String getFileName() {
            return fileName;
        }

        public long getFileSize() {
            return fileSize;
        }

        public String getSha256() {
            return sha256;
        }

        public String getReleaseNotes() {
            return releaseNotes;
        }

        public Long getPublishedAt() {
            return publishedAt;
        }

        @JsonProperty("isGray")
        public boolean isGray() {
            return gray;
        }
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ClientReleaseCheckResponse {
        private boolean hasUpdate;
        private ClientReleaseInfo release;
        private boolean forceUpdate;
        private int versionsBehind;
    }
}
