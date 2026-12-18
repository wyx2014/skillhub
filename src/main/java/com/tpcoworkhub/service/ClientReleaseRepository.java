package com.tpcoworkhub.service;

import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Persistence abstraction for client_releases and client_release_gray_users. */
public interface ClientReleaseRepository {

    @Data
    @AllArgsConstructor
    class ReleaseRow {
        private String id;
        private String platform;
        private String arch;
        private String version;
        private String releaseNotes;
        private String fileName;
        private String storagePath;
        private long fileSize;
        private String sha256;
        private String status;
        private Long publishedAt;
        private String createdBy;
        private long createdAt;
        private long updatedAt;
    }

    @Data
    @AllArgsConstructor
    class UserRow {
        private String id;
        private String username;
        private String displayName;
        private String department;
        private String role;
    }

    ReleaseRow findById(String id);

    ReleaseRow findByTargetAndVersion(String platform, String arch, String version);

    /** Counts releases visible in the admin list (excluding {@code purged} history-only records). */
    long countReleases(String platform, String arch);

    /** Lists releases visible in the admin list (excluding {@code purged} history-only records). */
    List<ReleaseRow> listReleasesPage(String platform, String arch, int limit, int offset);

    List<ReleaseRow> listByTargetOrderedByCreatedDesc(String platform, String arch);

    /** Returns releases still occupying package storage ({@code status <> 'purged'}) ordered newest first. */
    List<ReleaseRow> listRetainedByTargetOrderedByCreatedDesc(String platform, String arch);

    /** Returns all published releases plus gray releases targeting userId for (platform, arch). */
    List<ReleaseRow> listActiveCandidatesForUser(String platform, String arch, String userId);

    /** Returns all active ({@code published} or {@code gray}) releases for {@code (platform, arch)}. */
    List<ReleaseRow> listActiveReleasesByTarget(String platform, String arch);

    /**
     * Returns official release versions ({@code published}, {@code archived}, or {@code purged} with non-null
     * {@code published_at}) for {@code (platform, arch)}, excluding {@code draft}, {@code gray}, and {@code withdrawn}.
     */
    List<String> listOfficialVersionsByTarget(String platform, String arch);

    void insertRelease(ReleaseRow row);

    void updateReleaseNotes(String id, String releaseNotes, long updatedAt);

    void updateReleaseStatus(String id, String status, Long publishedAt, long updatedAt);

    void archiveOtherPublished(String platform, String arch, String excludeReleaseId, long updatedAt);

    boolean deleteRelease(String id);

    Map<String, Integer> countGrayUsersByReleaseIds(Collection<String> releaseIds);

    int countGrayUsers(String releaseId);

    boolean isGrayUser(String releaseId, String userId);

    List<UserRow> listGrayUsers(String releaseId);

    List<String> listGrayUserIds(String releaseId);

    void replaceGrayUsers(String releaseId, List<String> userIds, long createdAt);

    void deleteGrayUsersByReleaseId(String releaseId);

    long countUsers(String query);

    List<UserRow> listUsersPage(String query, int limit, int offset);

    List<UserRow> findUsersByIds(Collection<String> userIds);
}
