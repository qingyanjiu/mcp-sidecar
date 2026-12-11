package com.hx.mcpsidecar.config.ws;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.Map;

@Data
@Component
@ConfigurationProperties(prefix = "llm")
public class LLMConfiguration {

    private int limitSize;

    private Map<String, String> wsPath;

    /**
     * agent 的 HTTP 基地址，用于 /admin/api/** 反向代理。
     *
     * <p>和 {@link #wsPath} 指向同一个服务：WS 走 {@code /llm/**} 代理，
     * 只读统计走 {@code /admin/api/**} 代理。compose 里用
     * {@code SPRING_APPLICATION_JSON} 覆盖成 {@code http://agentic-app:8001}。</p>
     */
    private String adminApiBase;

    private Map<String, String> auth;
}
