package com.hx.mcpsidecar.config.ws;

import com.hx.mcpsidecar.service.IAuthService;
import com.hx.mcpsidecar.service.LLMChatLimiter;
import com.hx.mcpsidecar.utils.LogSanitizer;
import com.hx.mcpsidecar.utils.UrlUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.concurrent.ListenableFuture;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import java.io.IOException;
import java.net.URI;

@Slf4j
@Component
public class ProxyWebSocketHandler implements WebSocketHandler {

    @Autowired
    private LLMConfiguration llmConfiguration;

    @Autowired
    private IAuthService authService;

    @Autowired
    private LLMChatLimiter llmChatLimiter;

    /** 平台鉴权模式：frontend 时把用户 token 透传给 agentic-app；默认 service 不透传。 */
    @Value("${mcp.servers.platform.auth-mode:service}")
    private String authMode;

    private boolean isFrontendMode() {
        return "frontend".equalsIgnoreCase(authMode == null ? "" : authMode.trim());
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession client) throws Exception {
        String token = (String) client.getAttributes().get("token");
        String userId = (String) client.getAttributes().get("userId");
        String sessionId = (String) client.getAttributes().get("sessionId");

        // 先判空再处理 token，否则未带 Authorization 头的握手会在这里 NPE，
        // 客户端也收不到下面的 UNAUTHORIZED 提示。
        if (token == null || token.isBlank()) {
            log.warn("ws握手未携带token(Authorization头和query参数均为空)，系统拦截此对话请求, uri={}",
                    LogSanitizer.maskUri(client.getUri()));
            sendAndClose(client, "{\"error\":\"UNAUTHORIZED\",\"message\":\"未检测到token或者userId信息!\"}",
                    CloseStatus.NOT_ACCEPTABLE);
            return;
        }
        if (userId == null || userId.isBlank()) {
            log.warn("ws握手未携带userId(query参数为空)，系统拦截此对话请求, uri={}",
                    LogSanitizer.maskUri(client.getUri()));
            sendAndClose(client, "{\"error\":\"UNAUTHORIZED\",\"message\":\"未检测到token或者userId信息!\"}",
                    CloseStatus.NOT_ACCEPTABLE);
            return;
        }

        if (token.startsWith("Bearer ")) {
            // 去Bearer头
            token = token.substring(7);
        }
        // 1.验证用户登录
        boolean validSession;
        try {
            validSession = authService.validateToken(token, userId);
        } catch (Exception e) {
            // 认证依赖（Platform /llmChat/auth）不可用时拒绝连接：fail-closed，不回细节，
            // 也不占限流许可（限流 tryToChat 在下面才调）。
            log.warn("ws token 校验异常，拒绝连接: userId={}, uri={}, error={}",
                    userId, LogSanitizer.maskUri(client.getUri()), e.getClass().getSimpleName());
            sendAndClose(client, "{\"error\":\"UNAUTHORIZED\",\"message\":\"认证服务暂不可用，请稍后再试!\"}",
                    CloseStatus.SERVER_ERROR);
            return;
        }
        if (!validSession) {
            log.info("不可用的token，系统拦截此对话请求, userId={}", userId);
            sendAndClose(client, "{\"error\":\"UNAUTHORIZED\",\"message\":\"用户未登录!\"}",
                    CloseStatus.NOT_ACCEPTABLE);
            return;
        }
        // 2.并发限制
        if (!llmChatLimiter.tryToChat(userId)) {
            log.info("当前使用人数多，系统拦截此对话请求, userId={}", userId);
            sendAndClose(client, "{\"error\":\"TOO_MANY_REQUESTS\",\"message\":\"当前用户数太多，请稍后再试!\"}",
                    CloseStatus.POLICY_VIOLATION);
            return;
        }

        String wsUrl = "";
        String path = client.getUri().getPath();
        // 根据前缀判断代理哪个ws请求
        if (path.startsWith("/llm/chat")) {
            wsUrl = llmConfiguration.getWsPath().get("chat");
        } else if (path.startsWith("/llm/gen_doc")) {
            wsUrl = llmConfiguration.getWsPath().get("gen_doc");
        }
        // sessionId 来自客户端 query，作为后端 WS 的路径段必须编码，
        // 防止 ../ 或 / 改变代理目标路径。
        wsUrl = String.format(wsUrl,
                UrlUtils.encodePathSegment(userId),
                UrlUtils.encodePathSegment(String.valueOf(sessionId)));
        URI uri = URI.create(wsUrl);
        // frontend 模式把用户 token 通过握手头透传给 agentic-app，后续 MCP 请求靠它调平台；
        // 不写日志、不放 URL。
        WebSocketHttpHeaders backendHeaders = backendHeaders(token);
        // 连接到后端 Python WS
        StandardWebSocketClient wsClient = new StandardWebSocketClient();
        ListenableFuture<WebSocketSession> future =
            wsClient.doHandshake(new BackendHandler(client, uri), backendHeaders, uri);
        WebSocketSession backendSession = future.get();

        // 将后端会话放到属性里，便于转发
        client.getAttributes().put("backend", backendSession);
    }

    @Override
    public void handleMessage(WebSocketSession client, WebSocketMessage<?> message) throws Exception {
        WebSocketSession backend = (WebSocketSession) client.getAttributes().get("backend");
        if (backend == null || !backend.isOpen()) {
            log.warn("后端ws会话不可用，忽略客户端消息");
            return;
        }
        // 直接转发客户端消息到 Python 后端
        backend.sendMessage(message);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession client, CloseStatus status) throws Exception {
        WebSocketSession backend = (WebSocketSession) client.getAttributes().get("backend");
        if (backend != null && backend.isOpen()) {
            backend.close();
        }
        String userId = (String) client.getAttributes().get("userId");
        // 握手阶段就被拦截的连接没有 userId，也没有占用过信号量，不能在这里 NPE
        if (userId == null || userId.isBlank()) {
            log.info("ws连接关闭，未携带userId，无需释放信号量");
            return;
        }
        // 释放信号量限流许可
        llmChatLimiter.completeChat(userId);
        log.info("ws连接关闭，自动释放信号量, userId - {}", userId);
    }

    @Override
    public boolean supportsPartialMessages() {
        return false;
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {

    }

    /** 先回一条错误 JSON 再关连接，避免每个拒绝分支重复 sendMessage + close。 */
    private void sendAndClose(WebSocketSession client, String payload, CloseStatus status) throws IOException {
        client.sendMessage(new TextMessage(payload));
        client.close(status);
    }

    /** 转发给 agentic-app 的握手头：frontend 模式带 X-User-Token，service 模式为空。 */
    WebSocketHttpHeaders backendHeaders(String token) {
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        if (isFrontendMode()) {
            headers.add("X-User-Token", token);
        }
        return headers;
    }

}
