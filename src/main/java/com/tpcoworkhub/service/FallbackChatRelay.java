package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.auth.TokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

@Service
public class FallbackChatRelay {
    private static final Logger log = LoggerFactory.getLogger(FallbackChatRelay.class);
    private static final int MAX_REQUEST_BYTES = 20 * 1024 * 1024;
    private static final int MAX_CATALOG_BYTES = 4 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private final Semaphore inFlight = new Semaphore(24);
    private final FallbackModelService fallback;
    private final TokenService tokens;
    private final UsersService users;
    private final ObjectMapper json;
    private final ServerDiagnosticEventService diagnosticEvents;

    public FallbackChatRelay(FallbackModelService fallback, TokenService tokens, UsersService users, ObjectMapper json) {
        this(fallback, tokens, users, json, null);
    }

    @Autowired
    public FallbackChatRelay(FallbackModelService fallback,
                             TokenService tokens,
                             UsersService users,
                             ObjectMapper json,
                             @Autowired(required = false) ServerDiagnosticEventService diagnosticEvents) {
        this.fallback = fallback;
        this.tokens = tokens;
        this.users = users;
        this.json = json;
        this.diagnosticEvents = diagnosticEvents;
    }

    public void respond(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        FallbackModelService.Settings settings = fallback.settings();
        if (!settings.isEnabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Model fallback is disabled");
        String userId = tokens.verifyFallbackModelKey(header.substring(7), settings.getRevision());
        if (userId == null || users.getById(userId) == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        if (!inFlight.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try {
            byte[] body = validatedBody(request, settings);
            forward(settings, body, response);
        } finally {
            inFlight.release();
        }
    }

    public List<String> listModels(FallbackModelService.DiscoveryInput input) {
        long startMs = System.currentTimeMillis();
        String base = FallbackModelService.normalizedBase(input.baseURL);
        String key = fallback.discoveryKey(input, base);
        URI initial = URI.create(base + "/models");
        String hostLabel = safeHost(initial);
        URI target = initial;
        HttpURLConnection upstream = null;
        try {
            int status = 0;
            for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
                if (upstream != null) upstream.disconnect();
                upstream = connect(target);
                configureUpstream(upstream, sameOrigin(initial, target) ? key : "", 15_000);
                upstream.setRequestMethod("GET");
                upstream.setRequestProperty("Accept", "application/json");
                status = upstream.getResponseCode();
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) break;
                String location = upstream.getHeaderField("Location");
                if (location == null || location.trim().isEmpty() || redirect == MAX_REDIRECTS) break;
                URI next = target.resolve(location.trim());
                if (!"http".equalsIgnoreCase(next.getScheme()) && !"https".equalsIgnoreCase(next.getScheme())) break;
                target = next;
            }
            if (status == 401 || status == 403) {
                recordCatalogError(ServerDiagnosticEventService.LEVEL_WARN, "fallback_models_auth_" + status,
                        HttpStatus.UNPROCESSABLE_ENTITY.value(), startMs,
                        "Fallback catalog auth rejected by " + hostLabel + " (upstream HTTP " + status + ")");
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Provider rejected the catalog credential");
            }
            if (status == 404 || status == 405 || status == 501) {
                recordCatalogError(ServerDiagnosticEventService.LEVEL_WARN, "fallback_models_unsupported_" + status,
                        HttpStatus.FAILED_DEPENDENCY.value(), startMs,
                        "Fallback catalog endpoint unavailable at " + hostLabel + " (upstream HTTP " + status + ")");
                throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY, "Provider does not expose a model catalog");
            }
            if (status < 200 || status >= 300) {
                recordCatalogError(ServerDiagnosticEventService.LEVEL_ERROR, "fallback_models_http_" + status,
                        HttpStatus.BAD_GATEWAY.value(), startMs,
                        "Fallback catalog request failed at " + hostLabel + " (upstream HTTP " + status + ")");
                throw providerUnavailable();
            }
            byte[] body;
            try (InputStream stream = upstream.getInputStream()) {
                body = readBody(stream, MAX_CATALOG_BYTES, HttpStatus.BAD_GATEWAY);
            }
            JsonNode catalog = json.readTree(body);
            try {
                return readListing(catalog);
            } catch (ResponseStatusException invalidPayload) {
                recordCatalogError(ServerDiagnosticEventService.LEVEL_WARN, "fallback_models_invalid_payload",
                        HttpStatus.BAD_GATEWAY.value(), startMs,
                        "Fallback catalog returned invalid model list payload from " + hostLabel);
                throw invalidPayload;
            }
        } catch (SocketTimeoutException error) {
            recordCatalogError(ServerDiagnosticEventService.LEVEL_ERROR, "fallback_models_timeout",
                    HttpStatus.GATEWAY_TIMEOUT.value(), startMs,
                    "Fallback catalog request timed out for " + hostLabel);
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Provider model catalog timed out");
        } catch (IOException error) {
            recordCatalogError(ServerDiagnosticEventService.LEVEL_ERROR, "fallback_models_" + error.getClass().getSimpleName(),
                    HttpStatus.BAD_GATEWAY.value(), startMs,
                    "Fallback catalog I/O error for " + hostLabel + " [" + error.getClass().getSimpleName() + "]");
            throw providerUnavailable();
        } finally {
            if (upstream != null) upstream.disconnect();
        }
    }

