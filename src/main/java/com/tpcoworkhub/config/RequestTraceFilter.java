package com.tpcoworkhub.config;

import com.tpcoworkhub.auth.AuthInterceptor;
import com.tpcoworkhub.auth.AuthUser;
import com.tpcoworkhub.service.ClientPresenceService;
import com.tpcoworkhub.service.ServerDiagnosticEventService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.UUID;

/**
 * Propagates or generates {@code X-Request-Id} for API requests, populates SLF4J MDC,
 * and records only 4xx/5xx errors or slow non-transfer requests into {@link ServerDiagnosticEventService}.
 * Normal 2xx traffic (including heartbeats and polling) produces zero application logs and zero DB writes.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestTraceFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestTraceFilter.class);

    public static final String HEADER_REQUEST_ID = "X-Request-Id";
    public static final String MDC_REQUEST_ID = "requestId";
    public static final String MDC_USER_ID = "userId";
    public static final String ATTR_REQUEST_ID = "tpcoworkhub.requestId";
    public static final String ATTR_USER_ID = "tpcoworkhub.userId";
    public static final String ATTR_DEVICE_ID = "tpcoworkhub.deviceId";
    public static final String ATTR_EVENT_RECORDED = "tpcoworkhub.diagnosticEventRecorded";

    public static final long DEFAULT_SLOW_THRESHOLD_MS = 3000L;

    private final ServerDiagnosticEventService diagnosticEvents;
    private final long slowThresholdMs;
    private final Clock clock;

    @Autowired
    public RequestTraceFilter(@Autowired(required = false) ServerDiagnosticEventService diagnosticEvents) {
        this(diagnosticEvents, DEFAULT_SLOW_THRESHOLD_MS, Clock.systemUTC());
    }

    public RequestTraceFilter(ServerDiagnosticEventService diagnosticEvents, long slowThresholdMs, Clock clock) {
        this.diagnosticEvents = diagnosticEvents;
        this.slowThresholdMs = Math.max(1L, slowThresholdMs);
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return true;
        }
        String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
        String path = contextPath.isEmpty() || !uri.startsWith(contextPath)
                ? uri
                : uri.substring(contextPath.length());
        return !(path.startsWith("/tpcoworkapi/") || "/tpcoworkapi".equals(path) || path.startsWith("/api/v1/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String inbound = request.getHeader(HEADER_REQUEST_ID);
        String requestId = ServerDiagnosticEventService.sanitizeRequestId(inbound);
        if (requestId == null) {
            requestId = generateRequestId();
        }
        String deviceId = ServerDiagnosticEventService.sanitizeDeviceId(
                request.getHeader(ClientPresenceService.HEADER_DEVICE_ID));

        request.setAttribute(ATTR_REQUEST_ID, requestId);
        if (deviceId != null) {
            request.setAttribute(ATTR_DEVICE_ID, deviceId);
        }
        MDC.put(MDC_REQUEST_ID, requestId);
        response.setHeader(HEADER_REQUEST_ID, requestId);

        long startMs = clock.millis();
        Throwable thrown = null;
        try {
            filterChain.doFilter(request, response);
        } catch (Throwable ex) {
            thrown = ex;
            if (ex instanceof ServletException) {
                throw (ServletException) ex;
            }
            if (ex instanceof IOException) {
                throw (IOException) ex;
            }
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            }
            if (ex instanceof Error) {
                throw (Error) ex;
            }
            throw new ServletException(ex);
        } finally {
            try {
                long durationMs = Math.max(0L, clock.millis() - startMs);
                recordOutcomeIfNeeded(request, response, requestId, deviceId, durationMs, thrown);
            } finally {
                MDC.clear();
            }
        }
    }

    private void recordOutcomeIfNeeded(HttpServletRequest request,
                                       HttpServletResponse response,
                                       String requestId,
                                       String deviceId,
                                       long durationMs,
                                       Throwable thrown) {
        String path = ServerDiagnosticEventService.sanitizePath(request.getRequestURI());
        String method = request.getMethod();
        String userId = resolveUserId(request);

        if (thrown != null) {
            if (isClientDisconnect(thrown)) {
                return;
            }
            if (Boolean.TRUE.equals(request.getAttribute(ATTR_EVENT_RECORDED))) {
                return;
            }
            String errorType = rootCauseSimpleName(thrown);
            log.error("Unhandled request error: method={} path={} status=500 durationMs={} errorType={}",
                    method, path, Long.valueOf(durationMs), errorType, thrown);
            if (diagnosticEvents != null) {
                diagnosticEvents.record(
                        requestId,
                        ServerDiagnosticEventService.LEVEL_ERROR,
                        ServerDiagnosticEventService.CATEGORY_HTTP_ERROR,
                        method,
                        path,
                        Integer.valueOf(HttpServletResponse.SC_INTERNAL_SERVER_ERROR),
                        Integer.valueOf((int) Math.min(Integer.MAX_VALUE, durationMs)),
                        userId,
                        deviceId,
                        "unhandled_" + errorType,
                        "Unhandled server error [" + errorType + "] in " + durationMs + "ms"
                );
            }
            return;
        }

        if (Boolean.TRUE.equals(request.getAttribute(ATTR_EVENT_RECORDED))) {
            return;
        }

        int status = response.getStatus();
        if (status >= 400) {
            String level = status >= 500
                    ? ServerDiagnosticEventService.LEVEL_ERROR
                    : ServerDiagnosticEventService.LEVEL_WARN;
            String summary = method + " " + path + " -> HTTP " + status + " (" + durationMs + "ms)";
            if (status >= 500) {
                log.error("HTTP {} error: method={} path={} durationMs={}",
                        Integer.valueOf(status), method, path, Long.valueOf(durationMs));
            } else {
                log.warn("HTTP {} response: method={} path={} durationMs={}",
                        Integer.valueOf(status), method, path, Long.valueOf(durationMs));
            }
            if (diagnosticEvents != null) {
                diagnosticEvents.record(
                        requestId,
                        level,
                        ServerDiagnosticEventService.CATEGORY_HTTP_ERROR,
                        method,
                        path,
                        Integer.valueOf(status),
                        Integer.valueOf((int) Math.min(Integer.MAX_VALUE, durationMs)),
                        userId,
                        deviceId,
                        "http_" + status,
                        summary
                );
            }
            return;
        }

        if (durationMs >= slowThresholdMs
                && !"OPTIONS".equalsIgnoreCase(method)
                && !isTransferEndpoint(path)) {
            String summary = method + " " + path + " took " + durationMs + "ms (HTTP " + status + ")";
            log.warn("Slow request: method={} path={} status={} durationMs={}",
                    method, path, Integer.valueOf(status), Long.valueOf(durationMs));
            if (diagnosticEvents != null) {
                diagnosticEvents.record(
                        requestId,
                        ServerDiagnosticEventService.LEVEL_WARN,
                        ServerDiagnosticEventService.CATEGORY_SLOW_REQUEST,
                        method,
                        path,
                        Integer.valueOf(status),
                        Integer.valueOf((int) Math.min(Integer.MAX_VALUE, durationMs)),
                        userId,
                        deviceId,
                        "slow_request",
                        summary
                );
            }
        }
    }

    public static void bindAuthenticatedUser(HttpServletRequest request, String userId) {
        if (userId == null || userId.trim().isEmpty()) {
            return;
        }
        String trimmed = userId.trim();
        if (request != null) {
            request.setAttribute(ATTR_USER_ID, trimmed);
        }
        MDC.put(MDC_USER_ID, trimmed);
    }

    public static String generateRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    static boolean isTransferEndpoint(String path) {
        if (path == null) {
            return false;
        }
        if (path.startsWith("/tpcoworkapi/client-releases/") && path.endsWith("/download")) {
            return true;
        }
        if (path.startsWith("/tpcoworkapi/admin/client-releases/uploads/")) {
            return true;
        }
        if (path.startsWith("/tpcoworkapi/feedback/issues/") && path.endsWith("/attachments/upload")) {
            return true;
        }
        if (path.startsWith("/tpcoworkapi/admin/feedback/")
                && (path.endsWith("/logs") || path.contains("/attachments/"))) {
            return true;
        }
        return "/tpcoworkapi/convex/upload".equals(path)
                || "/tpcoworkapi/convex/skill-version-download".equals(path)
                || "/tpcoworkapi/skills/publish".equals(path)
                || "/tpcoworkapi/admin/online-users/export".equals(path);
    }

    static boolean isClientDisconnect(Throwable error) {
        for (Throwable cur = error; cur != null; cur = cur.getCause()) {
            String simple = cur.getClass().getSimpleName();
            if ("ClientAbortException".equals(simple)) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null && (msg.contains("Broken pipe")
                    || msg.contains("Connection reset")
                    || msg.contains("An established connection was aborted"))) {
                return true;
            }
        }
        return false;
    }

    private static String rootCauseSimpleName(Throwable error) {
        Throwable cur = error;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getClass().getSimpleName();
    }

    private static String resolveUserId(HttpServletRequest request) {
        Object attr = request.getAttribute(ATTR_USER_ID);
        if (attr instanceof String && !((String) attr).trim().isEmpty()) {
            return ((String) attr).trim();
        }
        Object principal = request.getAttribute(AuthInterceptor.AUTH_USER_ATTR);
        if (principal instanceof AuthUser) {
            String id = ((AuthUser) principal).getId();
            if (id != null && !id.trim().isEmpty()) {
                return id.trim();
            }
        }
        String mdcUser = MDC.get(MDC_USER_ID);
        return mdcUser != null && !mdcUser.trim().isEmpty() ? mdcUser.trim() : null;
    }
}
