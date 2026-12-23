package com.hx.mcpsidecar.service.mcp.platform;

import com.alibaba.fastjson2.JSON;
import com.hx.mcpsidecar.mock.DynamicMockData;
import com.hx.mcpsidecar.mock.MockData;
import com.hx.mcpsidecar.service.IApiCallService;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 食堂管理mcp工具集 - 来自platform平台
 */
@Service
public class PlatformDiningHallMcp implements DynamicMockData {

    private static final String TOOL_NAME_PREFIX = "canteen:";
    private static final String TOOL_DESC_PREFIX = "食堂管理服务:";

    // 查询每周食谱接口URL
    public static final String WEEKLY_RECIPE_URL = "/calldevice/dininghall/getWeeklyRecipe";
    // 接口必传参数:调用方标识(生产者编码)
    public static final String PRODUCER_CODE = "zhiye";
    // 接口必传参数:协议版本号
    public static final String PROTOCOL_VERSION = "V1.0";

    // 查询菜品热度排行接口URL
    public static final String DISH_POPULARITY_URL = "/canteen/getDishPopularity";
    // 查询就餐人数统计接口URL
    public static final String DINING_COUNT_URL = "/canteen/diningCount";

    // 就餐人数 mock 数据：每餐不超过 600 人
    private static final int MOCK_BREAKFAST_COUNT = 386;
    private static final int MOCK_LUNCH_COUNT = 568;
    private static final int MOCK_DINNER_COUNT = 492;
    private static final String MOCK_PENDING = "待统计";
    private static final LocalTime MOCK_BREAKFAST_READY = LocalTime.of(6, 0);
    private static final LocalTime MOCK_LUNCH_READY = LocalTime.of(13, 0);
    private static final LocalTime MOCK_DINNER_READY = LocalTime.of(18, 0);

    // 周菜谱缓存：key = 本周一日期（yyyy-MM-dd），value = 整形后的整周菜谱数据
    // 周菜谱一周内基本不变，重复查询直接返回缓存、不再打平台（平台每次返回整周数据，很慢又很大）
    // key 带"本周一"，周切换时自动换 key；写入时只保留当周数据，旧周缓存即时清理
    private static final Map<String, Object> WEEK_MENU_CACHE = new ConcurrentHashMap<>();

    /**
     * 返回本周一的日期字符串，作为周菜谱缓存的 key
     */
    private static String getWeekKey() {
        LocalDate today = LocalDate.now();
        // DayOfWeek.getValue(): 周一=1 ... 周日=7，本周一 = 今天 - (周几 - 1)
        LocalDate monday = today.minusDays(today.getDayOfWeek().getValue() - 1L);
        return monday.toString();
    }

    @Autowired
    @Qualifier("platformApiCallServiceImpl")
    private IApiCallService platformApiCallServiceImpl;

    // @MockData
    @McpTool(
            name = TOOL_NAME_PREFIX + "getWeekMenu",
            description = TOOL_DESC_PREFIX + """
            查询食堂每周食谱,返回当周每天的食谱数组,每个元素结构如下:
            - day: 星期几,如"周一"
            - breakfast / lunch / dinner: 早/中/晚餐菜品数组,每道菜包含:
              - dishName: 菜名
              - price: 价格
            请根据用户问题(如"今天中午吃什么"/"本周菜谱")从返回中提取对应信息回答。
            """
    )
    public String getWeeklyRecipe() {
        // 周菜谱按"本周一"缓存：重复查询直接返回缓存，不打平台
        String weekKey = getWeekKey();
        Object cached = WEEK_MENU_CACHE.get(weekKey);
        if (cached != null) {
            return JSON.toJSONString(cached);
        }

        // 首次查询该周：POST 平台拉整周菜谱
        // 该接口是 POST 方式，producerCode / protocolVersion 要放请求体里，不能拼 query
        String url = platformApiCallServiceImpl.getBaseUrl() + WEEKLY_RECIPE_URL;
        Map<String, Object> body = new HashMap<>();
        body.put("producerCode", PRODUCER_CODE);
        body.put("protocolVersion", PROTOCOL_VERSION);
        Object raw = platformApiCallServiceImpl.doPostCall(url, body);

        // 整形：只保留 day / 餐次 / dishName / price，丢掉 image/elementJson 等长字段，
        // 减小传输体积，也减少 Python 端喂给 LLM 的 token，然后缓存整形后的数据
        List<Map<String, Object>> shaped = shapeWeeklyRecipe(raw);
        // 只有拿到真实数据才缓存，避免把空/异常结果一直缓存住
        if (!shaped.isEmpty()) {
            // 只保存当周：写入前清掉其它周的旧缓存，防止 map 无限增长
            WEEK_MENU_CACHE.keySet().removeIf(key -> !weekKey.equals(key));
            WEEK_MENU_CACHE.put(weekKey, shaped);
        }
        return JSON.toJSONString(shaped);
    }

