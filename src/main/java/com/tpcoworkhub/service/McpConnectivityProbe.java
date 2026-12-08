package com.tpcoworkhub.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.dto.McpDto.ProbeResult;
import com.tpcoworkhub.dto.McpDto.ProbeToolSummary;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Probes an upstream Streamable-HTTP MCP server (initialize -> notifications/initialized -> tools/list)
 * using pure JDK 8 HttpURLConnection without following redirects and with bounded concurrency/body caps.
 */
@Component
public class McpConnectivityProbe {

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_ERROR_SNIPPET_BYTES = 2048;
    private static final int MAX_TOOLS = 100;
    private static final int MAX_CONCURRENT_PROBES = 4;
    private static final String DEFAULT_PROTOCOL_VERSION = "2025-03-26";

    private final ObjectMapper json;
    private final Semaphore concurrencyLimiter = new Semaphore(MAX_CONCURRENT_PROBES);

    public McpConnectivityProbe(ObjectMapper json) {
        this.json = json == null ? new ObjectMapper() : json;
    }

    public ProbeResult probe(String endpoint,
                             Map<String, String> headers,
                             Map<String, String> query,
                             Set<String> secretsToRedact) {
        long start = System.currentTimeMillis();
        Set<String> secrets = collectSecrets(headers, query, secretsToRedact);
        boolean acquired = false;
        try {
            acquired = concurrencyLimiter.tryAcquire(5, TimeUnit.SECONDS);
            if (!acquired) {
                return ProbeResult.failure("concurrency", elapsed(start), "当前测试连接并发已满，请稍后重试");
            }
            URI targetUri = buildTargetUri(endpoint, query);
            validateResolvedHost(targetUri.getHost());

            // 1. initialize
            Map<String, Object> initPayload = new LinkedHashMap<>();
            initPayload.put("jsonrpc", "2.0");
            initPayload.put("id", 1);
            initPayload.put("method", "initialize");
            Map<String, Object> initParams = new LinkedHashMap<>();
            initParams.put("protocolVersion", DEFAULT_PROTOCOL_VERSION);
            initParams.put("capabilities", Collections.emptyMap());
            Map<String, String> clientInfo = new LinkedHashMap<>();
            clientInfo.put("name", "skillhub-probe");
            clientInfo.put("version", "1.0.0");
            initParams.put("clientInfo", clientInfo);
            initPayload.put("params", initParams);

            HttpResponse initResp = postJsonRpc(targetUri, headers, null, null, initPayload);
            if (initResp.status < 200 || initResp.status >= 300) {
                return ProbeResult.failure("initialize", elapsed(start),
                        redact(formatHttpFailure(initResp), secrets));
            }
            JsonNode initMessage = extractJsonRpcMessage(initResp, 1);
            if (initMessage == null) {
                return ProbeResult.failure("initialize", elapsed(start), "上游未返回有效的 MCP initialize 响应");
            }
            if (initMessage.has("error") && !initMessage.get("error").isNull()) {
                return ProbeResult.failure("initialize", elapsed(start),
                        redact("initialize 失败：" + extractRpcError(initMessage.get("error")), secrets));
            }
            JsonNode initResult = initMessage.path("result");
            String protocolVersion = initResult.path("protocolVersion").asText(DEFAULT_PROTOCOL_VERSION);
            String sessionId = initResp.sessionId;

            // 2. notifications/initialized
            Map<String, Object> notifiedPayload = new LinkedHashMap<>();
            notifiedPayload.put("jsonrpc", "2.0");
            notifiedPayload.put("method", "notifications/initialized");
            notifiedPayload.put("params", Collections.emptyMap());

            HttpResponse notifyResp = postJsonRpc(targetUri, headers, sessionId, protocolVersion, notifiedPayload);
            if (notifyResp.status >= 300) {
                return ProbeResult.failure("initialized", elapsed(start),
                        redact(formatHttpFailure(notifyResp), secrets));
            }

            // 3. tools/list
            Map<String, Object> listPayload = new LinkedHashMap<>();
            listPayload.put("jsonrpc", "2.0");
            listPayload.put("id", 2);
            listPayload.put("method", "tools/list");
            listPayload.put("params", Collections.emptyMap());

            HttpResponse listResp = postJsonRpc(targetUri, headers, sessionId, protocolVersion, listPayload);
            if (listResp.status < 200 || listResp.status >= 300) {
                return ProbeResult.failure("tools/list", elapsed(start),
                        redact(formatHttpFailure(listResp), secrets));
            }
            JsonNode listMessage = extractJsonRpcMessage(listResp, 2);
            if (listMessage == null) {
                return ProbeResult.failure("tools/list", elapsed(start), "上游未返回有效的 tools/list 响应");
            }
            if (listMessage.has("error") && !listMessage.get("error").isNull()) {
                return ProbeResult.failure("tools/list", elapsed(start),
                        redact("tools/list 失败：" + extractRpcError(listMessage.get("error")), secrets));
            }

            JsonNode toolsNode = listMessage.path("result").path("tools");
            int totalCount = 0;
            List<ProbeToolSummary> tools = new ArrayList<>();
            if (toolsNode.isArray()) {
                totalCount = toolsNode.size();
                for (JsonNode tool : toolsNode) {
                    if (tools.size() >= MAX_TOOLS) {
                        break;
                    }
                    String toolName = tool.path("name").asText("").trim();
                    if (toolName.isEmpty()) {
                        continue;
                    }
                    String toolDesc = tool.path("description").asText("").trim();
                    tools.add(new ProbeToolSummary(toolName, toolDesc));
                }
            }
            return new ProbeResult(true, "tools/list", elapsed(start), protocolVersion, totalCount, tools, null);
        } catch (IllegalArgumentException e) {
            return ProbeResult.failure("validate", elapsed(start), redact(e.getMessage(), secrets));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ProbeResult.failure("concurrency", elapsed(start), "测试连接被中断");
        } catch (IOException e) {
            String msg = e.getMessage();
            String reason = (msg == null || msg.trim().isEmpty()) ? e.getClass().getSimpleName() : msg.trim();
            return ProbeResult.failure("connect", elapsed(start), redact("连接失败：" + reason, secrets));
        } catch (Exception e) {
            String msg = e.getMessage();
            String reason = (msg == null || msg.trim().isEmpty()) ? e.getClass().getSimpleName() : msg.trim();
            return ProbeResult.failure("probe", elapsed(start), redact("测试失败：" + reason, secrets));
        } finally {
            if (acquired) {
                concurrencyLimiter.release();
            }
        }
    }

