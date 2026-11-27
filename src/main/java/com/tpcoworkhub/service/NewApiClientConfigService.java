package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.config.NewApiProperties;
import com.tpcoworkhub.entity.Users;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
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
    private static final int TOKEN_SEARCH_PAGE_SIZE = 100;
    private static final int MAX_TOKEN_SEARCH_RESULTS = 1000;
    private final NewApiProperties settings;
    private final JsonNode bindings;
    private final RestTemplate http;

    public NewApiClientConfigService(NewApiProperties settings, ObjectMapper mapper) {
        this.settings = settings;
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
        ClientModelConfiguration result = new ClientModelConfiguration();
        result.setUserId(user.getId());
        if (settings.getApiUrl().isEmpty() || settings.getPublicBaseUrl().isEmpty()) return result;

        JsonNode binding = bindings.path(user.getId());
        boolean explicitBinding = !binding.isMissingNode();
        JsonNode boundId = binding.isObject() ? binding.path("tokenId") : binding;
        if (explicitBinding && !positiveId(boundId)) {
            return notAssigned(result, "invalid_binding");
        }
        // Only the username attached to the authenticated SkillHub account can select a token.
        String username = user.getUsername();
        if (username == null || username.trim().isEmpty()) return notAssigned(result, "missing_username");
        int ownerId = binding.isObject() ? binding.path("userId").asInt(settings.getManagementUserId()) : settings.getManagementUserId();
        String management = binding.isObject() ? binding.path("managementToken").asText(settings.getManagementToken()) : settings.getManagementToken();
        if (ownerId <= 0 || management.trim().isEmpty()) return result;
        try {
            String internal = gatewayUrl(settings.getApiUrl(), false);
            String external = gatewayUrl(settings.getPublicBaseUrl(), true);
            if (!external.endsWith("/v1")) throw new IllegalArgumentException();
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(management.trim());
            headers.set("New-Api-User", String.valueOf(ownerId));
            JsonNode token;
            if (explicitBinding) {
                token = request(internal + "/api/token/" + boundId.intValue(), HttpMethod.GET, headers).path("data");
            } else {
                List<JsonNode> matches = matchingTokens(internal, headers, username);
                if (matches.isEmpty()) return notAssigned(result, "token_name_not_found");
                if (matches.size() != 1) return notAssigned(result, "token_name_ambiguous");
                token = matches.get(0);
            }
            JsonNode tokenId = token.path("id");
            JsonNode tokenOwner = token.path("user_id");
            if (!positiveId(tokenId) || (explicitBinding && tokenId.intValue() != boundId.intValue())
                    || !positiveId(tokenOwner) || tokenOwner.intValue() != ownerId
                    || !username.equals(token.path("name").textValue())) {
                return notAssigned(result, "token_mismatch");
            }
            int status = token.path("status").asInt();
            long expiry = token.path("expired_time").asLong(0);
            if (status != 1 || (expiry != -1 && expiry <= System.currentTimeMillis() / 1000)) {
                if (status == 4) result.setQuotaStatus("exhausted");
                else if (status == 3 || expiry != -1 && expiry <= System.currentTimeMillis() / 1000) result.setQuotaStatus("expired");
                else result.setQuotaStatus("disabled");
                return result;
            }
            if (!token.path("unlimited_quota").asBoolean() && token.path("remain_quota").asLong() <= 0) {
                result.setQuotaStatus("exhausted");
                return result;
            }
            JsonNode keyData = request(internal + "/api/token/" + tokenId.intValue() + "/key", HttpMethod.POST, headers);
            String key = keyData.path("data").path("key").asText();
            if (!key.matches("[A-Za-z0-9_-]{20,256}")) throw new IllegalArgumentException();
            if (!key.startsWith("sk-")) key = "sk-" + key;
            HttpHeaders userHeaders = new HttpHeaders();
            userHeaders.setBearerAuth(key);
            JsonNode listing = request(internal + "/v1/models", HttpMethod.GET, userHeaders).path("data");
            if (!listing.isArray()) throw new IllegalArgumentException();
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
            // Upstream bodies and exception messages can contain usable credentials; never echo or log them.
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Model configuration is unavailable");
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
                throw new IllegalStateException("Incomplete New API token search");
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
        ResponseEntity<JsonNode> response = http.exchange(URI.create(url), method, new HttpEntity<>(headers), JsonNode.class);
        JsonNode body = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || body == null || !body.isObject()
                || body.has("error") || body.has("success") && !body.path("success").asBoolean()) {
            throw new IllegalStateException("New API request failed");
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
}