    @MockData
    @McpTool(
            name = TOOL_NAME_PREFIX + "getDishPopularity",
            description = TOOL_DESC_PREFIX + """
            查询菜品热度排行,返回热度最高的前5道菜,每项结构如下:
            - rank: 排名
            - name: 菜名
            - price: 价格
            - soldCount: 销量
            - likes: 点赞数
            - positiveReview: 好评数
            支持按时间范围查询,请根据用户问题(如"哪些菜最受欢迎"/"本月菜品热度排行")回答。
            """
    )
    public String getDishPopularity(
            @McpToolParam(description = "查询开始时间,格式 yyyy-MM-dd,可不传") String startTime,
            @McpToolParam(description = "查询结束时间,格式 yyyy-MM-dd,可不传") String endTime
    ) {
        // GET 接口,直接拼 URL 调用平台;如传了时间参数则拼接到 query string
        String url = buildUrlWithTimeParams(platformApiCallServiceImpl.getBaseUrl() + DISH_POPULARITY_URL, startTime, endTime);
        Object raw = platformApiCallServiceImpl.doGetCall(url);
        // 整形:只保留 rank/name/price/soldCount/likes/positiveReview,并截取前5
        List<Map<String, Object>> shaped = shapeDishPopularity(raw);
        return JSON.toJSONString(shaped);
    }

    @MockData
    @McpTool(
            name = TOOL_NAME_PREFIX + "getDiningCount",
            description = TOOL_DESC_PREFIX + """
            查询就餐人数统计,返回结构如下:
            - category: 分类数组
            - values: 与 category 一一对应的就餐人数数组
            单日查询时 category 为 早餐/午餐/晚餐;跨多天查询时 category 每项为“日期 星期几”
            (如“2026-12-21 周一”),values 为当天就餐人数,不传餐次时为当天三餐合计,周末为 0。
            查询今天的三餐人数时,未到统计时间的餐次返回“待统计”。
            不会返回今天及未来日期:多天查询的结束日期最多到昨天。
            回答时必须逐条列出“日期 星期几: 就餐人数”,不要只把数字堆在一起。
            """
    )
    public String getDiningCount(
            @McpToolParam(description = "查询开始时间,格式 yyyy-MM-dd,可不传") String startTime,
            @McpToolParam(description = "查询结束时间,格式 yyyy-MM-dd,可不传") String endTime,
            @McpToolParam(description = "餐次:早餐/午餐/晚餐,可不传") String meal
    ) {
        // GET 接口,直接拼 URL 调用平台,如传了时间参数或餐次则拼接到 query string
        String url = buildUrlWithTimeAndMealParams(platformApiCallServiceImpl.getBaseUrl() + DINING_COUNT_URL, startTime, endTime, meal);
        Object result = platformApiCallServiceImpl.doGetCall(url);
        return JSON.toJSONString(result);
    }

