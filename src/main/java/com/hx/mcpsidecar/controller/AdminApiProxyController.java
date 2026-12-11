package com.hx.mcpsidecar.controller;

import com.hx.mcpsidecar.config.ws.LLMConfiguration;
import com.hx.mcpsidecar.utils.LogSanitizer;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * {@code /admin/api/**} 反向代理：把运营大屏 / 配置中心的请求转给 agentic-app。
 *
 * <p><b>为什么要 sidecar 转发而不是 Nginx 直连。</b>
 * agent 的 8001 只在 compose 网络里 {@code expose}，从不发布到宿主机；
 * Nginx 是宿主机进程，够不到 {@code agentic-app:8001}。sidecar 和 agent 在同一个
 * compose 网络，用服务名就能直连，是唯一合适的代理点。这样 8001 的边界不变，
 * 对外仍然只有 2222 这一个入口。</p>
 *
 * <p><b>两层鉴权怎么处理</b>（对应 agent 侧的 {@code admin_api/auth.py}）：</p>
 * <ul>
 *   <li>{@code X-Admin-Token}：服务令牌，由本层注入。**只认 sidecar 自己的配置**，
 *       浏览器传什么都会被覆盖，避免前端伪造这一层。</li>
 *   <li>{@code X-Screen-Token} / {@code X-Config-Token}：页面口令，属于用户的
 *       第二层凭证，由浏览器带上来，这里原样透传，不读不存不住。</li>
 * </ul>
 */
@Slf4j
@RestController
public class AdminApiProxyController {

    /** 只读统计目前都是 GET；POST/PUT/DELETE 预留给配置中心的写接口。 */
    private static final Set<String> ALLOWED_METHODS = Set.of("GET", "POST", "PUT", "DELETE");

    private static final String PATH_PREFIX = "/admin/api/";

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String adminToken;

    public AdminApiProxyController(
            RestTemplate restTemplate,
            LLMConfiguration llmConfiguration,
            @Value("${ADMIN_API_TOKEN:}") String adminToken) {
        this.restTemplate = restTemplate;
        this.baseUrl = trimTrailingSlash(llmConfiguration.getAdminApiBase());
        this.adminToken = adminToken == null ? "" : adminToken.trim();
        if (this.adminToken.isEmpty()) {
            // 不阻断启动：本地开发常常不带令牌。但必须让人看见，否则会误以为
            // 服务令牌这一层在生效，实际 agent 侧会把它当「未启用」直接放行。
            log.warn("/admin/api 代理已启用，但 ADMIN_API_TOKEN 为空 —— "
                    + "agent 侧会把服务令牌这一层当作未启用，等于只剩页面口令在挡");
        } else {
            log.info("/admin/api 代理已启用：{}（服务令牌已配置）", this.baseUrl);
        }
    }

    @RequestMapping("/admin/api/**")
    public ResponseEntity<byte[]> proxy(HttpServletRequest request) throws IOException {
        String method = request.getMethod();
        if (!ALLOWED_METHODS.contains(method)) {
            return text(HttpStatus.METHOD_NOT_ALLOWED, "不支持的方法: " + method);
        }

        String path = request.getRequestURI();
        // 防御性校验：即使过滤器放行了，也不允许路径穿越把请求带出 /admin/api/。
        if (!path.startsWith(PATH_PREFIX) || path.contains("..")) {
            return text(HttpStatus.NOT_FOUND, "非法路径");
        }

        String target = buildTargetUrl(request);

        HttpHeaders headers = new HttpHeaders();
        // 页面口令：浏览器带的，原样透传
        copyHeader(request, headers, "X-Screen-Token");
        copyHeader(request, headers, "X-Config-Token");
        String contentType = request.getContentType();
        if (contentType != null && !contentType.isBlank()) {
            headers.set(HttpHeaders.CONTENT_TYPE, contentType);
        }
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept != null && !accept.isBlank()) {
            headers.set(HttpHeaders.ACCEPT, accept);
        }
        // 服务令牌：只认服务端配置，浏览器的 X-Admin-Token 直接被覆盖
        if (!adminToken.isEmpty()) {
            headers.set("X-Admin-Token", adminToken);
        }

        byte[] body = readBody(request);
        HttpEntity<byte[]> entity = new HttpEntity<>(body.length == 0 ? null : body, headers);

        try {
            ResponseEntity<byte[]> response = restTemplate.exchange(
                    target, HttpMethod.valueOf(method), entity, byte[].class);

            HttpHeaders out = new HttpHeaders();
            MediaType responseType = response.getHeaders().getContentType();
            if (responseType != null) {
                out.setContentType(responseType);
            }
            return new ResponseEntity<>(response.getBody(), out, response.getStatusCode());
        } catch (HttpStatusCodeException e) {
            // agent 的 401 / 404 是正常业务语义，要原样回给前端，不能变成 500
            HttpHeaders out = new HttpHeaders();
            if (e.getResponseHeaders() != null
                    && e.getResponseHeaders().getContentType() != null) {
                out.setContentType(e.getResponseHeaders().getContentType());
            }
            log.info("/admin/api 代理返回 {}：{}", e.getStatusCode(), LogSanitizer.maskUri(target));
            return new ResponseEntity<>(e.getResponseBodyAsByteArray(), out, e.getStatusCode());
        } catch (Exception e) {
            log.error("/admin/api 代理失败：{}", LogSanitizer.maskUri(target), e);
            return text(HttpStatus.BAD_GATEWAY, "agent 服务不可达");
        }
    }

    private String buildTargetUrl(HttpServletRequest request) {
        String query = request.getQueryString();
        String path = request.getRequestURI();
        return baseUrl + path + (query == null || query.isEmpty() ? "" : "?" + query);
    }

    private static void copyHeader(HttpServletRequest request, HttpHeaders headers, String name) {
        String value = request.getHeader(name);
        if (value != null && !value.isBlank()) {
            headers.set(name, value);
        }
    }

    private static byte[] readBody(HttpServletRequest request) throws IOException {
        try (InputStream in = request.getInputStream()) {
            return in.readAllBytes();
        }
    }

    private static ResponseEntity<byte[]> text(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.TEXT_PLAIN)
                .body(message.getBytes(StandardCharsets.UTF_8));
    }

    private static String trimTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
