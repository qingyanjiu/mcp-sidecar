package com.hx.mcpsidecar.service.mcp.utils;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;

/**
 * 天气查询 MCP。
 *
 * <p>数据源与前端 {@code anda_demo/src/utils/weather.ts} 保持一致：Open-Meteo
 * （免费、无需 key），坐标固定为园区中心。天气码按同一套口径收敛到场景支持的
 * 10 档天气；空气质量接口失败只影响 PM2.5，不影响天气和温度。</p>
 */
@Slf4j
@Service
public class WeatherMcp {

    private static final String TOOL_NAME_PREFIX = "weather_service:";
    private static final String TOOL_DESC_PREFIX = "天气查询类服务:";

    /** 园区中心坐标（与前端 schoolCenter 一致）：纬度、经度。 */
    private static final double LATITUDE = 31.7491;
    private static final double LONGITUDE = 117.1110;

    static final String FORECAST_URL =
        "https://api.open-meteo.com/v1/forecast?latitude=" + LATITUDE + "&longitude=" + LONGITUDE
            + "&current=weather_code,temperature_2m,wind_speed_10m,wind_direction_10m"
            + "&daily=temperature_2m_max,temperature_2m_min"
            + "&timezone=auto&forecast_days=1";

    static final String AIR_QUALITY_URL =
        "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + LATITUDE
            + "&longitude=" + LONGITUDE + "&current=pm2_5";

    private static final String WEATHER_FALLBACK = "多云";

    private static final String[] WIND_DIRECTIONS = {
        "北", "东北", "东", "东南", "南", "西南", "西", "西北"
    };

    /** WMO weather_code → 场景 10 档天气（与前端 weatherCodes.ts 一致）。 */
    private static final Map<Integer, String> WMO_WEATHER_MAP = Map.ofEntries(
        Map.entry(0, "晴天"),
        Map.entry(1, "多云"),
        Map.entry(2, "多云"),
        Map.entry(3, "阴天"),
        Map.entry(45, "雾"),
        Map.entry(48, "雾"),
        Map.entry(51, "小雨"),
        Map.entry(53, "小雨"),
        Map.entry(55, "小雨"),
        Map.entry(56, "小雨"),
        Map.entry(57, "小雨"),
        Map.entry(61, "小雨"),
        Map.entry(63, "中雨"),
        Map.entry(65, "中雨"),
        Map.entry(66, "小雨"),
        Map.entry(67, "中雨"),
        Map.entry(71, "小雪"),
        Map.entry(73, "中雪"),
        Map.entry(75, "暴雪"),
        Map.entry(77, "小雪"),
        Map.entry(80, "小雨"),
        Map.entry(81, "中雨"),
        Map.entry(82, "中雨"),
        Map.entry(85, "小雪"),
        Map.entry(86, "暴雪"),
        Map.entry(95, "雷雨"),
        Map.entry(96, "雷雨"),
        Map.entry(99, "雷雨")
    );

    /** 与前端 weather.ts 的 TIMEOUT_MS 一致，避免断网时请求挂住。 */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final RestTemplate restTemplate;

    @Autowired
    public WeatherMcp(RestTemplateBuilder builder) {
        this(builder.connectTimeout(TIMEOUT).readTimeout(TIMEOUT).build());
    }

    WeatherMcp(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    @McpTool(
        name = TOOL_NAME_PREFIX + "getWeather",
        description = TOOL_DESC_PREFIX + """
            查询园区当前的真实天气（Open-Meteo），返回天气状况、当前温度、
            今日最低/最高温度、风速风向和 PM2.5。城市和日期参数仅用于结果展示。
            """
    )
    public String getWeather(
        @McpToolParam(description = "要查询天气的城市名称") String city,
        @McpToolParam(description = "查询日期，格式为YYYY-MM-DD") String date
    ) {
        JSONObject forecast = fetchJson(FORECAST_URL);
        JSONObject current = forecast == null ? null : forecast.getJSONObject("current");
        Integer wmoCode = current == null ? null : getInteger(current, "weather_code");
        if (wmoCode == null) {
            return "暂时获取不到真实天气数据，请稍后再试。";
        }

        JSONObject airQuality = fetchJson(AIR_QUALITY_URL);
        JSONObject airCurrent = airQuality == null ? null : airQuality.getJSONObject("current");

        String location = city == null || city.isBlank() ? "园区" : city.trim();
        String day = date == null || date.isBlank() ? LocalDate.now().toString() : date.trim();

        String weather = wmoToWeather(wmoCode);
        Integer temperature = getInteger(current, "temperature_2m");
        Integer tempMin = getDailyInteger(forecast, "temperature_2m_min");
        Integer tempMax = getDailyInteger(forecast, "temperature_2m_max");
        Integer windSpeed = getInteger(current, "wind_speed_10m");
        Integer windDirection = getInteger(current, "wind_direction_10m");
        Integer pm25 = airCurrent == null ? null : getInteger(airCurrent, "pm2_5");

        StringBuilder result = new StringBuilder();
        result.append(day).append(' ').append(location).append("天气：").append(weather);
        if (temperature != null) {
            result.append("，当前 ").append(temperature).append("℃");
        }
        if (tempMin != null && tempMax != null) {
            result.append("，今日 ").append(tempMin).append('~').append(tempMax).append("℃");
        }
        if (windSpeed != null) {
            result.append("，风速 ").append(windSpeed).append(" km/h");
        }
        String windLabel = windDirectionLabel(windDirection);
        if (!windLabel.isEmpty()) {
            result.append("，").append(windLabel).append("风");
        }
        if (pm25 != null) {
            result.append("，PM2.5 ").append(pm25).append(" µg/m³");
        }
        result.append('。');
        return result.toString();
    }

    private JSONObject fetchJson(String url) {
        try {
            String body = restTemplate.getForObject(url, String.class);
            return body == null ? null : JSON.parseObject(body);
        } catch (Exception e) {
            log.warn("天气接口请求失败（{}）：{}", url, e.getMessage());
            return null;
        }
    }

    static String wmoToWeather(Integer code) {
        if (code == null) {
            return WEATHER_FALLBACK;
        }
        String weather = WMO_WEATHER_MAP.get(code);
        if (weather == null) {
            log.warn("未收录的 WMO weather_code：{}", code);
            return WEATHER_FALLBACK;
        }
        return weather;
    }

    static String windDirectionLabel(Integer deg) {
        if (deg == null) {
            return "";
        }
        int index = (int) Math.round((((deg % 360) + 360) % 360) / 45.0) % 8;
        return WIND_DIRECTIONS[index];
    }

    private static Integer getInteger(JSONObject object, String key) {
        Double value = object.getDouble(key);
        return value == null ? null : (int) Math.round(value);
    }

    private static Integer getDailyInteger(JSONObject forecast, String key) {
        JSONObject daily = forecast.getJSONObject("daily");
        if (daily == null) {
            return null;
        }
        JSONArray values = daily.getJSONArray(key);
        if (values == null || values.isEmpty()) {
            return null;
        }
        Object first = values.get(0);
        return first instanceof Number number ? (int) Math.round(number.doubleValue()) : null;
    }
}
