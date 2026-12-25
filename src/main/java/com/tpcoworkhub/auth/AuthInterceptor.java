package com.tpcoworkhub.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.config.RequestTraceFilter;
import com.tpcoworkhub.dto.WebSearchDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

@Component
public class AuthInterceptor implements HandlerInterceptor {
    public static final String AUTH_USER_ATTR = "authUser";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private TokenService tokenService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String header = request.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
        AuthUser user = tokenService.verify(token);
        if (user != null) {
            request.setAttribute(AUTH_USER_ATTR, user);
            RequestTraceFilter.bindAuthenticatedUser(request, user.getId());
            return true;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        if (isWebSearchClientRequest(request)) {
            response.setHeader("Cache-Control", "no-store, no-cache, must-revalidate");
            response.setHeader("Pragma", "no-cache");
            response.getWriter().write(MAPPER.writeValueAsString(
                    new WebSearchDto.ErrorResponse("UNAUTHORIZED", "登录状态已失效，请重新登录后再试。")));
        } else {
            response.setHeader("Cache-Control", "no-store");
            response.getWriter().write(MAPPER.writeValueAsString(Result.error(401, "未登录或登录已过期")));
        }
        return false;
    }

    private static boolean isWebSearchClientRequest(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return false;
        }
        String normalized = uri.endsWith("/") && uri.length() > 1 ? uri.substring(0, uri.length() - 1) : uri;
        String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
        return normalized.equals(contextPath + "/tpcoworkapi/web-search/config");
    }
}
