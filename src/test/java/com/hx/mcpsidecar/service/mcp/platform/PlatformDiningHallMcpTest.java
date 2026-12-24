package com.hx.mcpsidecar.service.mcp.platform;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("食堂就餐人数动态 mock")
class PlatformDiningHallMcpTest {

    private static final LocalDate TODAY_AFTER_WEEK = LocalDate.of(2026, 12, 28);

    @Test
    @DisplayName("历史日期单日查询返回早中晚三餐人数，每餐不超过 600")
    void singleDayReturnsThreeMeals() {
        JSONObject result = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-17", "2026-12-17", null, TODAY_AFTER_WEEK, LocalTime.NOON));

        assertEquals(3, result.getJSONArray("category").size());
        assertEquals("早餐", result.getJSONArray("category").getString(0));
        assertEquals("午餐", result.getJSONArray("category").getString(1));
        assertEquals("晚餐", result.getJSONArray("category").getString(2));
        for (Object value : result.getJSONArray("values")) {
            int count = (Integer) value;
            assertTrue(count > 0 && count <= 600, "每餐人数应在 1~600，实际 " + count);
        }
    }

    @Test
    @DisplayName("今天的三餐人数按当前时间决定已统计/待统计")
    void todayCountsDependOnTime() {
        LocalDate today = LocalDate.of(2026, 12, 23);

        JSONObject beforeBreakfast = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                null, null, null, today, LocalTime.of(5, 59)));
        assertEquals("待统计", beforeBreakfast.getJSONArray("values").getString(0));
        assertEquals("待统计", beforeBreakfast.getJSONArray("values").getString(1));
        assertEquals("待统计", beforeBreakfast.getJSONArray("values").getString(2));

        JSONObject afterBreakfast = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                null, null, null, today, LocalTime.of(6, 0)));
        assertEquals(386, afterBreakfast.getJSONArray("values").getIntValue(0));
        assertEquals("待统计", afterBreakfast.getJSONArray("values").getString(1));
        assertEquals("待统计", afterBreakfast.getJSONArray("values").getString(2));

        JSONObject afterLunch = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                null, null, null, today, LocalTime.of(13, 0)));
        assertEquals(386, afterLunch.getJSONArray("values").getIntValue(0));
        assertEquals(568, afterLunch.getJSONArray("values").getIntValue(1));
        assertEquals("待统计", afterLunch.getJSONArray("values").getString(2));

        JSONObject afterDinner = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                null, null, null, today, LocalTime.of(18, 0)));
        assertEquals(386, afterDinner.getJSONArray("values").getIntValue(0));
        assertEquals(568, afterDinner.getJSONArray("values").getIntValue(1));
        assertEquals(492, afterDinner.getJSONArray("values").getIntValue(2));
    }

    @Test
    @DisplayName("周末查询三餐人数均为 0")
    void weekendCountsAreZero() {
        JSONObject result = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                null, null, null, LocalDate.of(2026, 12, 26), LocalTime.of(19, 0)));

        assertEquals(0, result.getJSONArray("values").getIntValue(0));
        assertEquals(0, result.getJSONArray("values").getIntValue(1));
        assertEquals(0, result.getJSONArray("values").getIntValue(2));
    }

    @Test
    @DisplayName("跨多天查询返回“日期 星期几”，周末人数为 0")
    void weekRangeReturnsDailyData() {
        JSONObject result = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-21", "2026-12-27", null, TODAY_AFTER_WEEK));

        assertEquals(7, result.getJSONArray("category").size());
        assertEquals("2026-12-21 周一", result.getJSONArray("category").getString(0));
        assertEquals("2026-12-27 周日", result.getJSONArray("category").getString(6));
        assertEquals(7, result.getJSONArray("values").size());

        int monday = result.getJSONArray("values").getIntValue(0);
        int saturday = result.getJSONArray("values").getIntValue(5);
        int sunday = result.getJSONArray("values").getIntValue(6);
        assertTrue(monday >= 1250 && monday <= 1800, "工作日三餐合计应合理，实际 " + monday);
        assertEquals(0, saturday, "周六就餐人数应为 0");
        assertEquals(0, sunday, "周日就餐人数应为 0");
    }

    @Test
    @DisplayName("查询范围包含今天或未来时，结束日期截止到昨天")
    void currentWeekStopsAtYesterday() {
        JSONObject result = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-21", "2026-12-27", null, LocalDate.of(2026, 12, 23)));

        assertEquals(2, result.getJSONArray("category").size());
        assertEquals("2026-12-21 周一", result.getJSONArray("category").getString(0));
        assertEquals("2026-12-22 周二", result.getJSONArray("category").getString(1));
        assertEquals(2, result.getJSONArray("values").size());

        // 结束日期正好是今天，同样不含今天
        JSONObject endToday = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-21", "2026-12-23", null, LocalDate.of(2026, 12, 23)));
        assertEquals(2, endToday.getJSONArray("category").size());
        assertEquals("2026-12-22 周二", endToday.getJSONArray("category").getString(1));
    }

    @Test
    @DisplayName("指定餐次时只返回该餐人数，周末同样为 0")
    void mealFilterWorks() {
        JSONObject result = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-21", "2026-12-27", "午餐", TODAY_AFTER_WEEK));

        assertEquals(7, result.getJSONArray("category").size());
        for (int i = 0; i < result.getJSONArray("values").size(); i++) {
            int count = result.getJSONArray("values").getIntValue(i);
            if (i >= 5) {
                assertEquals(0, count, "周末午餐人数应为 0");
            } else {
                assertTrue(count >= 500 && count <= 600, "工作日午餐人数应在 500~600，实际 " + count);
            }
        }

        JSONObject singleDay = JSON.parseObject(PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-17", null, "早饭", TODAY_AFTER_WEEK, LocalTime.NOON));
        assertEquals(1, singleDay.getJSONArray("category").size());
        assertEquals("早餐", singleDay.getJSONArray("category").getString(0));
    }

    @Test
    @DisplayName("同一天重复查询结果稳定")
    void valuesAreDeterministic() {
        String first = PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-21", "2026-12-27", null, TODAY_AFTER_WEEK);
        String second = PlatformDiningHallMcp.buildDiningCountMock(
                "2026-12-21T00:00:00", "2026-12-27", null, TODAY_AFTER_WEEK);

        assertEquals(first, second);
    }
}