    private void recordCatalogError(String level, String errorCode, int httpStatus, long startMs, String summary) {
        int elapsedMs = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, System.currentTimeMillis() - startMs));
        log.warn("Fallback model catalog error: errorCode={} httpStatus={} durationMs={} summary={}",
                errorCode, Integer.valueOf(httpStatus), Integer.valueOf(elapsedMs), summary);
        if (diagnosticEvents != null) {
            diagnosticEvents.recordServiceEvent(
                    level,
                    ServerDiagnosticEventService.CATEGORY_UPSTREAM_ERROR,
                    errorCode,
                    Integer.valueOf(httpStatus),
                    Integer.valueOf(elapsedMs),
                    null,
                    summary
            );
        }
    }

    private static String safeHost(URI uri) {
        if (uri == null || uri.getHost() == null) {
            return "unknown";
        }
        return uri.getPort() > 0 ? (uri.getHost() + ":" + uri.getPort()) : uri.getHost();
    }

    private static List<String> readListing(JsonNode catalog) {
        if (catalog == null) throw providerUnavailable();
        Set<String> ids = new LinkedHashSet<>();
        JsonNode array = catalog.isArray() ? catalog
                : catalog.path("data").isArray() ? catalog.path("data")
                : catalog.path("models").isArray() ? catalog.path("models") : null;
        if (array != null) {
            for (JsonNode entry : array) {
                String raw = entry.isTextual() ? entry.textValue() : firstText(entry, "id", "name");
                String id = raw == null ? "" : raw.trim();
                if (FallbackModelService.validModelId(id)) ids.add(id);
            }
            return new ArrayList<>(ids);
        }
        JsonNode map = catalog.path("models");
        if (map.isObject()) {
            for (Iterator<Map.Entry<String, JsonNode>> it = map.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> field = it.next();
                JsonNode value = field.getValue();
                if (value == null || !value.isObject()) continue;
                String raw = !field.getKey().trim().isEmpty() ? field.getKey() : firstText(value, "id", "name");
                String id = raw == null ? "" : raw.trim();
                if (FallbackModelService.validModelId(id)) ids.add(id);
            }
            return new ArrayList<>(ids);
        }
        throw providerUnavailable();
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) return null;
        for (String field : fields) {
            String value = node.path(field).textValue();
            if (value != null && !value.trim().isEmpty()) return value;
        }
        return null;
    }

    private static boolean sameOrigin(URI left, URI right) {
        return String.valueOf(left.getScheme()).equalsIgnoreCase(right.getScheme())
                && String.valueOf(left.getHost()).equalsIgnoreCase(right.getHost())
                && effectivePort(left) == effectivePort(right);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private byte[] validatedBody(HttpServletRequest request, FallbackModelService.Settings settings) throws IOException {
        byte[] bytes;
        try (InputStream input = request.getInputStream()) {
            bytes = readBody(input, MAX_REQUEST_BYTES, HttpStatus.PAYLOAD_TOO_LARGE);
        }
        JsonNode payload;
        try {
            payload = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(bytes);
        } catch (IOException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid chat request");
        }
        if (payload == null || !payload.isObject() || !settings.getModels().contains(payload.path("model").textValue())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Model is not configured for fallback");
        }
        return json.writeValueAsBytes(payload);
    }

    private static byte[] readBody(InputStream input, int limit, HttpStatus overflow) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int count; (count = input.read(chunk)) != -1; ) {
            if (bytes.size() + count > limit) throw new ResponseStatusException(overflow);
            bytes.write(chunk, 0, count);
        }
        return bytes.toByteArray();
    }

    private void forward(FallbackModelService.Settings settings, byte[] body, HttpServletResponse response) {
        HttpURLConnection upstream = null;
        try {
            upstream = connect(URI.create(settings.getBaseURL() + "/chat/completions"));
            configureUpstream(upstream, fallback.upstreamKey(settings), 120_000);
            upstream.setRequestMethod("POST");
            upstream.setDoOutput(true);
            upstream.setFixedLengthStreamingMode(body.length);
            upstream.setRequestProperty("Content-Type", "application/json");
            upstream.setRequestProperty("Accept", "application/json, text/event-stream");
            try (OutputStream output = upstream.getOutputStream()) {
                output.write(body);
            }
            int status = upstream.getResponseCode();
            if (status == 429) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Fallback provider rate limit");
            String contentType = upstream.getContentType();
            String rawMedia = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            String mediaType = rawMedia.isEmpty() ? "application/json" : rawMedia;
            boolean streaming = "text/event-stream".equals(mediaType);
            if (status != 200 || !streaming && !"application/json".equals(mediaType)) throw providerUnavailable();
            response.setContentType(mediaType);
            response.setHeader("Cache-Control", "no-store");
            if (streaming) response.setHeader("X-Accel-Buffering", "no");
            try (InputStream input = upstream.getInputStream()) {
                OutputStream output = response.getOutputStream();
                byte[] chunk = new byte[8192];
                for (int count; (count = input.read(chunk)) != -1; ) {
                    output.write(chunk, 0, count);
                    if (streaming) output.flush();
                }
            }
        } catch (IOException error) {
            if (!response.isCommitted()) throw providerUnavailable();
        } finally {
            if (upstream != null) upstream.disconnect();
        }
    }

    protected HttpURLConnection connect(URI uri) throws IOException {
        return (HttpURLConnection) uri.toURL().openConnection();
    }

    private static void configureUpstream(HttpURLConnection upstream, String key, int readTimeout) {
        upstream.setInstanceFollowRedirects(false);
        upstream.setConnectTimeout(10_000);
        upstream.setReadTimeout(readTimeout);
        upstream.setRequestProperty("User-Agent", "TPCoworkHub/1.0");
        if (key != null && !key.isEmpty()) {
            upstream.setRequestProperty("Authorization", "Bearer " + key);
        }
    }

    private static ResponseStatusException providerUnavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Fallback provider is unavailable");
    }
}
