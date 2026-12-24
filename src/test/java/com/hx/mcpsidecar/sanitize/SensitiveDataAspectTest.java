package com.hx.mcpsidecar.sanitize;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 脱敏切面接线测试：真实 Spring 上下文，验证 {@code @McpTool} 方法返回前会进切面，
 * 且只有命中敏感信息才改动返回。
 */
@DisplayName("脱敏切面接线")
class SensitiveDataAspectTest {

    @Configuration
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class TestConfig {

        @Bean
        SensitiveDataAspect sensitiveDataAspect() {
            return new SensitiveDataAspect();
        }

        @Bean
        ToolStub toolStub() {
            return new ToolStub();
        }
    }

    /** 测试用工具：一个含手机号返回、一个普通返回，外加一个不是工具的方法 */
    static class ToolStub {

        @McpTool(name = "test:phone", description = "返回含手机号的文本")
        public String phone() {
            return "联系人 13812345678";
        }

        @McpTool(name = "test:plain", description = "返回普通文本")
        public String plain() {
            return "设备总数 10579";
        }

        public String notATool() {
            return "联系人 13812345678";
        }
    }

    @Test
    @DisplayName("@McpTool 方法返回经切面脱敏，非工具方法不受影响")
    void mcpToolResultIsSanitized() throws Exception {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(TestConfig.class)) {
            ToolStub bean = ctx.getBean(ToolStub.class);
            assertTrue(AopUtils.isAopProxy(bean), "工具类应被切面代理");

            Method phone = AopUtils.getTargetClass(bean).getMethod("phone");
            assertEquals("联系人 138****5678", phone.invoke(bean));
            assertEquals("联系人 13812345678", bean.notATool());
        }
    }

    @Test
    @DisplayName("不含敏感信息的工具返回保持不变")
    void plainResultUntouched() throws Exception {
        try (AnnotationConfigApplicationContext ctx =
                     new AnnotationConfigApplicationContext(TestConfig.class)) {
            ToolStub bean = ctx.getBean(ToolStub.class);
            Method plain = AopUtils.getTargetClass(bean).getMethod("plain");
            assertEquals("设备总数 10579", plain.invoke(bean));
        }
    }
}
