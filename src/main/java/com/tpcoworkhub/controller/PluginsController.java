package com.tpcoworkhub.controller;

import com.tpcoworkhub.common.Result;
import com.tpcoworkhub.service.PluginCatalogService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/tpcoworkapi/plugins")
public class PluginsController {
    private final PluginCatalogService catalog;

    public PluginsController(PluginCatalogService catalog) { this.catalog = catalog; }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public String list(@RequestParam(defaultValue = "1") int page,
                       @RequestParam(defaultValue = "24") int pageSize,
                       @RequestParam(defaultValue = "stars") String sort,
                       @RequestParam(defaultValue = "") String q,
                       @RequestParam(defaultValue = "") String category) {
        return catalog.list(page, pageSize, sort, q, category);
    }

    @GetMapping(value = "/categories", produces = MediaType.APPLICATION_JSON_VALUE)
    public String categories() { return catalog.categories(); }

    @GetMapping(value = "/{owner}/{name}", produces = MediaType.APPLICATION_JSON_VALUE)
    public String detail(@PathVariable String owner, @PathVariable String name) { return catalog.detail(owner, name); }

    @GetMapping(value = "/{owner}/{name}/readme", produces = "text/plain;charset=UTF-8")
    public String readme(@PathVariable String owner, @PathVariable String name) { return catalog.readme(owner, name); }

    @GetMapping(value = "/{owner}/{name}/install-plan", produces = MediaType.APPLICATION_JSON_VALUE)
    public String installPlan(@PathVariable String owner, @PathVariable String name) { return catalog.installPlan(owner, name); }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> error(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatus()).body(Result.error(ex.getStatus().value(), ex.getReason()));
    }
}
