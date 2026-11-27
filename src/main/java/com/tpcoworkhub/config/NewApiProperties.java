package com.tpcoworkhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Server-only credentials for account-scoped token lookup and optional per-user overrides. */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "tpcoworkhub.new-api")
public class NewApiProperties {
    private String apiUrl = "";
    private String publicBaseUrl = "";
    private String managementToken = "";
    private int managementUserId;
    private String bindingsJson = "{}";
    private String defaultModel = "";
    private int timeoutMs = 4000;
}
