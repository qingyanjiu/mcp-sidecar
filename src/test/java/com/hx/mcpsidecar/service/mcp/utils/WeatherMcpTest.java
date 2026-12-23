package com.hx.mcpsidecar.service.mcp.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("天气查询 MCP")
class WeatherMcpTest {

    @Test
    @DisplayName("按 Open-Meteo 响应返回中文天气摘要")
    void returnsChineseSummary() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.getForObject(WeatherMcp.FORECAST_URL, String.class)).thenReturn("""
                {
                  "current": {
                    "weather_code": 1,
                    "temperature_2m": 22.4,
                    "wind_speed_10m": 12.6,
                    "wind_direction_10m": 135
                  },
                  "daily": {
                    "temperature_2m_max": [26.2],
                    "temperature_2m_min": [17.8]
                  }
                }
                """);
        when(restTemplate.getForObject(WeatherMcp.AIR_QUALITY_URL, String.class))
                .thenReturn("{\"current\":{\"pm2_5\":35.4}}");

        WeatherMcp weatherMcp = new WeatherMcp(restTemplate);
        String result = weatherMcp.getWeather("合肥", "2026-12-23");

        assertEquals(
                "2026-12-23 合肥天气：多云，当前 22℃，今日 18~26℃，风速 13 km/h，东南风，PM2.5 35 µg/m³。",
                result);
    }

    @Test
    @DisplayName("空气质量接口失败不影响天气与温度")
    void airQualityFailureDoesNotFailWeather() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.getForObject(WeatherMcp.FORECAST_URL, String.class)).thenReturn("""
                {
                  "current": {"weather_code": 0, "temperature_2m": 20},
                  "daily": {"temperature_2m_max": [25], "temperature_2m_min": [15]}
                }
                """);
        when(restTemplate.getForObject(WeatherMcp.AIR_QUALITY_URL, String.class))
                .thenThrow(new RuntimeException("timeout"));

        String result = new WeatherMcp(restTemplate).getWeather("", "");

        assertTrue(result.startsWith(LocalDate.now() + " 园区天气：晴天，当前 20℃，今日 15~25℃"), result);
        assertFalse(result.contains("PM2.5"), result);
    }

    @Test
    @DisplayName("天气接口失败或缺少天气码时返回友好提示")
    void weatherFailureReturnsFriendlyMessage() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.getForObject(WeatherMcp.FORECAST_URL, String.class))
                .thenThrow(new RuntimeException("connect timed out"));

        String result = new WeatherMcp(restTemplate).getWeather("合肥", "2026-12-23");

        assertEquals("暂时获取不到真实天气数据，请稍后再试。", result);
    }

    @Test
    @DisplayName("WMO 天气码按前端口径映射并兜底")
    void mapsWmoCodes() {
        assertEquals("晴天", WeatherMcp.wmoToWeather(0));
        assertEquals("阴天", WeatherMcp.wmoToWeather(3));
        assertEquals("雾", WeatherMcp.wmoToWeather(48));
        assertEquals("中雨", WeatherMcp.wmoToWeather(82));
        assertEquals("暴雪", WeatherMcp.wmoToWeather(86));
        assertEquals("雷雨", WeatherMcp.wmoToWeather(95));
        assertEquals("多云", WeatherMcp.wmoToWeather(999));
        assertEquals("多云", WeatherMcp.wmoToWeather(null));
    }

    @Test
    @DisplayName("风向按 8 方位取中文，并处理负值和越界")
    void mapsWindDirection() {
        assertEquals("北", WeatherMcp.windDirectionLabel(0));
        assertEquals("东北", WeatherMcp.windDirectionLabel(45));
        assertEquals("东", WeatherMcp.windDirectionLabel(90));
        assertEquals("东南", WeatherMcp.windDirectionLabel(135));
        assertEquals("南", WeatherMcp.windDirectionLabel(180));
        assertEquals("西南", WeatherMcp.windDirectionLabel(225));
        assertEquals("西", WeatherMcp.windDirectionLabel(270));
        assertEquals("西北", WeatherMcp.windDirectionLabel(315));
        assertEquals("北", WeatherMcp.windDirectionLabel(360));
        assertEquals("西", WeatherMcp.windDirectionLabel(-90));
        assertEquals("", WeatherMcp.windDirectionLabel(null));
    }
}
