package com.tpcoworkhub.dto;

import java.util.List;

/** Contracts for client web search config delivery and admin provider settings. */
public final class WebSearchDto {
    private WebSearchDto() {
    }

    public static class ClientProviderConfig {
        public final String id;
        public final String baseUrl;
        public final String apiKey;

        public ClientProviderConfig(String id, String baseUrl, String apiKey) {
            this.id = id;
            this.baseUrl = baseUrl;
            this.apiKey = apiKey;
        }
    }

    public static class ClientConfigResponse {
        public final boolean enabled;
        public final String primary;
        public final List<ClientProviderConfig> providers;

        public ClientConfigResponse(boolean enabled, String primary, List<ClientProviderConfig> providers) {
            this.enabled = enabled;
            this.primary = primary;
            this.providers = providers;
        }
    }

    public static class ErrorResponse {
        public final String code;
        public final String message;

        public ErrorResponse(String code, String message) {
            this.code = code;
            this.message = message;
        }
    }

    public static class ProviderView {
        public final String baseUrl;
        public final boolean hasApiKey;

        public ProviderView(String baseUrl, boolean hasApiKey) {
            this.baseUrl = baseUrl;
            this.hasApiKey = hasApiKey;
        }
    }

    /** Public admin view; never exposes plaintext keys, encrypted blobs, or internal revision. */
    public static class AdminSettingsView {
        public final boolean enabled;
        public final String primaryProvider;
        public final ProviderView bocha;
        public final ProviderView qianfan;

        public AdminSettingsView(boolean enabled, String primaryProvider,
                                 ProviderView bocha, ProviderView qianfan) {
            this.enabled = enabled;
            this.primaryProvider = primaryProvider;
            this.bocha = bocha;
            this.qianfan = qianfan;
        }
    }

    public static class ProviderUpdateInput {
        public String baseUrl;
        public String apiKey;
        public Boolean clearApiKey;
    }

    public static class AdminSettingsUpdate {
        public Boolean enabled;
        public String primaryProvider;
        public ProviderUpdateInput bocha;
        public ProviderUpdateInput qianfan;
    }
}
