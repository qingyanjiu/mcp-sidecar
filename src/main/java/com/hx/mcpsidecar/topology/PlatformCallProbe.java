package com.hx.mcpsidecar.topology;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 平台真实调用采样：sidecar 每次访问业务平台都记一次耗时，每 10 秒把这一窗口的
 * 样本批量上报给 agent 的 {@code POST /admin/api/platform-probe}，供运营大屏计算
 * 「MCP → 业务平台」这一跳（取近 5 分钟 P50）。
 *
 * <p>约束：</p>
 * <ul>
 *   <li>{@link #record} 只入队，不做任何 IO，不能拖慢真实业务调用；</li>
 *   <li>上报失败直接丢弃本批样本，不重试、不落盘，避免拖垮主链路；</li>
 *   <li>队列有上限，满了丢最旧的样本；</li>
 *   <li>上报用的 RestTemplate 固定 2s 超时，agent 不可达时不能卡住调度线程。</li>
 * </ul>
 */
@Slf4j
@Component
public class PlatformCallProbe {

    private static final int MAX_BUFFER = 2000;
    private static final int MAX_BATCH = 500;

    private final ConcurrentLinkedDeque<long[]> samples = new ConcurrentLinkedDeque<>();
    /** 队列长度计数，避免每次 record 都遍历 ConcurrentLinkedDeque.size()。 */
    private final AtomicInteger pending = new AtomicInteger();
    private final RestTemplate restTemplate;
    private volatile boolean warnedNoAgent = false;

    @Value("${topology.enabled:true}")
    private boolean enabled;

    /** agent（ai-agentic-app）HTTP 根地址；留空则从 llm.wsPath.chat 推导。 */
    @Value("${topology.agent-base-url:}")
    private String agentBaseUrl;

    /** 与 agent 的 ADMIN_API_TOKEN 一致；留空 = agent 未启用服务令牌。 */
    @Value("${topology.admin-token:${ADMIN_API_TOKEN:}}")
    private String adminToken;

    @Value("${llm.wsPath.chat:}")
    private String agentWsPath;

    public PlatformCallProbe() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(2000);
        this.restTemplate = new RestTemplate(factory);
    }

    /** 记一次真实平台调用；失败样本也保留耗时，便于区分「连不上」和「接口 5xx」。 */
    public void record(boolean ok, long latencyMs) {
        if (!enabled) {
            return;
        }
        if (pending.incrementAndGet() > MAX_BUFFER && samples.pollFirst() != null) {
            pending.decrementAndGet();
        }
        samples.addLast(new long[]{ok ? 1L : 0L, Math.max(0L, latencyMs)});
    }

    @Scheduled(
            fixedDelayString = "${topology.report-interval-ms:10000}",
            initialDelayString = "${topology.report-interval-ms:10000}")
    public void flush() {
        if (!enabled) {
            return;
        }
        String baseUrl = resolveAgentBaseUrl();
        if (!StringUtils.hasText(baseUrl)) {
            if (!warnedNoAgent) {
                warnedNoAgent = true;
                log.info("平台调用样本未上报：未配置 topology.agent-base-url，"
                        + "且无法从 llm.wsPath.chat 推导 agent 地址");
            }
            samples.clear();
            pending.set(0);
            return;
        }

        List<Map<String, Object>> batch = new ArrayList<>();
        long[] item;
        while (batch.size() < MAX_BATCH && (item = samples.pollFirst()) != null) {
            pending.decrementAndGet();
            Map<String, Object> sample = new HashMap<>(2);
            sample.put("ok", item[0] == 1L);
            sample.put("latency_ms", item[1]);
            batch.add(sample);
        }
        if (batch.isEmpty()) {
            return;
        }

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            if (StringUtils.hasText(adminToken)) {
                headers.set("X-Admin-Token", adminToken.trim());
            }
            Map<String, Object> body = new HashMap<>(1);
            body.put("samples", batch);
            restTemplate.postForEntity(baseUrl + "/admin/api/platform-probe",
                    new HttpEntity<>(body, headers), Void.class);
        } catch (Exception e) {
            // 埋点失败绝不能影响业务；本批直接丢弃，下一窗口重新累积
            log.debug("平台调用样本上报失败（丢弃 {} 条）: {}", batch.size(), e.toString());
        }
    }

    /**
     * agent 地址：显式配置优先；否则从 llm.wsPath.chat
     * （ws://agentic-app:8001/chat/%s/%s）推导出 http://agentic-app:8001。
     */
    private String resolveAgentBaseUrl() {
        if (StringUtils.hasText(agentBaseUrl)) {
            String trimmed = agentBaseUrl.trim();
            return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        }
        if (!StringUtils.hasText(agentWsPath)) {
            return "";
        }
        try {
            // wsPath 形如 ws://agentic-app:8001/chat/%s/%s：%s 不是合法转义，
            // 先用占位符替换掉再交给 URI 解析。
            URI uri = URI.create(agentWsPath.trim().replace("%s", "_"));
            String host = uri.getHost();
            if (!StringUtils.hasText(host)) {
                return "";
            }
            String scheme = "wss".equalsIgnoreCase(uri.getScheme()) ? "https" : "http";
            int port = uri.getPort();
            return scheme + "://" + host + (port > 0 ? ":" + port : "");
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
