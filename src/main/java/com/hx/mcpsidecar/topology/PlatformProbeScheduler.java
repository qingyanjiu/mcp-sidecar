package com.hx.mcpsidecar.topology;

import com.hx.mcpsidecar.config.ws.LLMConfiguration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务平台探活：定时打一次认证接口，只判断「接口通不通」，不要求真的认证成功。
 *
 * <p><b>为什么要它。</b>大屏的 platform 跳原本只认 sidecar 上报的「真实业务调用」
 * 样本。没人用业务功能时窗口内没有样本，那一跳就永远显示 -- 并标 down。
 * 这和 client 跳「页面不开就没数据」是同一类问题：监控不该依赖使用者行为。
 * 现在补一条定时探活，语义变成「平台接口可达性」。</p>
 *
 * <p><b>怎么探。</b>拿 {@code llm.auth.url} 这个认证地址模板，用<b>空凭据</b>
 * 请求一次：平台正常会回 401/400（未登录），这恰好证明接口活着。
 * 所以不需要真实 token，也不会把任何凭据写进代码或日志。
 * 判定口径与 agent 侧的前端探测一致：4xx 算可达，只有 5xx 和连接失败算不可用。</p>
 *
 * <p><b>怎么上报。</b>按 agent 约定的 {@code POST /admin/api/platform-probe} 上报，
 * 一次一条。<b>失败样本带 {@code latency_ms=null}</b>，这样大屏能区分
 * 「窗口内没有流量」和「调用全失败」——前者是没数据，后者是真故障。</p>
 */
@Slf4j
@Component
public class PlatformProbeScheduler {

    private final RestTemplate restTemplate;
    private final LLMConfiguration llmConfiguration;
    private final String adminToken;

    public PlatformProbeScheduler(
            RestTemplate restTemplate,
            LLMConfiguration llmConfiguration,
            @Value("${ADMIN_API_TOKEN:}") String adminToken) {
        this.restTemplate = restTemplate;
        this.llmConfiguration = llmConfiguration;
        this.adminToken = adminToken == null ? "" : adminToken.trim();

        if (authUrlTemplate().isEmpty()) {
            log.warn("平台探活未启用：llm.auth.url 为空，配好 PLATFORM_AUTH_URL 后自动开始上报");
        } else if (this.adminToken.isEmpty()) {
            log.warn("平台探活：ADMIN_API_TOKEN 为空 —— agent 侧会把服务令牌这一层当作未启用");
        } else {
            log.info("平台探活已启用：定时探认证接口并上报 /admin/api/platform-probe");
        }
    }

    /** 认证地址模板，形如 {@code http://host/auth/check?token=%s&userId=%s}。 */
    private String authUrlTemplate() {
        Map<String, String> auth = llmConfiguration.getAuth();
        if (auth == null) {
            return "";
        }
        String url = auth.get("url");
        return url == null ? "" : url.trim();
    }

    /**
     * 定时探一次。间隔默认 10 秒，与大屏轮询周期一致；首轮延迟 15 秒，
     * 避开应用启动时的连接池预热。
     */
    @Scheduled(
            fixedDelayString = "${topology.probe.interval-ms:10000}",
            initialDelayString = "${topology.probe.initial-delay-ms:15000}")
    public void probe() {
        String template = authUrlTemplate();
        if (template.isEmpty()) {
            return;
        }

        String target;
        try {
            // 空 token / 空 userId：故意用无效凭据，只关心接口有没有响应
            target = String.format(template, "", "");
        } catch (RuntimeException e) {
            log.warn("平台探活跳过：llm.auth.url 不是合法的格式模板（{}）", e.getMessage());
            return;
        }

        long started = System.nanoTime();
        boolean ok;
        try {
            restTemplate.getForEntity(target, String.class);
            ok = true;
        } catch (HttpStatusCodeException e) {
            // 4xx = 平台活着并把我们挡了（未登录），算可达；5xx 才是平台异常
            ok = e.getStatusCode().value() < 500;
        } catch (Exception e) {
            ok = false;
            log.debug("平台探活请求失败，按不可达处理：{}", e.getClass().getSimpleName());
        }
        int elapsedMs = (int) ((System.nanoTime() - started) / 1_000_000);

        report(ok, ok ? elapsedMs : null);
    }

    /** 上报一条样本；失败样本不带耗时，避免把失败伪装成慢。 */
    private void report(boolean ok, Integer latencyMs) {
        String base = trimTrailingSlash(llmConfiguration.getAdminApiBase());
        if (base.isEmpty()) {
            log.debug("平台探活跳过上报：llm.adminApiBase 为空");
            return;
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (!adminToken.isEmpty()) {
            headers.set("X-Admin-Token", adminToken);
        }

        Map<String, Object> sample = new HashMap<>();
        sample.put("ok", ok);
        sample.put("latency_ms", ok ? latencyMs : null);
        Map<String, Object> body = Map.of("samples", List.of(sample));

        try {
            restTemplate.postForEntity(
                    base + "/admin/api/platform-probe",
                    new HttpEntity<>(body, headers),
                    String.class);
        } catch (Exception e) {
            // 上报失败不能影响主流程，也不能刷屏：agent 还没起来时每 10 秒一次
            log.debug("平台探活上报失败：{}", e.getClass().getSimpleName());
        }
    }

    private static String trimTrailingSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
