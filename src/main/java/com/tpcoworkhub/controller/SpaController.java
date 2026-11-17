package com.tpcoworkhub.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SpaController {
    @GetMapping({
            "/login",
            "/desktop/authorize",
            "/admin/review",
            "/skills/publish",
            "/plugins",
            "/plugins/{owner}/{name}",
            "/{owner}/skills/{slug}"
    })
    public String app() {
        return "forward:/index.html";
    }
}
