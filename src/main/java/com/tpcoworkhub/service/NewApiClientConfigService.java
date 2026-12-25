package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.config.NewApiProperties;
import com.tpcoworkhub.entity.Users;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

@Service
public class NewApiClientConfigService {
    private static final Logger log = LoggerFactory.getLogger(NewApiClientConfigService.class);
    private static final int TOKEN_SEARCH_PAGE_SIZE = 100;
    private static final int MAX_TOKEN_SEARCH_RESULTS = 1000;
    private final NewApiProperties settings;
    private final JsonNode bindings;
    private final RestTemplate http;
    private final ServerDiagnosticEventService diagnosticEvents;

    public NewApiClientConfigService(NewApiProperties settings, ObjectMapper mapper) {
        this(settings, mapper, null);
    }

    @Autowired
    public NewApiClientConfigService(NewApiProperties settings,
                                     ObjectMapper mapper,
                                     @Autowired(required = false) ServerDiagnosticEventService diagnosticEvents) {
        this.settings = settings;
        this.diagnosticEvents = diagnosticEvents;
        try {
            bindings = mapper.readTree(settings.getBindingsJson());
            if (bindings == null || !bindings.isObject()) throw new IllegalArgumentException();
        } catch (Exception error) {
            throw new IllegalArgumentException("Invalid New API user bindings");
        }
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                // Do not forward a management credential or a user key to a redirect destination.
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(Math.max(1, settings.getTimeoutMs()));
        factory.setReadTimeout(Math.max(1, settings.getTimeoutMs()));
        http = new RestTemplate(factory);
    }

    public ClientModelConfiguration configuration(Users user) {
        long startMs = System.currentTimeMillis();
        ClientModelConfiguration result = new ClientModelConfiguration();
        result.setUserId(user.getId());
        if (settings.getApiUrl().isEmpty() || settings.getPublicBaseUrl().isEmpty()) return result;

        JsonNode binding = bindings.path(user.getId());
        boolean explicitBinding = !binding.isMissingNode();
        JsonNode boundId = binding.isObject() ? binding.path("tokenId") : binding;
        if (explicitBinding && !positiveId(boundId)) {
            recordClientConfigAnomaly(user.getId(), "not_assigned", "invalid_binding", startMs);
            return notAssigned(result, "invalid_binding");
        }
        // Only the username attached to the authenticated SkillHub account can select a token.
        String username = user.getUsername();
        if (username == null || username.trim().isEmpty()) {
            recordClientConfigAnomaly(user.getId(), "not_assigned", "missing_username", startMs);
            return notAssigned(result, "missing_username");
        }
        int ownerId = binding.isObject() ? binding.path("userId").asInt(settings.getManagementUserId()) : settings.getManagementUserId();
        String management = binding.isObject() ? binding.path("managementToken").asText(settings.getManagementToken()) : settings.getManagementToken();
        if (ownerId <= 0 || management.trim().isEmpty()) return result;

        String step = "url_check";
        try {
            String internal = gatewayUrl(settings.getApiUrl(), false);
            String external = gatewayUrl(settings.getPublicBaseUrl(), true);
            if (!external.endsWith("/v1")) throw new IllegalArgumentException();
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(management.trim());
            headers.set("New-Api-User", String.valueOf(ownerId));
            JsonNode token;
            if (explicitBinding) {
                step = "token_lookup";
                token = request(internal + "/api/token/" + boundId.intValue(), HttpMethod.GET, headers).path("data");
            } else {
                step = "token_search";
                List<JsonNode> matches = matchingTokens(internal, headers, username);
                if (matches.isEmpty()) {
                    recordClientConfigAnomaly(user.getId(), "not_assigned", "token_name_not_found", startMs);
                    return notAssigned(result, "token_name_not_found");
                }
                if (matches.size() != 1) {
                    recordClientConfigAnomaly(user.getId(), "not_assigned", "token_name_ambiguous", startMs);
                    return notAssigned(result, "token_name_ambiguous");
                }
                token = matches.get(0);
            }
            JsonNode tokenId = token.path("id");
            JsonNode tokenOwner = token.path("user_id");
            if (!positiveId(tokenId) || (explicitBinding && tokenId.intValue() != boundId.intValue())
                    || !positiveId(tokenOwner) || tokenOwner.intValue() != ownerId
                    || !username.equals(token.path("name").textValue())) {
                recordClientConfigAnomaly(user.getId(), "not_assigned", "token_mismatch", startMs);
                return notAssigned(result, "token_mismatch");
            }
            int status = token.path("status").asInt();
            long expiry = token.path("expired_time").asLong(0);
            if (status != 1 || (expiry != -1 && expiry <= System.currentTimeMillis() / 1000)) {
                String quotaStatus;
                if (status == 4) quotaStatus = "exhausted";
                else if (status == 3 || expiry != -1 && expiry <= System.currentTimeMillis() / 1000) quotaStatus = "expired";
                else quotaStatus = "disabled";
                result.setQuotaStatus(quotaStatus);
                recordClientConfigAnomaly(user.getId(), quotaStatus, null, startMs);
                return result;
            }
            if (!token.path("unlimited_quota").asBoolean() && token.path("remain_quota").asLong() <= 0) {
                result.setQuotaStatus("exhausted");
                recordClientConfigAnomaly(user.getId(), "exhausted", null, startMs);
                return result;
            }
            step = "token_key";
            JsonNode keyData = request(internal + "/api/token/" + tokenId.intValue() + "/key", HttpMethod.POST, headers);
            String key = keyData.path("data").path("key").asText();
            if (!key.matches("[A-Za-z0-9_-]{20,256}")) {
                throw new NewApiUpstreamException(0, "invalid_key_format", null);
            }
            if (!key.startsWith("sk-")) key = "sk-" + key;
            HttpHeaders userHeaders = new HttpHeaders();
            userHeaders.setBearerAuth(key);
            step = "models";
            JsonNode listing = request(internal + "/v1/models", HttpMethod.GET, userHeaders).path("data");
            if (!listing.isArray()) {
                throw new NewApiUpstreamException(0, "invalid_models_payload", null);
            }
            Map<String, Map<String, Object>> models = new LinkedHashMap<>();
            for (JsonNode model : listing) {
                String id = model.path("id").asText();
                if (id.isEmpty() || id.length() > 256 || id.matches("(?i).*(embed|rerank|whisper|tts|bge|m3e).*")) continue;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("id", id);
                entry.put("name", id);
                models.put(id, entry);
            }
            if (models.isEmpty()) {
                result.setQuotaStatus("no_models");
                recordClientConfigAnomaly(user.getId(), "no_models", null, startMs);
                return result;
            }
            result.setBaseURL(external);
            result.setModels(new ArrayList<>(models.values()));
            result.setDefaultModel(models.containsKey(settings.getDefaultModel())
                    ? settings.getDefaultModel() : models.keySet().iterator().next());
            result.setApiKey(key);
            result.setQuotaStatus("active");
            return result;
        } catch (Exception error) {
            // Upstream bodies and exception messages can contain usable credentials; log only safe metadata.
            recordUpstreamFailure(user.getId(), step, error, startMs);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model configuration is unavailable");
        }
    }

