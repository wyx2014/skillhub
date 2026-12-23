package com.tpcoworkhub.config;

import com.tpcoworkhub.auth.AuthInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Autowired
    private AuthInterceptor authInterceptor;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/tp-cowork/**")
                .addResourceLocations("classpath:/static/");
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/tpcoworkapi/skills/**", "/tpcoworkapi/skill-versions/**",
                        "/tpcoworkapi/client-config", "/api/v1/client-config",
                        "/tpcoworkapi/client/heartbeat", "/tpcoworkapi/client/offline",
                        "/tpcoworkapi/users/desktop-handoff-code", "/tpcoworkapi/users/desktop-handoff-status",
                        "/tpcoworkapi/admin/model-fallback", "/tpcoworkapi/admin/model-fallback/models",
                        "/tpcoworkapi/model-fallback/status", "/tpcoworkapi/web-search",
                        "/tpcoworkapi/admin/web-search", "/tpcoworkapi/admin/web-search/test",
                        "/tpcoworkapi/feedback",
                        "/tpcoworkapi/feedback/issues", "/tpcoworkapi/feedback/issues/**",
                        "/tpcoworkapi/feedback/feature-requests", "/tpcoworkapi/admin/feedback",
                        "/tpcoworkapi/admin/feedback/**", "/tpcoworkapi/admin/online-users",
                        "/tpcoworkapi/admin/online-users/**", "/tpcoworkapi/admin/skill-auth/**",
                        "/tpcoworkapi/mcp/**", "/tpcoworkapi/admin/mcp/**",
                        "/tpcoworkapi/client-releases/**",
                        "/tpcoworkapi/admin/client-releases", "/tpcoworkapi/admin/client-releases/**")
                .excludePathPatterns("/tpcoworkapi/skills/popular", "/tpcoworkapi/skills/popular/");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/tpcoworkapi/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("Authorization", "Content-Disposition", "Content-Range", "Accept-Ranges", "Content-Length");
    }
}
