package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.config.WebSearchProperties;
import com.tpcoworkhub.dto.WebSearchDto.SearchRequest;
import com.tpcoworkhub.dto.WebSearchDto.SearchResponse;
import com.tpcoworkhub.dto.WebSearchDto.SearchSource;
import com.tpcoworkhub.dto.WebSearchDto.TestRequest;
import com.tpcoworkhub.dto.WebSearchDto.TestResponse;
import com.tpcoworkhub.service.WebSearchSettingsService.StoredSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Proxies authenticated web search requests to Bocha or Baidu Qianfan with automatic failover,
 * sliding-window per-user rate limiting, global concurrency capping, and strict redaction.
 */
@Service
public class WebSearchProxyService {
    private static final Logger log = LoggerFactory.getLogger(WebSearchProxyService.class);

    public static final int DEFAULT_MAX_RESULTS = 8;
    public static final int MIN_MAX_RESULTS = 1;
    public static final int MAX_MAX_RESULTS = 20;
    public static final int MAX_QUERY_LENGTH = 500;
    public static final String TEST_QUERY = "TP Cowork";

    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final long RATE_WINDOW_MS = 60_000L;
    private static final int PRUNE_THRESHOLD = 1000;

    private final WebSearchSettingsService settingsService;
    private final ObjectMapper json;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int rateLimitPerMinute;
    private final Proxy outboundProxy;
    private final Semaphore inFlight;
    private final ConcurrentHashMap<String, Deque<Long>> userWindows = new ConcurrentHashMap<>();

    public WebSearchProxyService(WebSearchSettingsService settingsService,
                                 WebSearchProperties properties,
                                 ObjectMapper json) {
        this.settingsService = settingsService;
        this.json = json == null ? new ObjectMapper() : json;
        this.connectTimeoutMs = Math.max(100, properties.getConnectTimeoutMs());
        this.readTimeoutMs = Math.max(100, properties.getReadTimeoutMs());
        this.rateLimitPerMinute = Math.max(1, properties.getRateLimitPerMinute());
        this.inFlight = new Semaphore(Math.max(1, properties.getMaxConcurrency()));
        this.outboundProxy = parseProxy(properties.getProxyUrl());
    }

    public static class WebSearchException extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        public WebSearchException(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public HttpStatus getStatus() {
            return status;
        }

        public String getCode() {
            return code;
        }
    }

    public SearchResponse search(String userId, SearchRequest request) {
        String query = validateQuery(request == null ? null : request.query);
        int maxResults = clampMaxResults(request == null ? null : request.maxResults);

        StoredSettings settings = settingsService.loadSettings();
        if (!settings.isEnabled()) {
            throw disabled();
        }
        List<Candidate> candidates = buildCandidates(settings);
        if (candidates.isEmpty()) {
            throw disabled();
        }
        if (!tryAcquireRateLimit(userId)) {
            throw rateLimited();
        }
        if (!inFlight.tryAcquire()) {
            throw rateLimited();
        }
        try {
            boolean allTimedOut = true;
            for (int i = 0; i < candidates.size(); i++) {
                Candidate candidate = candidates.get(i);
                try {
                    return executeProviderSearch(candidate, query, maxResults);
                } catch (ProviderCallException error) {
                    if (!error.timeout) {
                        allTimedOut = false;
                    }
                    if (i + 1 < candidates.size()) {
                        log.warn("Web search candidate {} failed ({}), failing over to backup",
                                candidate.provider, error.reasonCode);
                    } else {
                        log.warn("Web search candidate {} failed ({}), no more candidates",
                                candidate.provider, error.reasonCode);
                    }
                }
            }
            if (allTimedOut) {
                throw new WebSearchException(HttpStatus.GATEWAY_TIMEOUT,
                        "UPSTREAM_TIMEOUT", "网页搜索暂时不可用，请稍后再试。");
            }
            throw new WebSearchException(HttpStatus.BAD_GATEWAY,
                    "UPSTREAM_FAILED", "网页搜索暂时不可用，请稍后再试。");
        } finally {
            inFlight.release();
        }
    }

