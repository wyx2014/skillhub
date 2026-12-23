package com.tpcoworkhub.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaController {
    @GetMapping({
            "/tp-cowork",
            "/tp-cowork/",
            "/tp-cowork/login",
            "/tp-cowork/desktop/authorize",
            "/tp-cowork/admin",
            "/tp-cowork/admin/issues",
            "/tp-cowork/admin/feature-requests",
            "/tp-cowork/admin/review",
            "/tp-cowork/admin/skill-auth",
            "/tp-cowork/admin/mcp",
            "/tp-cowork/admin/model-fallback",
            "/tp-cowork/admin/web-search",
            "/tp-cowork/admin/client-releases",
            "/tp-cowork/admin/online-users",
            "/tp-cowork/skills/publish",
            "/tp-cowork/plugins",
            "/tp-cowork/plugins/{owner}/{name}",
            "/tp-cowork/{owner}/skills/{slug}"
    })
    public String prefixedApp() {
        return "forward:/index.html";
    }

    @GetMapping({
            "/login",
            "/desktop/authorize",
            "/admin",
            "/admin/issues",
            "/admin/feature-requests",
            "/admin/review",
            "/admin/skill-auth",
            "/admin/mcp",
            "/admin/model-fallback",
            "/admin/web-search",
            "/admin/client-releases",
            "/admin/online-users",
            "/skills/publish",
            "/plugins",
            "/plugins/{owner}/{name}",
            "/{owner}/skills/{slug}"
    })
    public String app() {
        return "forward:/index.html";
    }
}
