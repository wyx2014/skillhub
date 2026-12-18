package com.tpcoworkhub.service;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Repository
public class JdbcClientReleaseRepository implements ClientReleaseRepository {

    private static final int SQL_BATCH_CHUNK_SIZE = 200;

    private static final String RELEASE_COLUMNS =
            "`id`, `platform`, `arch`, `version`, `release_notes`, `file_name`, `storage_path`, "
                    + "`file_size`, `sha256`, `status`, `published_at`, `created_by`, `created_at`, `updated_at`";

    private static final RowMapper<ReleaseRow> RELEASE_MAPPER = new RowMapper<ReleaseRow>() {
        @Override
        public ReleaseRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            long publishedAtRaw = rs.getLong("published_at");
            Long publishedAt = rs.wasNull() ? null : Long.valueOf(publishedAtRaw);
            return new ReleaseRow(
                    rs.getString("id"),
                    rs.getString("platform"),
                    rs.getString("arch"),
                    rs.getString("version"),
                    rs.getString("release_notes"),
                    rs.getString("file_name"),
                    rs.getString("storage_path"),
                    rs.getLong("file_size"),
                    rs.getString("sha256"),
                    rs.getString("status"),
                    publishedAt,
                    rs.getString("created_by"),
                    rs.getLong("created_at"),
                    rs.getLong("updated_at")
            );
        }
    };

    private static final RowMapper<UserRow> USER_MAPPER = new RowMapper<UserRow>() {
        @Override
        public UserRow mapRow(ResultSet rs, int rowNum) throws SQLException {
            return new UserRow(
                    rs.getString("id"),
                    rs.getString("username"),
                    rs.getString("display_name"),
                    rs.getString("department"),
                    rs.getString("role")
            );
        }
    };

    private final JdbcTemplate jdbc;

    public JdbcClientReleaseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public ReleaseRow findById(String id) {
        List<ReleaseRow> rows = jdbc.query(
                "SELECT " + RELEASE_COLUMNS + " FROM `client_releases` WHERE `id` = ?",
                RELEASE_MAPPER, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public ReleaseRow findByTargetAndVersion(String platform, String arch, String version) {
        List<ReleaseRow> rows = jdbc.query(
                "SELECT " + RELEASE_COLUMNS
                        + " FROM `client_releases` WHERE `platform` = ? AND `arch` = ? AND `version` = ?",
                RELEASE_MAPPER, platform, arch, version);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public long countReleases(String platform, String arch) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM `client_releases` WHERE `status` <> 'purged'");
        List<Object> params = new ArrayList<>();
        if (platform != null && !platform.isEmpty()) {
            sql.append(" AND `platform` = ?");
            params.add(platform);
        }
        if (arch != null && !arch.isEmpty()) {
            sql.append(" AND `arch` = ?");
            params.add(arch);
        }
        Long count = jdbc.queryForObject(sql.toString(), Long.class, params.toArray());
        return count == null ? 0L : count.longValue();
    }

    @Override
    public List<ReleaseRow> listReleasesPage(String platform, String arch, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                "SELECT " + RELEASE_COLUMNS + " FROM `client_releases` WHERE `status` <> 'purged'");
        List<Object> params = new ArrayList<>();
        if (platform != null && !platform.isEmpty()) {
            sql.append(" AND `platform` = ?");
            params.add(platform);
        }
        if (arch != null && !arch.isEmpty()) {
            sql.append(" AND `arch` = ?");
            params.add(arch);
        }
        sql.append(" ORDER BY `created_at` DESC, `id` DESC LIMIT ? OFFSET ?");
        params.add(Integer.valueOf(limit));
        params.add(Integer.valueOf(offset));
        return jdbc.query(sql.toString(), RELEASE_MAPPER, params.toArray());
    }

    @Override
    public List<ReleaseRow> listByTargetOrderedByCreatedDesc(String platform, String arch) {
        return jdbc.query(
                "SELECT " + RELEASE_COLUMNS
                        + " FROM `client_releases` WHERE `platform` = ? AND `arch` = ?"
                        + " ORDER BY `created_at` DESC, `id` DESC",
                RELEASE_MAPPER, platform, arch);
    }

    @Override
    public List<ReleaseRow> listRetainedByTargetOrderedByCreatedDesc(String platform, String arch) {
        return jdbc.query(
                "SELECT " + RELEASE_COLUMNS
                        + " FROM `client_releases` WHERE `platform` = ? AND `arch` = ? AND `status` <> 'purged'"
                        + " ORDER BY `created_at` DESC, `id` DESC",
                RELEASE_MAPPER, platform, arch);
    }

    @Override
    public List<ReleaseRow> listActiveCandidatesForUser(String platform, String arch, String userId) {
        return jdbc.query(
                "SELECT r.`id`, r.`platform`, r.`arch`, r.`version`, r.`release_notes`, r.`file_name`, "
                        + "r.`storage_path`, r.`file_size`, r.`sha256`, r.`status`, r.`published_at`, "
                        + "r.`created_by`, r.`created_at`, r.`updated_at` "
                        + "FROM `client_releases` r "
                        + "LEFT JOIN `client_release_gray_users` g "
                        + "ON g.`release_id` = r.`id` AND g.`user_id` = ? "
                        + "WHERE r.`platform` = ? AND r.`arch` = ? "
                        + "AND (r.`status` = 'published' OR (r.`status` = 'gray' AND g.`user_id` IS NOT NULL))",
                RELEASE_MAPPER, userId, platform, arch);
    }

    @Override
    public List<ReleaseRow> listActiveReleasesByTarget(String platform, String arch) {
        return jdbc.query(
                "SELECT " + RELEASE_COLUMNS
                        + " FROM `client_releases` WHERE `platform` = ? AND `arch` = ? "
                        + "AND `status` IN ('published', 'gray')",
                RELEASE_MAPPER, platform, arch);
    }

    @Override
    public List<String> listOfficialVersionsByTarget(String platform, String arch) {
        return jdbc.queryForList(
                "SELECT DISTINCT `version` FROM `client_releases` "
                        + "WHERE `platform` = ? AND `arch` = ? "
                        + "AND `status` IN ('published', 'archived', 'purged') "
                        + "AND `published_at` IS NOT NULL",
                String.class, platform, arch);
    }

    @Override
    public void insertRelease(ReleaseRow row) {
        jdbc.update(
                "INSERT INTO `client_releases` (" + RELEASE_COLUMNS + ") "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.getId(), row.getPlatform(), row.getArch(), row.getVersion(), row.getReleaseNotes(),
                row.getFileName(), row.getStoragePath(), Long.valueOf(row.getFileSize()), row.getSha256(),
                row.getStatus(), row.getPublishedAt(), row.getCreatedBy(),
                Long.valueOf(row.getCreatedAt()), Long.valueOf(row.getUpdatedAt()));
    }

    @Override
    public void updateReleaseNotes(String id, String releaseNotes, long updatedAt) {
        jdbc.update(
                "UPDATE `client_releases` SET `release_notes` = ?, `updated_at` = ? WHERE `id` = ?",
                releaseNotes, Long.valueOf(updatedAt), id);
    }

    @Override
    public void updateReleaseStatus(String id, String status, Long publishedAt, long updatedAt) {
        jdbc.update(
                "UPDATE `client_releases` SET `status` = ?, `published_at` = ?, `updated_at` = ? WHERE `id` = ?",
                status, publishedAt, Long.valueOf(updatedAt), id);
    }

    @Override
    public void archiveOtherPublished(String platform, String arch, String excludeReleaseId, long updatedAt) {
        jdbc.update(
                "UPDATE `client_releases` SET `status` = 'archived', `updated_at` = ? "
                        + "WHERE `platform` = ? AND `arch` = ? AND `status` = 'published' AND `id` <> ?",
                Long.valueOf(updatedAt), platform, arch, excludeReleaseId);
    }

    @Override
    public boolean deleteRelease(String id) {
        return jdbc.update("DELETE FROM `client_releases` WHERE `id` = ?", id) > 0;
    }

    @Override
    public Map<String, Integer> countGrayUsersByReleaseIds(Collection<String> releaseIds) {
        if (releaseIds == null || releaseIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<String> ids = new ArrayList<>(releaseIds);
        Map<String, Integer> counts = new HashMap<>();
        for (int start = 0; start < ids.size(); start += SQL_BATCH_CHUNK_SIZE) {
            List<String> chunk = ids.subList(start, Math.min(ids.size(), start + SQL_BATCH_CHUNK_SIZE));
            String sql = "SELECT `release_id`, COUNT(*) AS `cnt` FROM `client_release_gray_users` "
                    + "WHERE `release_id` IN (" + placeholders(chunk.size()) + ") GROUP BY `release_id`";
            Map<String, Integer> part = jdbc.query(sql, new ResultSetExtractor<Map<String, Integer>>() {
                @Override
                public Map<String, Integer> extractData(ResultSet rs) throws SQLException, DataAccessException {
                    Map<String, Integer> map = new HashMap<>();
                    while (rs.next()) {
                        map.put(rs.getString("release_id"), Integer.valueOf(rs.getInt("cnt")));
                    }
                    return map;
                }
            }, chunk.toArray());
            if (part != null) {
                counts.putAll(part);
            }
        }
        return counts;
    }

    @Override
    public int countGrayUsers(String releaseId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `client_release_gray_users` WHERE `release_id` = ?",
                Integer.class, releaseId);
        return count == null ? 0 : count.intValue();
    }

    @Override
    public boolean isGrayUser(String releaseId, String userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM `client_release_gray_users` WHERE `release_id` = ? AND `user_id` = ?",
                Integer.class, releaseId, userId);
        return count != null && count.intValue() > 0;
    }

    @Override
    public List<UserRow> listGrayUsers(String releaseId) {
        return jdbc.query(
                "SELECT u.`id`, u.`username`, u.`display_name`, u.`department`, u.`role` "
                        + "FROM `client_release_gray_users` g "
                        + "INNER JOIN `users` u ON u.`id` = g.`user_id` "
                        + "WHERE g.`release_id` = ? "
                        + "ORDER BY u.`username` ASC, u.`id` ASC",
                USER_MAPPER, releaseId);
    }

    @Override
    public List<String> listGrayUserIds(String releaseId) {
        return jdbc.queryForList(
                "SELECT `user_id` FROM `client_release_gray_users` WHERE `release_id` = ?",
                String.class, releaseId);
    }

    @Override
    public void replaceGrayUsers(final String releaseId, List<String> userIds, final long createdAt) {
        deleteGrayUsersByReleaseId(releaseId);
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        for (int start = 0; start < userIds.size(); start += SQL_BATCH_CHUNK_SIZE) {
            final List<String> chunk = userIds.subList(start, Math.min(userIds.size(), start + SQL_BATCH_CHUNK_SIZE));
            jdbc.batchUpdate(
                    "INSERT IGNORE INTO `client_release_gray_users` (`release_id`, `user_id`, `created_at`) VALUES (?, ?, ?)",
                    new BatchPreparedStatementSetter() {
                        @Override
                        public void setValues(PreparedStatement ps, int i) throws SQLException {
                            ps.setString(1, releaseId);
                            ps.setString(2, chunk.get(i));
                            ps.setLong(3, createdAt);
                        }

                        @Override
                        public int getBatchSize() {
                            return chunk.size();
                        }
                    });
        }
    }

    @Override
    public void deleteGrayUsersByReleaseId(String releaseId) {
        jdbc.update("DELETE FROM `client_release_gray_users` WHERE `release_id` = ?", releaseId);
    }

    @Override
    public long countUsers(String query) {
        boolean hasQuery = query != null && !query.isEmpty();
        Long count;
        if (!hasQuery) {
            count = jdbc.queryForObject("SELECT COUNT(*) FROM `users`", Long.class);
        } else {
            String pattern = "%" + escapeLike(query) + "%";
            count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM `users` "
                            + "WHERE `username` LIKE ? ESCAPE '\\\\' "
                            + "OR `display_name` LIKE ? ESCAPE '\\\\' "
                            + "OR `department` LIKE ? ESCAPE '\\\\'",
                    Long.class, pattern, pattern, pattern);
        }
        return count == null ? 0L : count.longValue();
    }

    @Override
    public List<UserRow> listUsersPage(String query, int limit, int offset) {
        boolean hasQuery = query != null && !query.isEmpty();
        if (!hasQuery) {
            return jdbc.query(
                    "SELECT `id`, `username`, `display_name`, `department`, `role` "
                            + "FROM `users` ORDER BY `username` ASC, `id` ASC LIMIT ? OFFSET ?",
                    USER_MAPPER, Integer.valueOf(limit), Integer.valueOf(offset));
        }
        String pattern = "%" + escapeLike(query) + "%";
        return jdbc.query(
                "SELECT `id`, `username`, `display_name`, `department`, `role` "
                        + "FROM `users` "
                        + "WHERE `username` LIKE ? ESCAPE '\\\\' "
                        + "OR `display_name` LIKE ? ESCAPE '\\\\' "
                        + "OR `department` LIKE ? ESCAPE '\\\\' "
                        + "ORDER BY `username` ASC, `id` ASC LIMIT ? OFFSET ?",
                USER_MAPPER, pattern, pattern, pattern, Integer.valueOf(limit), Integer.valueOf(offset));
    }

    @Override
    public List<UserRow> findUsersByIds(Collection<String> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> list = new ArrayList<>(userIds);
        List<UserRow> result = new ArrayList<>(list.size());
        for (int start = 0; start < list.size(); start += SQL_BATCH_CHUNK_SIZE) {
            List<String> chunk = list.subList(start, Math.min(list.size(), start + SQL_BATCH_CHUNK_SIZE));
            String sql = "SELECT `id`, `username`, `display_name`, `department`, `role` "
                    + "FROM `users` WHERE `id` IN (" + placeholders(chunk.size()) + ")";
            result.addAll(jdbc.query(sql, USER_MAPPER, chunk.toArray()));
        }
        return result;
    }

    private static String placeholders(int count) {
        StringBuilder sb = new StringBuilder(count * 2);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('?');
        }
        return sb.toString();
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
