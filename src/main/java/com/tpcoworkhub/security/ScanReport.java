package com.tpcoworkhub.security;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Result of scanning one skill version. Persisted as JSON in skill_versions.safety_report. */
@Data
public class ScanReport {
    /** Bumped whenever rules change, so stored reports from older rule sets get re-scanned lazily. */
    private String scannerVersion;
    /** safe / warning / danger */
    private String level;
    /** 0-100, higher is safer. */
    private Integer score;
    private Long scannedAt;
    private Integer fileCount;
    /** Finding count per severity, in severity order (critical first). */
    private Map<String, Integer> counts = new LinkedHashMap<>();
    private List<SecurityFinding> findings = new ArrayList<>();
    /** True when findings were capped and the list is incomplete. */
    private boolean truncated;

    public int count(Severity severity) {
        Integer value = counts.get(severity.id());
        return value == null ? 0 : value;
    }
}
