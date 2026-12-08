package com.tpcoworkhub.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.tpcoworkhub.dto.SkillAuthPolicyDto;
import lombok.Getter;
import lombok.Setter;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** No generated toString: HTTP debug logging must not stringify the usable model key. */
@Getter
@Setter
public class ClientModelConfiguration {
    private int version = 1;
    private String userId;
    private String baseURL = "";
    private String apiKey = "";
    private List<Map<String, Object>> models = Collections.emptyList();
    private String defaultModel = "";
    private String quotaStatus = "not_configured";
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String assignmentReason;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String fallbackRevision;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private SkillAuthPolicyDto.ClientConfigView skillAuth;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean mcpManaged;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String mcpRevision;
}
