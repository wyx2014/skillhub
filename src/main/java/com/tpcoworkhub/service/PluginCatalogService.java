package com.tpcoworkhub.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Read-only adapter for SkillHub's public plugin catalog; never forwards user credentials. */
@Service
public class PluginCatalogService {
    private static final Pattern COORDINATE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}");
    private final RestTemplate client;
    private final String baseUrl;
    private final Map<String, Entry> cache = Collections.synchronizedMap(new LinkedHashMap<String, Entry>(128, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, PluginCatalogService.Entry> eldest) {
            return size() > 128;
        }
    });

    public PluginCatalogService(@Value("${tpcoworkhub.plugins.catalog-url:https://api.skillhub.cn}") String baseUrl) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(10000);
        this.client = new RestTemplate(factory);
    }

    public String list(int page, int pageSize, String sort, String query, String category) {
        if (page < 1 || page > 10000 || pageSize < 1 || pageSize > 100
                || !("stars".equals(sort) || "updated".equals(sort))
                || query.length() > 200 || !category.matches("[a-z0-9-]{0,64}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Plugin 筛选参数无效");
        }
        URI uri = endpoint().queryParam("page", page).queryParam("page_size", pageSize)
                .queryParam("sort", sort).queryParam("q", "{query}").queryParam("category", category)
                .encode().buildAndExpand(query.trim()).toUri();
        return fetch(uri, 60000);
    }

    public String categories() {
        return fetch(endpoint().pathSegment("categories").build().toUri(), 300000);
    }

    public String detail(String owner, String name) {
        return fetch(coordinate(owner, name).build().toUri(), 60000);
    }

    public String readme(String owner, String name) {
        return fetch(coordinate(owner, name).pathSegment("readme").build().toUri(), 300000);
    }

    public String installPlan(String owner, String name) {
        // Installation must always use the current upstream verification and pinned commit.
        return fetch(coordinate(owner, name).pathSegment("install-plan").build().toUri(), 0);
    }

    private UriComponentsBuilder endpoint() {
        return UriComponentsBuilder.fromHttpUrl(baseUrl).path("/api/v1/plugins");
    }

    private UriComponentsBuilder coordinate(String owner, String name) {
        if (!COORDINATE.matcher(owner).matches() || !COORDINATE.matcher(name).matches()
                || owner.endsWith(".") || name.endsWith(".")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Plugin 仓库地址无效");
        }
        return endpoint().pathSegment(owner, name);
    }

    private String fetch(URI uri, long ttl) {
        String key = uri.toString();
        Entry cached = cache.get(key);
        if (ttl > 0 && cached != null && cached.expiresAt > System.currentTimeMillis()) return cached.body;
        try {
            String body = client.getForObject(uri, String.class);
            if (body == null || body.trim().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Plugin 目录返回了空内容");
            }
            if (ttl > 0 && body.length() < 1024 * 1024) {
                cache.put(key, new Entry(body, System.currentTimeMillis() + ttl));
            }
            return body;
        } catch (HttpStatusCodeException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plugin 或说明文档不存在");
            }
            // Do not cache or turn a rejected installation into a successful plan.
            if (ex.getStatusCode() == HttpStatus.CONFLICT || ex.getStatusCode() == HttpStatus.UNPROCESSABLE_ENTITY) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "这个 Plugin 暂时无法安装");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Plugin 目录暂时无法连接，请稍后重试");
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Plugin 目录暂时无法连接，请稍后重试");
        }
    }

    private static class Entry {
        final String body;
        final long expiresAt;
        Entry(String body, long expiresAt) { this.body = body; this.expiresAt = expiresAt; }
    }
}