    private void recordUpstreamFailure(String userId, String step, Exception error, long startMs) {
        int elapsedMs = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startMs));
        int upstreamStatus = 0;
        String reason = "exception";
        String errorType = error.getClass().getSimpleName();
        if (error instanceof NewApiUpstreamException) {
            NewApiUpstreamException upstream = (NewApiUpstreamException) error;
            upstreamStatus = upstream.upstreamStatus;
            reason = upstream.reason;
            if (upstream.getCause() != null) {
                errorType = rootCauseSimpleName(upstream.getCause());
            }
        } else {
            errorType = rootCauseSimpleName(error);
        }
        String errorCode = upstreamStatus > 0
                ? ("newapi_" + step + "_" + upstreamStatus)
                : ("newapi_" + step + "_" + reason);
        String summary = "New API " + step + " failed"
                + (upstreamStatus > 0 ? " (upstream HTTP " + upstreamStatus + ")" : " (" + reason + ")")
                + " [" + errorType + "] in " + elapsedMs + "ms";
        log.warn("New API client-config failed: userId={} step={} upstreamStatus={} reason={} errorType={} durationMs={}",
                userId, step, Integer.valueOf(upstreamStatus), reason, errorType, Integer.valueOf(elapsedMs));
        if (diagnosticEvents != null) {
            diagnosticEvents.recordServiceEvent(
                    ServerDiagnosticEventService.LEVEL_ERROR,
                    ServerDiagnosticEventService.CATEGORY_UPSTREAM_ERROR,
                    errorCode,
                    Integer.valueOf(HttpStatus.BAD_GATEWAY.value()),
                    Integer.valueOf(elapsedMs),
                    userId,
                    summary
            );
        }
    }

    private void recordClientConfigAnomaly(String userId, String quotaStatus, String assignmentReason, long startMs) {
        int elapsedMs = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startMs));
        String codeSuffix = assignmentReason != null ? assignmentReason : quotaStatus;
        String errorCode = "client_config_" + codeSuffix;
        String summary = "Client model config not active: quotaStatus=" + quotaStatus
                + (assignmentReason != null ? ", reason=" + assignmentReason : "");
        log.warn("Client model config not active: userId={} quotaStatus={} reason={} durationMs={}",
                userId, quotaStatus, assignmentReason == null ? "-" : assignmentReason, Integer.valueOf(elapsedMs));
        if (diagnosticEvents != null) {
            diagnosticEvents.recordServiceEvent(
                    ServerDiagnosticEventService.LEVEL_WARN,
                    ServerDiagnosticEventService.CATEGORY_CLIENT_CONFIG,
                    errorCode,
                    Integer.valueOf(HttpStatus.OK.value()),
                    Integer.valueOf(elapsedMs),
                    userId,
                    summary
            );
        }
    }

    private static boolean positiveId(JsonNode id) {
        return id.isIntegralNumber() && id.canConvertToInt() && id.intValue() > 0;
    }

    private static ClientModelConfiguration notAssigned(ClientModelConfiguration result, String reason) {
        result.setQuotaStatus("not_assigned");
        result.setAssignmentReason(reason);
        return result;
    }

    private List<JsonNode> matchingTokens(String internal, HttpHeaders headers, String username) {
        String keyword = UriUtils.encode(username, StandardCharsets.UTF_8);
        String search = internal + "/api/token/search?keyword=" + keyword + "&size=" + TOKEN_SEARCH_PAGE_SIZE;
        List<JsonNode> matches = new ArrayList<>(2);
        int total = -1;
        int seen = 0;
        for (int page = 1; ; page++) {
            JsonNode data = request(search + "&p=" + page, HttpMethod.GET, headers).path("data");
            JsonNode items = data.path("items");
            JsonNode totalNode = data.path("total");
            int pageTotal = totalNode.isIntegralNumber() && totalNode.canConvertToInt() ? totalNode.intValue() : -1;
            if (pageTotal < 0 || pageTotal > MAX_TOKEN_SEARCH_RESULTS || (total >= 0 && total != pageTotal) || !items.isArray()
                    || items.size() != Math.min(TOKEN_SEARCH_PAGE_SIZE, pageTotal - seen)) {
                throw new NewApiUpstreamException(0, "incomplete_search", null);
            }
            total = pageTotal;
            for (JsonNode item : items) {
                // Search also matches display labels and supports wildcard patterns.
                if (username.equals(item.path("name").textValue())) {
                    matches.add(item);
                    if (matches.size() == 2) return matches;
                }
            }
            seen += items.size();
            if (seen == total) return matches;
        }
    }

    private JsonNode request(String url, HttpMethod method, HttpHeaders headers) {
        headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));
        ResponseEntity<JsonNode> response;
        try {
            response = http.exchange(URI.create(url), method, new HttpEntity<>(headers), JsonNode.class);
        } catch (HttpStatusCodeException ex) {
            throw new NewApiUpstreamException(ex.getRawStatusCode(), "http_status", ex);
        } catch (ResourceAccessException ex) {
            throw new NewApiUpstreamException(0, "network_error", ex);
        }
        int statusCode = response.getStatusCodeValue();
        JsonNode body = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful()) {
            String reason = statusCode >= 300 && statusCode < 400 ? "redirect" : "non_2xx";
            throw new NewApiUpstreamException(statusCode, reason, null);
        }
        if (body == null || !body.isObject()) {
            throw new NewApiUpstreamException(statusCode, "invalid_body", null);
        }
        if (body.has("error")) {
            throw new NewApiUpstreamException(statusCode, "upstream_error_field", null);
        }
        if (body.has("success") && !body.path("success").asBoolean()) {
            throw new NewApiUpstreamException(statusCode, "upstream_success_false", null);
        }
        return body;
    }

    private static String gatewayUrl(String value, boolean clientVisible) {
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException();
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean privateHost = Arrays.asList("localhost", "127.0.0.1", "[::1]", "::1").contains(host);
        if (host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            int[] octets = Arrays.stream(host.split("\\.")).mapToInt(Integer::parseInt).toArray();
            privateHost = privateHost || Arrays.stream(octets).allMatch(part -> part >= 0 && part <= 255)
                    && (octets[0] == 10 || octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31
                    || octets[0] == 192 && octets[1] == 168);
        }
        if (!clientVisible && (host.equals("host.docker.internal") || host.matches("[a-z0-9-]+"))) privateHost = true;
        if ("http".equals(uri.getScheme()) && !privateHost) throw new IllegalArgumentException();
        return value.replaceAll("/+$", "");
    }

    private static String rootCauseSimpleName(Throwable error) {
        Throwable cur = error;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getClass().getSimpleName();
    }

    private static final class NewApiUpstreamException extends RuntimeException {
        private final int upstreamStatus;
        private final String reason;

        private NewApiUpstreamException(int upstreamStatus, String reason, Throwable cause) {
            super(reason, cause);
            this.upstreamStatus = upstreamStatus;
            this.reason = reason;
        }
    }
}