    /**
     * 就餐人数目前没有按周汇总的平台接口，按查询参数生成动态 mock：
     * - 无时间参数：返回当天早/午/晚三餐人数；
     * - 单日查询：返回三餐人数（传了 meal 则只返回该餐）；
     * - 跨多天查询（如"本周"）：category 为日期，values 为每天人数
     *   （传了 meal 则是该餐人数，否则是当天三餐合计）。
     *
     * <p>数值由日期确定性地生成，同一天重复查询结果稳定，且单餐人数均不超过 600。</p>
     */
    @Override
    public String dynamicMockData(String key, Object[] args) {
        if (!"getDiningCount".equals(key)) {
            return null;
        }
        String startTime = argAt(args, 0);
        String endTime = argAt(args, 1);
        String meal = argAt(args, 2);
        return buildDiningCountMock(startTime, endTime, meal);
    }

    static String buildDiningCountMock(String startTime, String endTime, String meal) {
        return buildDiningCountMock(startTime, endTime, meal, LocalDate.now(), LocalTime.now());
    }

    static String buildDiningCountMock(String startTime, String endTime, String meal, LocalDate today) {
        return buildDiningCountMock(startTime, endTime, meal, today, LocalTime.now());
    }

    static String buildDiningCountMock(String startTime, String endTime, String meal,
                                       LocalDate today, LocalTime now) {
        LocalDate start = parseDate(startTime);
        LocalDate end = parseDate(endTime);
        if (start == null) {
            start = end;
        }
        if (end == null) {
            end = start;
        }
        String normalizedMeal = normalizeMeal(meal);
        if (start == null) {
            return buildDiningCountJson(today, normalizedMeal, today, now);
        }
        if (start.isAfter(end)) {
            LocalDate temp = start;
            start = end;
            end = temp;
        }
        // 多天查询不返回今天及未来：结束日期最多到昨天
        if (!start.equals(end) && !end.isBefore(today)) {
            end = today.minusDays(1);
        }
        if (start.isAfter(end)) {
            return toDiningCountJson(new ArrayList<>(), new ArrayList<>());
        }
        if (start.equals(end) && start.isAfter(today)) {
            return toDiningCountJson(new ArrayList<>(), new ArrayList<>());
        }
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        if (days > 31) {
            end = start.plusDays(30);
        }

        List<String> categories = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (start.equals(end)) {
            return buildDiningCountJson(start, normalizedMeal, today, now);
        }
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            categories.add(day + " " + weekdayLabel(day));
            values.add(normalizedMeal != null
                    ? mockMealCount(day, normalizedMeal)
                    : mockDailyTotal(day));
        }
        return toDiningCountJson(categories, values);
    }

    private static final String[] MEALS = {"早餐", "午餐", "晚餐"};
    private static final String[] WEEKDAYS = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};

    private static String weekdayLabel(LocalDate day) {
        return WEEKDAYS[day.getDayOfWeek().getValue() - 1];
    }

    private static String buildDiningCountJson(LocalDate day, String meal,
                                               LocalDate today, LocalTime now) {
        List<String> categories = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        boolean weekend = day.getDayOfWeek().getValue() >= 6;
        if (meal != null) {
            categories.add(meal);
            values.add(mockSingleMealValue(day, meal, today, now, weekend));
        } else {
            for (String item : MEALS) {
                categories.add(item);
                values.add(mockSingleMealValue(day, item, today, now, weekend));
            }
        }
        return toDiningCountJson(categories, values);
    }

    private static Object mockSingleMealValue(LocalDate day, String meal,
                                              LocalDate today, LocalTime now, boolean weekend) {
        if (weekend) {
            return 0;
        }
        if (day.equals(today)) {
            return switch (meal) {
                case "早餐" -> now.isBefore(MOCK_BREAKFAST_READY) ? MOCK_PENDING : MOCK_BREAKFAST_COUNT;
                case "午餐" -> now.isBefore(MOCK_LUNCH_READY) ? MOCK_PENDING : MOCK_LUNCH_COUNT;
                default -> now.isBefore(MOCK_DINNER_READY) ? MOCK_PENDING : MOCK_DINNER_COUNT;
            };
        }
        return mockMealCount(day, meal);
    }

    private static String toDiningCountJson(List<String> categories, List<Object> values) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("category", categories);
        result.put("values", values);
        return JSON.toJSONString(result);
    }

    /**
     * 按日期生成稳定的三餐人数：周末食堂不开放，三餐均为 0；
     * 工作日每餐在合理区间内浮动且不超过 600，避免所有日期出现同尾数的机械感。
     */
    private static int[] mockMealCounts(LocalDate day) {
        if (day.getDayOfWeek().getValue() >= 6) {
            return new int[]{0, 0, 0};
        }
        Random random = new Random(day.toEpochDay() * 1000003L + 17);
        int breakfast = 360 + random.nextInt(71);
        int lunch = 500 + random.nextInt(91);
        int dinner = 420 + random.nextInt(101);
        return new int[]{breakfast, lunch, dinner};
    }

    private static int mockMealCount(LocalDate day, String meal) {
        int[] counts = mockMealCounts(day);
        return switch (meal) {
            case "早餐" -> counts[0];
            case "午餐" -> counts[1];
            default -> counts[2];
        };
    }

    private static int mockDailyTotal(LocalDate day) {
        int[] counts = mockMealCounts(day);
        return counts[0] + counts[1] + counts[2];
    }

    private static String normalizeMeal(String meal) {
        if (meal == null || meal.isBlank()) {
            return null;
        }
        String value = meal.trim();
        if (value.contains("早")) {
            return "早餐";
        }
        if (value.contains("午") || value.contains("中")) {
            return "午餐";
        }
        if (value.contains("晚")) {
            return "晚餐";
        }
        return null;
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.trim();
        if (text.length() > 10) {
            text = text.substring(0, 10);
        }
        try {
            return LocalDate.parse(text);
        } catch (Exception e) {
            return null;
        }
    }

    private static String argAt(Object[] args, int index) {
        if (args == null || index >= args.length || args[index] == null) {
            return null;
        }
        return args[index].toString();
    }

    /**
     * 把平台返回的整周菜谱压成紧凑结构再缓存/返回：
     *   data: [ { day, breakfast: [{dishName, price}], lunch: [...], dinner: [...] }, ... ]
     */
    private static List<Map<String, Object>> shapeWeeklyRecipe(Object raw) {
        List<Map<String, Object>> shaped = new ArrayList<>();
        if (!(raw instanceof List)) {
            return shaped;
        }
        for (Object dayObj : (List<?>) raw) {
            if (!(dayObj instanceof Map)) {
                continue;
            }
            Map<?, ?> dayMap = (Map<?, ?>) dayObj;
            Map<String, Object> shapedDay = new LinkedHashMap<>();
            shapedDay.put("day", dayMap.get("day"));
            shapedDay.put("breakfast", shapeMeal(dayMap.get("breakfast")));
            shapedDay.put("lunch", shapeMeal(dayMap.get("lunch")));
            shapedDay.put("dinner", shapeMeal(dayMap.get("dinner")));
            shaped.add(shapedDay);
        }
        return shaped;
    }

    /**
     * 一餐的菜品数组 -> 只保留 {dishName, price}
     */
    private static List<Map<String, Object>> shapeMeal(Object meal) {
        List<Map<String, Object>> shaped = new ArrayList<>();
        if (!(meal instanceof List)) {
            return shaped;
        }
        for (Object dishObj : (List<?>) meal) {
            if (!(dishObj instanceof Map)) {
                continue;
            }
            Map<?, ?> dishMap = (Map<?, ?>) dishObj;
            Map<String, Object> shapedDish = new LinkedHashMap<>();
            shapedDish.put("dishName", dishMap.get("dishName"));
            shapedDish.put("price", dishMap.get("price"));
            shaped.add(shapedDish);
        }
        return shaped;
    }

    /**
     * 把平台返回的菜品热度数据压成紧凑结构并只保留前5:
     *   data: [ { rank, name, price, soldCount, likes, positiveReview }, ... ] (最多5条)
     */
    private static List<Map<String, Object>> shapeDishPopularity(Object raw) {
        List<Map<String, Object>> shaped = new ArrayList<>();
        if (!(raw instanceof List)) {
            return shaped;
        }
        List<?> list = (List<?>) raw;
        int size = Math.min(list.size(), 5); // 只取热度前5
        for (int i = 0; i < size; i++) {
            Object dishObj = list.get(i);
            if (!(dishObj instanceof Map)) {
                continue;
            }
            Map<?, ?> dishMap = (Map<?, ?>) dishObj;
            Map<String, Object> shapedDish = new LinkedHashMap<>();
            // rank 优先取平台返回的排名，没有则用顺序下标(从1开始)
            Object rank = getValue(dishMap, "rank", "ranking", "sort");
            shapedDish.put("rank", rank == null ? i + 1 : toInt(rank));
            shapedDish.put("name", getStr(getValue(dishMap, "name", "dishName"), ""));
            shapedDish.put("price", toNum(getValue(dishMap, "price")));
            shapedDish.put("soldCount", toInt(getValue(dishMap, "soldCount", "saleCount", "salesCount")));
            shapedDish.put("likes", toInt(getValue(dishMap, "likes", "likeCount", "likeNum")));
            shapedDish.put("positiveReview", toInt(getValue(dishMap, "positiveReview", "positiveRate", "goodReview", "praiseCount")));
            shaped.add(shapedDish);
        }
        return shaped;
    }

    /**
     * 按候选 key 依次取值,返回第一个非空 key 的值;全部为空则返回 null
     */
    private static Object getValue(Map<?, ?> map, String... keys) {
        for (String key : keys) {
            Object v = map.get(key);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    /**
     * 转 int,为 null 或解析失败时返回 0
     */
    private static int toInt(Object v) {
        if (v == null) {
            return 0;
        }
        if (v instanceof Number) {
            return ((Number) v).intValue();
        }
        try {
            return Integer.parseInt(v.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 转数字(保留原值类型),为 null 或解析失败时返回 0
     */
    private static Number toNum(Object v) {
        if (v == null) {
            return 0;
        }
        if (v instanceof Number) {
            return (Number) v;
        }
        try {
            return Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 取字符串,为 null 时返回默认值
     */
    private static String getStr(Object v, String defaultVal) {
        return v == null ? defaultVal : v.toString();
    }

    /**
     * 给 GET URL 追加可选的时间参数(startTime/endTime)
     */
    private static String buildUrlWithTimeParams(String baseUrl, String startTime, String endTime) {
        StringBuilder sb = new StringBuilder(baseUrl);
        boolean first = !baseUrl.contains("?");
        if (startTime != null && !startTime.isEmpty()) {
            sb.append(first ? "?" : "&");
            sb.append("startTime=").append(encode(startTime));
            first = false;
        }
        if (endTime != null && !endTime.isEmpty()) {
            sb.append(first ? "?" : "&");
            sb.append("endTime=").append(encode(endTime));
        }
        return sb.toString();
    }

    /**
     * 给 GET URL 追加可选的时间参数(startTime/endTime)和餐次参数(meal)
     */
    private static String buildUrlWithTimeAndMealParams(String baseUrl, String startTime, String endTime, String meal) {
        StringBuilder sb = new StringBuilder(baseUrl);
        boolean first = !baseUrl.contains("?");
        if (startTime != null && !startTime.isEmpty()) {
            sb.append(first ? "?" : "&");
            sb.append("startTime=").append(encode(startTime));
            first = false;
        }
        if (endTime != null && !endTime.isEmpty()) {
            sb.append(first ? "?" : "&");
            sb.append("endTime=").append(encode(endTime));
            first = false;
        }
        if (meal != null && !meal.isEmpty()) {
            sb.append(first ? "?" : "&");
            sb.append("meal=").append(encode(meal));
        }
        return sb.toString();
    }

    /**
     * URL 参数编码,避免中文或特殊字符破坏 query string
     */
    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }
}
