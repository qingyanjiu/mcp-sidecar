package com.hx.mcpsidecar.sanitize;

import com.hx.mcpsidecar.utils.LogSanitizer;
import com.hx.mcpsidecar.utils.UserTokenContext;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springframework.beans.factory.annotation.Value;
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

    @Value("${mcp.servers.platform.auth-mode:service}")
    private String authMode;

    @Around("@annotation(mcpTool)")
    public Object around(ProceedingJoinPoint pjp, McpTool mcpTool) throws Throwable {
        log.info("MCP工具调用[{}] 参数={}{}",
                mcpTool.name(), formatArgs(pjp), authHint());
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

    /** 把工具入参按 参数名=值 打印；值先过日志脱敏规则，token 永不落日志。 */
    private static String formatArgs(ProceedingJoinPoint pjp) {
        Object[] args = pjp.getArgs();
        if (args == null || args.length == 0) {
            return "[]";
        }
        String[] names = pjp.getSignature() instanceof MethodSignature signature
                ? signature.getParameterNames()
                : null;
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < args.length; i++) {
            if (i > 0) {
                builder.append(", ");
            }
            if (names != null && i < names.length && names[i] != null) {
                builder.append(names[i]).append('=');
            }
            builder.append(LogSanitizer.mask(String.valueOf(args[i])));
        }
        return builder.append(']').toString();
    }

    /** frontend 模式下明确提示本次 MCP 工具调用有没有透传 X-User-Token（不打印令牌值）。 */
    private String authHint() {
        if (!"frontend".equalsIgnoreCase(authMode == null ? "" : authMode.trim())) {
            return " authMode=service";
        }
        return UserTokenContext.get() == null
                ? " authMode=frontend X-User-Token=未透传"
                : " authMode=frontend X-User-Token=已透传";
    }
}
