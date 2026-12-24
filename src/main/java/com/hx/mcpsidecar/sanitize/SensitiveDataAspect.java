package com.hx.mcpsidecar.sanitize;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springframework.stereotype.Component;

/**
 * MCP 工具出口的兜底脱敏切面：拦下所有 {@link McpTool} 方法，返回前交给
 * {@link SensitiveDataSanitizer} 处理，只命中四类非常敏感信息才改动。
 *
 * <p>与 {@code MockDataAspect} 同样的代理前提：MCP 框架扫描注解走
 * {@code AopUtils.getTargetClass(bean)}，调用走 {@code Method.invoke(代理 bean)}，
 * 所以注解发现不受代理影响、调用会进到本切面。</p>
 */
@Slf4j
@Aspect
@Component
public class SensitiveDataAspect {

    @Around("@annotation(mcpTool)")
    public Object around(ProceedingJoinPoint pjp, McpTool mcpTool) throws Throwable {
        Object result = pjp.proceed();
        if (!(result instanceof String text)) {
            return result;
        }
        String sanitized = SensitiveDataSanitizer.sanitize(text);
        if (!sanitized.equals(text)) {
            // 不打印脱敏前的值
            log.info("MCP工具[{}] 返回命中敏感信息兜底脱敏", mcpTool.name());
        }
        return sanitized;
    }
}