    protected HttpURLConnection openConnection(URI uri) throws IOException {
        return (HttpURLConnection) uri.toURL().openConnection();
    }

    protected InetAddress[] resolveHost(String host) throws IOException {
        return InetAddress.getAllByName(host);
    }

    private void validateResolvedHost(String host) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IllegalArgumentException("无效的目标主机名");
        }
        String normalized = stripIpv6Brackets(host.trim());
        InetAddress[] addresses = resolveHost(normalized);
        if (addresses == null || addresses.length == 0) {
            throw new IOException("无法解析主机名：" + normalized);
        }
        for (InetAddress address : addresses) {
            if (McpManagementService.isBlockedIpAddress(address)) {
                throw new IllegalArgumentException("目标地址解析到受限网段（链路本地或 0.0.0.0/8），已拒绝连接");
            }
        }
    }

    private HttpResponse postJsonRpc(URI targetUri,
                                     Map<String, String> headers,
                                     String sessionId,
                                     String protocolVersion,
                                     Map<String, Object> payload) throws IOException {
        byte[] requestBytes = json.writeValueAsBytes(payload);
        HttpURLConnection conn = openConnection(targetUri);
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json, text/event-stream");
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        conn.setRequestProperty(entry.getKey(), entry.getValue());
                    }
                }
            }
            if (sessionId != null && !sessionId.trim().isEmpty()) {
                conn.setRequestProperty("Mcp-Session-Id", sessionId.trim());
            }
            if (protocolVersion != null && !protocolVersion.trim().isEmpty()) {
                conn.setRequestProperty("MCP-Protocol-Version", protocolVersion.trim());
            }
            try (OutputStream out = conn.getOutputStream()) {
                out.write(requestBytes);
            }
            int status = conn.getResponseCode();
            String contentType = conn.getContentType();
            String respSessionId = findHeaderIgnoreCase(conn, "Mcp-Session-Id");
            int limit = (status >= 200 && status < 300) ? MAX_BODY_BYTES : MAX_ERROR_SNIPPET_BYTES;
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream == null ? "" : readCappedUtf8(stream, limit);
            return new HttpResponse(status, contentType == null ? "" : contentType, respSessionId, body);
        } finally {
            conn.disconnect();
        }
    }

    private JsonNode extractJsonRpcMessage(HttpResponse resp, int expectedId) throws IOException {
        String body = resp.body == null ? "" : resp.body.trim();
        if (body.isEmpty()) {
            return null;
        }
        String ct = resp.contentType.toLowerCase(Locale.ROOT);
        if (ct.contains("text/event-stream") || body.startsWith("event:") || body.startsWith("data:")) {
            return parseSseJsonRpc(body, expectedId);
        }
        JsonNode node = json.readTree(body);
        if (node == null) {
            return null;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (matchesRpcId(item, expectedId)) {
                    return item;
                }
            }
            return node.size() > 0 ? node.get(0) : null;
        }
        return node;
    }

    private JsonNode parseSseJsonRpc(String sseBody, int expectedId) {
        String[] lines = sseBody.split("\\r?\\n", -1);
        StringBuilder eventData = new StringBuilder();
        JsonNode fallback = null;
        for (int i = 0; i <= lines.length; i++) {
            String line = i < lines.length ? lines[i] : "";
            if (line.isEmpty()) {
                if (eventData.length() > 0) {
                    String payload = eventData.toString().trim();
                    eventData.setLength(0);
                    if (!payload.isEmpty() && !"[DONE]".equals(payload)) {
                        try {
                            JsonNode parsed = json.readTree(payload);
                            if (parsed != null && parsed.isObject()) {
                                if (matchesRpcId(parsed, expectedId)) {
                                    return parsed;
                                }
                                if (fallback == null && (parsed.has("result") || parsed.has("error"))) {
                                    fallback = parsed;
                                }
                            }
                        } catch (Exception ignored) {
                            // Ignore non-JSON SSE notification frames.
                        }
                    }
                }
                continue;
            }
            if (line.startsWith("data:")) {
                String chunk = line.substring(5);
                if (chunk.startsWith(" ")) {
                    chunk = chunk.substring(1);
                }
                if (eventData.length() > 0) {
                    eventData.append('\n');
                }
                eventData.append(chunk);
            }
        }
        return fallback;
    }

    private static boolean matchesRpcId(JsonNode node, int expectedId) {
        if (node == null || !node.isObject() || !node.has("id")) {
            return false;
        }
        JsonNode idNode = node.get("id");
        if (idNode.isNumber() && idNode.intValue() == expectedId) {
            return true;
        }
        return idNode.isTextual() && String.valueOf(expectedId).equals(idNode.asText());
    }

    private static String extractRpcError(JsonNode errorNode) {
        if (errorNode == null || errorNode.isNull()) {
            return "未知 JSON-RPC 错误";
        }
        String message = errorNode.path("message").asText("").trim();
        if (!message.isEmpty()) {
            int code = errorNode.path("code").asInt(0);
            return code != 0 ? ("[" + code + "] " + message) : message;
        }
        return errorNode.toString();
    }

    private static String formatHttpFailure(HttpResponse resp) {
        if (resp.status >= 300 && resp.status < 400) {
            return "上游返回重定向 HTTP " + resp.status + "，已拒绝跟随重定向";
        }
        String snippet = resp.body == null ? "" : resp.body.replaceAll("\\s+", " ").trim();
        if (snippet.length() > 240) {
            snippet = snippet.substring(0, 240) + "...";
        }
        return snippet.isEmpty()
                ? "上游返回 HTTP " + resp.status
                : "上游返回 HTTP " + resp.status + "：" + snippet;
    }

    private static String readCappedUtf8(InputStream stream, int maxBytes) throws IOException {
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                int remaining = maxBytes - total;
                if (remaining <= 0) {
                    throw new IOException("上游响应体超过大小限制（" + (maxBytes / (1024 * 1024)) + " MB）");
                }
                int toWrite = Math.min(read, remaining);
                out.write(buf, 0, toWrite);
                total += toWrite;
                if (read > remaining && maxBytes == MAX_BODY_BYTES) {
                    throw new IOException("上游响应体超过大小限制（2 MB）");
                }
                if (total >= maxBytes && maxBytes == MAX_ERROR_SNIPPET_BYTES) {
                    break;
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String findHeaderIgnoreCase(HttpURLConnection conn, String targetName) {
        Map<String, List<String>> headerFields = conn.getHeaderFields();
        if (headerFields == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : headerFields.entrySet()) {
            if (entry.getKey() != null && targetName.equalsIgnoreCase(entry.getKey())
                    && entry.getValue() != null && !entry.getValue().isEmpty()) {
                return entry.getValue().get(0);
            }
        }
        return null;
    }

    static URI buildTargetUri(String endpoint, Map<String, String> query) throws IOException {
        if (query == null || query.isEmpty()) {
            return URI.create(endpoint);
        }
        StringBuilder sb = new StringBuilder(endpoint);
        boolean first = true;
        for (Map.Entry<String, String> entry : query.entrySet()) {
            sb.append(first ? '?' : '&');
            first = false;
            sb.append(URLEncoder.encode(entry.getKey(), "UTF-8"));
            sb.append('=');
            sb.append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), "UTF-8"));
        }
        return URI.create(sb.toString());
    }

    private static Set<String> collectSecrets(Map<String, String> headers,
                                              Map<String, String> query,
                                              Set<String> extraSecrets) {
        Set<String> secrets = new LinkedHashSet<>();
        if (headers != null) {
            for (String v : headers.values()) {
                addSecretCandidate(secrets, v);
            }
        }
        if (query != null) {
            for (String v : query.values()) {
                addSecretCandidate(secrets, v);
            }
        }
        if (extraSecrets != null) {
            for (String v : extraSecrets) {
                addSecretCandidate(secrets, v);
            }
        }
        return secrets;
    }

    private static void addSecretCandidate(Set<String> secrets, String value) {
        if (value == null) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.length() >= 4) {
            secrets.add(trimmed);
            if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                String bare = trimmed.substring(7).trim();
                if (bare.length() >= 4) {
                    secrets.add(bare);
                }
            }
        }
    }

    static String redact(String message, Set<String> secrets) {
        if (message == null || secrets == null || secrets.isEmpty()) {
            return message;
        }
        String result = message;
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) {
                result = result.replace(secret, "[REDACTED]");
            }
        }
        return result;
    }

    private static String stripIpv6Brackets(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static long elapsed(long startMs) {
        return Math.max(0L, System.currentTimeMillis() - startMs);
    }

    private static final class HttpResponse {
        private final int status;
        private final String contentType;
        private final String sessionId;
        private final String body;

        private HttpResponse(int status, String contentType, String sessionId, String body) {
            this.status = status;
            this.contentType = contentType;
            this.sessionId = sessionId;
            this.body = body;
        }
    }
}
