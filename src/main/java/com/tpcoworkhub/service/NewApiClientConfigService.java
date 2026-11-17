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

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.*;

@Service
public class NewApiClientConfigService {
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

        // A username supplied by the client never participates in the lookup.
        JsonNode binding = bindings.path(user.getId());
        JsonNode tokenId = binding.isObject() ? binding.path("tokenId") : binding;
        if (!tokenId.isIntegralNumber() || !tokenId.canConvertToInt() || tokenId.intValue() <= 0) {
            result.setQuotaStatus("not_assigned");
            return result;
        }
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
            JsonNode token = request(internal + "/api/token/" + tokenId.intValue(), HttpMethod.GET, headers).path("data");
            // The management PAT can read only its owner's tokens. Enforce the fixed binding and owner,
            // and require the administrator's token label to match the current Hub username.
            if (token.path("id").asInt() != tokenId.intValue()
                    || token.path("user_id").asInt() != ownerId
                    || !user.getUsername().equals(token.path("name").asText())) {
                result.setQuotaStatus("not_assigned");
                return result;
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
