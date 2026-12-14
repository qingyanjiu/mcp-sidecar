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

import java.nio.charset.StandardCharsets;

/**
 * {@code /chat/sessions/**} 反向代理：把会话历史只读接口转给 agentic-app。
 *
 * <p><b>为什么也要 sidecar 转发。</b> 和 {@link AdminApiProxyController} 同一个理由：
 * agent 的 8001 只在 compose 网络里 {@code expose}，宿主机和浏览器都够不到它，
 * 只有同网络的 sidecar 能直连。</p>
 *
 * <p><b>鉴权复用运营后台那两层</b>（agent 侧 {@code chat_api} 用
 * {@code admin_api.auth.require_screen_access}）：</p>
 * <ul>
 *   <li>{@code X-Admin-Token}：服务令牌，本层注入。只认 sidecar 自己的配置，
 *       调用方传什么都会被覆盖；</li>
 *   <li>{@code X-Screen-Token}：页面口令，属于调用方的第二层凭证，
 *       这里原样透传，不读不存。</li>
 * </ul>
 *
 * <p><b>只读</b>：只放行 GET，其余方法一律 405。</p>
 */
@Slf4j
@RestController
public class ChatHistoryProxyController {

    private static final String PATH_PREFIX = "/chat/sessions/";

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String adminToken;

    public ChatHistoryProxyController(
            RestTemplate restTemplate,
            LLMConfiguration llmConfiguration,
            @Value("${ADMIN_API_TOKEN:}") String adminToken) {
        this.restTemplate = restTemplate;
        this.baseUrl = trimTrailingSlash(llmConfiguration.getAdminApiBase());
        this.adminToken = adminToken == null ? "" : adminToken.trim();
        log.info("/chat/sessions 代理已启用：{}", this.baseUrl);
    }

    @RequestMapping("/chat/sessions/**")
    public ResponseEntity<byte[]> proxy(HttpServletRequest request) {
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            return text(HttpStatus.METHOD_NOT_ALLOWED, "只读接口，仅支持 GET");
        }

        String path = request.getRequestURI();
        // 防御性校验：即使过滤器放行了，也不允许路径穿越把请求带出 /chat/sessions/。
        if (!path.startsWith(PATH_PREFIX) || path.contains("..")) {
            return text(HttpStatus.NOT_FOUND, "非法路径");
        }

        String target = buildTargetUrl(request);

        HttpHeaders headers = new HttpHeaders();
        // 页面口令：调用方带的，原样透传
        copyHeader(request, headers, "X-Screen-Token");
        copyHeader(request, headers, "X-Config-Token");
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept != null && !accept.isBlank()) {
            headers.set(HttpHeaders.ACCEPT, accept);
        }
        // 服务令牌：只认服务端配置，调用方传的 X-Admin-Token 直接被覆盖
        if (!adminToken.isEmpty()) {
            headers.set("X-Admin-Token", adminToken);
        }

        try {
            ResponseEntity<byte[]> response = restTemplate.exchange(
                    target, HttpMethod.GET, new HttpEntity<Void>(null, headers), byte[].class);

            HttpHeaders out = new HttpHeaders();
            MediaType responseType = response.getHeaders().getContentType();
            if (responseType != null) {
                out.setContentType(responseType);
            }
            return new ResponseEntity<>(response.getBody(), out, response.getStatusCode());
        } catch (HttpStatusCodeException e) {
            // agent 的 401 / 404 是正常业务语义，要原样回给调用方，不能变成 500
            HttpHeaders out = new HttpHeaders();
            if (e.getResponseHeaders() != null
                    && e.getResponseHeaders().getContentType() != null) {
                out.setContentType(e.getResponseHeaders().getContentType());
            }
            log.info("/chat/sessions 代理返回 {}：{}", e.getStatusCode(), LogSanitizer.maskUri(target));
            return new ResponseEntity<>(e.getResponseBodyAsByteArray(), out, e.getStatusCode());
        } catch (Exception e) {
            log.error("/chat/sessions 代理失败：{}", LogSanitizer.maskUri(target), e);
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
