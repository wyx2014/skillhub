package com.tpcoworkhub.dto;

import java.util.List;

/** Contracts for client web search proxy and admin provider settings. */
public final class WebSearchDto {
    private WebSearchDto() {
    }

    public static class SearchRequest {
        public String query;
        public Integer maxResults;
    }

    public static class SearchSource {
        public final String url;
        public final String title;
        public final String snippet;
        public final String publishedAt;

        public SearchSource(String url, String title, String snippet, String publishedAt) {
            this.url = url;
            this.title = title;
            this.snippet = snippet;
            this.publishedAt = publishedAt;
        }
    }

    public static class SearchResponse {
        public final List<SearchSource> sources;
        public final boolean truncated;

        public SearchResponse(List<SearchSource> sources, boolean truncated) {
            this.sources = sources;
            this.truncated = truncated;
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

    public static class TestRequest {
        public String provider;
        public String baseUrl;
        public String apiKey;
    }

    public static class TestResponse {
        public final boolean ok;
        public final long latencyMs;
        public final int resultCount;
        public final String message;

        public TestResponse(boolean ok, long latencyMs, int resultCount, String message) {
            this.ok = ok;
            this.latencyMs = latencyMs;
            this.resultCount = resultCount;
            this.message = message;
        }
    }
}
