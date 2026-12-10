package com.tpcoworkhub.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Getter;
import lombok.Setter;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Wire DTOs for enterprise Skill Auth target allowlist policy and client-config delivery.
 */
public final class SkillAuthPolicyDto {

    private SkillAuthPolicyDto() {
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TargetRule {
        private String id;
        private String label;
        private List<String> schemes = Collections.singletonList("https");
        private String hostPattern;
        private List<Integer> ports = Collections.emptyList();
        private List<String> pathPrefixes = Collections.singletonList("/");
        private List<String> inject = Arrays.asList("header", "query", "jsonBody");
        private List<String> tokenForms = Arrays.asList("bearer", "raw");
        private boolean enabled = true;

        public void setEnabled(Boolean enabled) {
            this.enabled = enabled == null || enabled.booleanValue();
        }
    }

    @Getter
    @Setter
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PolicyUpdateRequest {
        private List<TargetRule> targets;
    }

    @Getter
    @Setter
    public static class AdminPolicyResponse {
        private int version = 1;
        private String revision;
        private List<TargetRule> targets = Collections.emptyList();
        private String updatedBy;
        private long updatedAt;

        public AdminPolicyResponse() {
        }

        public AdminPolicyResponse(int version, String revision, List<TargetRule> targets,
                                   String updatedBy, long updatedAt) {
            this.version = version;
            this.revision = revision;
            this.targets = targets == null ? Collections.<TargetRule>emptyList() : targets;
            this.updatedBy = updatedBy;
            this.updatedAt = updatedAt;
        }
    }

    @Getter
    @Setter
    public static class ClientConfigView {
        private int version = 1;
        private String revision;
        private List<TargetRule> targets = Collections.emptyList();
        private List<String> revokedVersionIds = Collections.emptyList();

        public ClientConfigView() {
        }

        public ClientConfigView(int version, String revision, List<TargetRule> targets,
                                List<String> revokedVersionIds) {
            this.version = version;
            this.revision = revision;
            this.targets = targets == null ? Collections.<TargetRule>emptyList() : targets;
            this.revokedVersionIds = revokedVersionIds == null ? Collections.<String>emptyList() : revokedVersionIds;
        }
    }
}