    public TestResponse testConnectivity(TestRequest request) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定要测试的搜索通道。");
        }
        String provider = WebSearchSettingsService.validateProvider(request.provider);
        String label = WebSearchSettingsService.PROVIDER_QIANFAN.equals(provider) ? "千帆" : "博查";
        StoredSettings settings = settingsService.loadSettings();

        String baseUrl = (request.baseUrl == null || request.baseUrl.trim().isEmpty())
                ? WebSearchSettingsService.validateBaseUrl(settings.baseUrlFor(provider), label)
                : WebSearchSettingsService.validateBaseUrl(request.baseUrl, label);

        String apiKey = WebSearchSettingsService.validateOptionalApiKey(request.apiKey, label);
        if (apiKey.isEmpty()) {
            String encrypted = settings.encryptedKeyFor(provider);
            if (encrypted == null || encrypted.trim().isEmpty()) {
                return new TestResponse(false, 0L, 0, "请先填写 API Key 或保存密钥后再测试。");
            }
            try {
                apiKey = settingsService.decryptKey(encrypted);
            } catch (IllegalStateException error) {
                return new TestResponse(false, 0L, 0, "已保存的 API Key 无法解密，请重新填写并保存。");
            }
        }

        if (!inFlight.tryAcquire()) {
            return new TestResponse(false, 0L, 0, "当前测试并发已满，请稍后再试。");
        }
        long start = nowMs();
        try {
            Candidate candidate = new Candidate(provider, endpointFor(provider, baseUrl), apiKey);
            SearchResponse response = executeProviderSearch(candidate, TEST_QUERY, 1);
            long latency = Math.max(0L, nowMs() - start);
            int count = response.sources == null ? 0 : response.sources.size();
            String message = count > 0
                    ? "连接成功，已返回 " + count + " 条结果。"
                    : "连接成功，接口响应正常（本次未返回结果）。";
            return new TestResponse(true, latency, count, message);
        } catch (ProviderCallException error) {
            long latency = Math.max(0L, nowMs() - start);
            return new TestResponse(false, latency, 0, testFailureMessage(error));
        } finally {
            inFlight.release();
        }
    }

    private List<Candidate> buildCandidates(StoredSettings settings) {
        String primary = settings.getPrimaryProvider();
        String backup = WebSearchSettingsService.PROVIDER_BOCHA.equals(primary)
                ? WebSearchSettingsService.PROVIDER_QIANFAN
                : WebSearchSettingsService.PROVIDER_BOCHA;
        List<String> order = Arrays.asList(primary, backup);
        List<Candidate> candidates = new ArrayList<>(2);
        for (String provider : order) {
            String encrypted = settings.encryptedKeyFor(provider);
            if (encrypted == null || encrypted.trim().isEmpty()) {
                continue;
            }
            String endpoint;
            try {
                String baseUrl = WebSearchSettingsService.validateBaseUrl(settings.baseUrlFor(provider), provider);
                endpoint = endpointFor(provider, baseUrl);
            } catch (ResponseStatusException error) {
                log.warn("Skipping web search candidate {} due to invalid base URL", provider);
                continue;
            }
            candidates.add(new Candidate(provider, endpoint, null, encrypted));
        }
        return candidates;
    }

    private SearchResponse executeProviderSearch(Candidate candidate, String query, int maxResults)
            throws ProviderCallException {
        String key = candidate.plainKey;
        if (key == null) {
            try {
                key = settingsService.decryptKey(candidate.encryptedKey);
            } catch (IllegalStateException error) {
                throw new ProviderCallException(false, "decrypt_failed", 0);
            }
        }
        if (key == null || key.trim().isEmpty()) {
            throw new ProviderCallException(false, "missing_key", 0);
        }

        byte[] requestBody = buildRequestBody(candidate.provider, query, maxResults);
        HttpURLConnection conn = null;
        try {
            conn = openConnection(URI.create(candidate.endpoint));
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(requestBody.length);
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "TPCoworkHub/1.0");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(requestBody);
            }
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                drainAndClose(conn.getErrorStream());
                throw new ProviderCallException(false, "http_" + status, status);
            }
            byte[] responseBytes;
            try (InputStream in = conn.getInputStream()) {
                responseBytes = readBounded(in, MAX_RESPONSE_BYTES);
            }
            JsonNode root = json.readTree(responseBytes);
            if (WebSearchSettingsService.PROVIDER_QIANFAN.equals(candidate.provider)) {
                return parseQianfanResponse(root, maxResults);
            }
            return parseBochaResponse(root, maxResults);
        } catch (ProviderCallException error) {
            throw error;
        } catch (SocketTimeoutException error) {
            throw new ProviderCallException(true, "timeout", 0);
        } catch (IOException error) {
            throw new ProviderCallException(false, "io_error", 0);
        } catch (RuntimeException error) {
            throw new ProviderCallException(false, "invalid_response", 0);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private byte[] buildRequestBody(String provider, String query, int maxResults) throws ProviderCallException {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            if (WebSearchSettingsService.PROVIDER_QIANFAN.equals(provider)) {
                Map<String, String> message = new LinkedHashMap<>();
                message.put("role", "user");
                message.put("content", query);
                Map<String, Object> filter = new LinkedHashMap<>();
                filter.put("type", "web");
                filter.put("top_k", maxResults);
                body.put("messages", Collections.singletonList(message));
                body.put("search_source", "baidu_search_v2");
                body.put("resource_type_filter", Collections.singletonList(filter));
            } else {
                body.put("query", query);
                body.put("freshness", "noLimit");
                body.put("summary", true);
                body.put("count", maxResults);
            }
            return json.writeValueAsBytes(body);
        } catch (IOException error) {
            throw new ProviderCallException(false, "encode_error", 0);
        }
    }

    static SearchResponse parseBochaResponse(JsonNode root, int maxResults) throws ProviderCallException {
        if (root == null || !root.isObject()) {
            throw new ProviderCallException(false, "invalid_json", 200);
        }
        JsonNode codeNode = root.get("code");
        if (codeNode != null && !codeNode.isNull()) {
            if (!isCodeEqual(codeNode, 200)) {
                throw new ProviderCallException(false, "biz_error", 200);
            }
        }
        JsonNode items = null;
        if (root.path("data").path("webPages").path("value").isArray()) {
            items = root.path("data").path("webPages").path("value");
        } else if (root.path("webPages").path("value").isArray()) {
            items = root.path("webPages").path("value");
        }
        if (items == null) {
            if (root.has("data") && root.get("data").isObject()
                    || (codeNode != null && isCodeEqual(codeNode, 200))) {
                return new SearchResponse(Collections.<SearchSource>emptyList(), false);
            }
            throw new ProviderCallException(false, "invalid_envelope", 200);
        }
        List<SearchSource> collected = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        for (JsonNode item : items) {
            String url = safeHttpUrl(textOrEmpty(item, "url"));
            if (url == null || !seenUrls.add(url)) {
                continue;
            }
            String title = textOrEmpty(item, "name");
            String snippet = firstNonBlank(item, "summary", "snippet");
            String publishedAt = firstNonBlank(item, "datePublished", "dateLastCrawled");
            collected.add(new SearchSource(url, title, snippet, publishedAt));
        }
        return sliceSources(collected, maxResults);
    }

    static SearchResponse parseQianfanResponse(JsonNode root, int maxResults) throws ProviderCallException {
        if (root == null || !root.isObject()) {
            throw new ProviderCallException(false, "invalid_json", 200);
        }
        JsonNode statusNode = root.get("error_code");
        if (statusNode == null || statusNode.isNull()) {
            statusNode = root.get("code");
        }
        if (statusNode != null && !statusNode.isNull()) {
            if (!isCodeEqual(statusNode, 0) && !isCodeEqual(statusNode, 200)) {
                throw new ProviderCallException(false, "biz_error", 200);
            }
        }
        JsonNode refs = root.get("references");
        if (refs == null || !refs.isArray()) {
            if (refs == null && (root.has("request_id") || (statusNode != null && !statusNode.isNull()))) {
                return new SearchResponse(Collections.<SearchSource>emptyList(), false);
            }
            throw new ProviderCallException(false, "invalid_envelope", 200);
        }
        List<SearchSource> collected = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        for (JsonNode item : refs) {
            String url = safeHttpUrl(textOrEmpty(item, "url"));
            if (url == null || !seenUrls.add(url)) {
                continue;
            }
            String title = textOrEmpty(item, "title");
            String snippet = firstNonBlank(item, "content", "snippet");
            String publishedAt = firstNonBlank(item, "date");
            collected.add(new SearchSource(url, title, snippet, publishedAt));
        }
        return sliceSources(collected, maxResults);
    }

    private static SearchResponse sliceSources(List<SearchSource> collected, int maxResults) {
        if (collected.size() > maxResults) {
            return new SearchResponse(new ArrayList<>(collected.subList(0, maxResults)), true);
        }
        return new SearchResponse(collected, false);
    }

    private static boolean isCodeEqual(JsonNode node, int expected) {
        if (node.isIntegralNumber()) {
            return node.canConvertToInt() && node.intValue() == expected;
        }
        if (node.isTextual()) {
            return String.valueOf(expected).equals(node.textValue().trim());
        }
        return false;
    }

    static String endpointFor(String provider, String baseUrl) {
        String base = baseUrl.trim().replaceAll("/+$", "");
        if (WebSearchSettingsService.PROVIDER_QIANFAN.equals(provider)) {
            return base.endsWith("/web_search") ? base : base + "/web_search";
        }
        return base.endsWith("/web-search") ? base : base + "/web-search";
    }

    static String validateQuery(String raw) {
        String query = raw == null ? "" : raw.trim();
        if (query.isEmpty()) {
            throw new WebSearchException(HttpStatus.BAD_REQUEST,
                    "INVALID_REQUEST", "搜索内容不能为空。");
        }
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new WebSearchException(HttpStatus.BAD_REQUEST,
                    "INVALID_REQUEST", "搜索内容过长，请控制在 500 个字符以内。");
        }
        return query;
    }

    static int clampMaxResults(Integer raw) {
        if (raw == null) {
            return DEFAULT_MAX_RESULTS;
        }
        return Math.max(MIN_MAX_RESULTS, Math.min(MAX_MAX_RESULTS, raw.intValue()));
    }

    static String safeHttpUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return null;
            }
            URL url = new URL(trimmed);
            String host = url.getHost();
            if (host == null || host.trim().isEmpty()) {
                return null;
            }
            return trimmed;
        } catch (Exception error) {
            return null;
        }
    }

    private boolean tryAcquireRateLimit(String userId) {
        String key = (userId == null || userId.trim().isEmpty()) ? "_anonymous" : userId;
        long now = nowMs();
        long cutoff = now - RATE_WINDOW_MS;
        Deque<Long> window = userWindows.computeIfAbsent(key, ignored -> new ArrayDeque<Long>());
        boolean allowed;
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst() <= cutoff) {
                window.pollFirst();
            }
            if (window.size() >= rateLimitPerMinute) {
                allowed = false;
            } else {
                window.addLast(now);
                allowed = true;
            }
        }
        if (userWindows.size() > PRUNE_THRESHOLD) {
            pruneExpiredWindows(cutoff);
        }
        return allowed;
    }

    private void pruneExpiredWindows(long cutoff) {
        for (Iterator<Map.Entry<String, Deque<Long>>> it = userWindows.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Deque<Long>> entry = it.next();
            Deque<Long> window = entry.getValue();
            synchronized (window) {
                while (!window.isEmpty() && window.peekFirst() <= cutoff) {
                    window.pollFirst();
                }
                if (window.isEmpty()) {
                    it.remove();
                }
            }
        }
    }

    private static Proxy parseProxy(String proxyUrl) {
        String trimmed = proxyUrl == null ? "" : proxyUrl.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (!"http".equalsIgnoreCase(scheme) || host == null || host.trim().isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("Invalid web search proxy URL");
            }
            int port = uri.getPort() > 0 ? uri.getPort() : 80;
            return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, port));
        } catch (Exception error) {
            throw new IllegalArgumentException("Invalid TPCOWORKHUB_WEB_SEARCH_PROXY_URL configuration");
        }
    }

    protected HttpURLConnection openConnection(URI uri) throws IOException {
        if (outboundProxy != null) {
            return (HttpURLConnection) uri.toURL().openConnection(outboundProxy);
        }
        return (HttpURLConnection) uri.toURL().openConnection();
    }

    protected long nowMs() {
        return System.currentTimeMillis();
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (output.size() + read > maxBytes) {
                throw new IOException("Upstream response exceeded size limit");
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static void drainAndClose(InputStream input) {
        if (input == null) {
            return;
        }
        try (InputStream stream = input) {
            byte[] buf = new byte[1024];
            int remaining = 4096;
            while (remaining > 0) {
                int read = stream.read(buf, 0, Math.min(buf.length, remaining));
                if (read == -1) {
                    break;
                }
                remaining -= read;
            }
        } catch (IOException ignored) {
            // Upstream error bodies are intentionally discarded without logging.
        }
    }

    private static String textOrEmpty(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return "";
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return "";
        }
        return value.asText("").trim();
    }

    private static String firstNonBlank(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = textOrEmpty(node, field);
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static String testFailureMessage(ProviderCallException error) {
        if (error.timeout) {
            return "连接超时，请检查接口地址与网络连通性。";
        }
        if (error.httpStatus == 401 || error.httpStatus == 403) {
            return "鉴权失败，请检查 API Key 是否正确。";
        }
        if (error.httpStatus >= 300 && error.httpStatus < 400) {
            return "接口返回了重定向（HTTP " + error.httpStatus + "），请填写最终直连地址。";
        }
        if (error.httpStatus >= 400) {
            return "连通性测试失败（HTTP " + error.httpStatus + "），请检查接口地址与服务状态。";
        }
        if ("biz_error".equals(error.reasonCode)) {
            return "接口返回异常状态，请检查配置与账号额度。";
        }
        return "连通性测试失败，请检查接口地址与网络连通性。";
    }

    private static WebSearchException disabled() {
        return new WebSearchException(HttpStatus.SERVICE_UNAVAILABLE,
                "WEB_SEARCH_DISABLED", "网页搜索服务暂未开启，请联系管理员。");
    }

    private static WebSearchException rateLimited() {
        return new WebSearchException(HttpStatus.TOO_MANY_REQUESTS,
                "RATE_LIMITED", "当前网页搜索请求较多，请稍后再试。");
    }

    private static final class Candidate {
        private final String provider;
        private final String endpoint;
        private final String plainKey;
        private final String encryptedKey;

        private Candidate(String provider, String endpoint, String plainKey) {
            this(provider, endpoint, plainKey, null);
        }

        private Candidate(String provider, String endpoint, String plainKey, String encryptedKey) {
            this.provider = provider;
            this.endpoint = endpoint;
            this.plainKey = plainKey;
            this.encryptedKey = encryptedKey;
        }
    }

    private static final class ProviderCallException extends Exception {
        private final boolean timeout;
        private final String reasonCode;
        private final int httpStatus;

        private ProviderCallException(boolean timeout, String reasonCode, int httpStatus) {
            super(reasonCode);
            this.timeout = timeout;
            this.reasonCode = reasonCode;
            this.httpStatus = httpStatus;
        }
    }
}
