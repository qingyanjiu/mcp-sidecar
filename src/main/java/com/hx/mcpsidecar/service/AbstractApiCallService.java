package com.hx.mcpsidecar.service;

import com.hx.mcpsidecar.topology.PlatformCallProbe;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.web.client.RestTemplate;

import java.util.Date;
import java.util.Map;
import java.util.function.Supplier;

public abstract class AbstractApiCallService {

    // 暂存token数据，简单点就放在内存里了
    protected Map<String, Object> tokenMap = new java.util.concurrent.ConcurrentHashMap<>();

    /** 真实平台调用采样；运营大屏的「MCP → 业务平台」跳用它算 P50。 */
    @Autowired(required = false)
    private PlatformCallProbe platformCallProbe;

    // 应用名称，默认公司platform应用
    protected String getServerName() {
        return "platform";
    }

    // token过期时间, 默认半小时
    protected long getTokenExpiration() {
        return 1_800_000;
    }

    // 登录对应系统获取token
    public abstract void login();

    /**
     * 请求前在header中拼接认证token
     * @return
     */
    protected HttpHeaders initHeaderAuthorization() {
        String token = getToken();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Authorization", "Bearer " + token);
        return headers;
    }

    /**
     * 获取token
     */
    protected String getToken() {
        // 如果有token，判断是否过
        if (tokenMap.containsKey("token")) {
            String token = (String) tokenMap.get("token");
            long expire = (long) tokenMap.get("expire");
            long currentTime = new Date().getTime();
            // 过期重新取
            if (currentTime >= expire) {
                login();
                token = (String) tokenMap.get("token");
            }
            // 不过期，直接用
            return token;
        } else {
            // 如果没有token，说明还没有第一次获取token，直接获取
            login();
            return (String) tokenMap.get("token");
        }
    }

    // 从子类获取 restTemplate
    abstract protected RestTemplate getRestTemplate();

    /**
     * 给一次真实平台调用计时并采样。埋点只入内存队列，不产生额外 IO；
     * 采样组件缺失（单测/裁剪部署）时退化为直接执行。
     */
    protected <T> T recordCall(Supplier<T> call) {
        long startedAt = System.nanoTime();
        boolean ok = false;
        try {
            T result = call.get();
            ok = true;
            return result;
        } finally {
            PlatformCallProbe probe = platformCallProbe;
            if (probe != null) {
                probe.record(ok, (System.nanoTime() - startedAt) / 1_000_000L);
            }
        }
    }

    // 封装通用Get调用逻辑
    protected ResponseEntity<Map> get(String url) {
        return recordCall(() -> {
            HttpHeaders headers = initHeaderAuthorization();
            HttpEntity<Void> request = new HttpEntity<>(headers);
            RestTemplate restTemplate = getRestTemplate();
            return restTemplate.exchange(url, HttpMethod.GET, request, Map.class);
        });
    }

    // 封装通用不登录Get调用逻辑
    protected ResponseEntity<Map> getWithTokenInHeader(String url, String token) {
        return recordCall(() -> {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Authorization", "Bearer " + token);
            HttpEntity<Void> request = new HttpEntity<>(headers);
            RestTemplate restTemplate = getRestTemplate();
            return restTemplate.exchange(url, HttpMethod.GET, request, Map.class);
        });
    }

    // 封装通用Post调用逻辑
    protected ResponseEntity<Map> post(String url, Map<String, Object> data) {
        return recordCall(() -> {
            HttpHeaders headers = initHeaderAuthorization();
            // 封装请求
            HttpEntity<Map<String, Object>> request = new HttpEntity<>(data, headers);
            RestTemplate restTemplate = getRestTemplate();
            // 发送 POST
            return restTemplate.exchange(url, HttpMethod.POST, request, Map.class);
        });
    }
}
