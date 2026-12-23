package com.tpcoworkhub.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Runtime guardrails and optional outbound HTTP proxy for the web search relay. */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "tpcoworkhub.web-search")
public class WebSearchProperties {
    private int connectTimeoutMs = 3000;
    private int readTimeoutMs = 6000;
    private int maxConcurrency = 24;
    private int rateLimitPerMinute = 20;
    private String proxyUrl = "";
}
