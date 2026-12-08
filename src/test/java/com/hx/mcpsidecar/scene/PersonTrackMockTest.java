package com.hx.mcpsidecar.scene;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("人员轨迹示例数据")
class PersonTrackMockTest {

    private final PersonTrackMock mock = new PersonTrackMock();

    @Test
    @DisplayName("按姓名查询：张三返回 F3 → F2 的完整轨迹")
    void find_returnsWholeTrack() {
        PersonTrackMock.Track track = mock.find("张三").orElseThrow();

        assertEquals("张三", track.personName());
        assertEquals(6, track.points().size());
        assertEquals(List.of("F3", "F3", "F3", "F3", "F2", "F2"),
            track.points().stream().map(PersonTrackMock.Point::spaceName).toList());
    }

    @Test
    @DisplayName("按姓名查询：李四返回 F4 → F3 的完整轨迹")
    void find_returnsSecondPersonTrack() {
        PersonTrackMock.Track track = mock.find("  李四  ").orElseThrow();

        assertEquals("李四", track.personName());
        assertEquals(6, track.points().size());
        assertEquals(List.of("F4", "F4", "F4", "F3", "F3", "F3"),
            track.points().stream().map(PersonTrackMock.Point::spaceName).toList());
    }

    @Test
    @DisplayName("查不到的人返回空，并列出可查询姓名")
    void findUnknown_returnsEmpty() {
        assertTrue(mock.find("王五").isEmpty());
        assertTrue(mock.find(null).isEmpty());
        assertEquals(List.of("张三", "李四"), mock.personNames());
    }

    @Test
    @DisplayName("未匹配姓名：随机返回一条轨迹，姓名替换为查询名")
    void random_returnsMockTrackWithQueriedName() {
        PersonTrackMock.Track track = mock.random("王五");

        assertEquals("王五", track.personName());
        assertEquals(6, track.points().size());
        assertTrue(List.of("F3", "F4").contains(track.points().get(0).spaceName()));
    }

    @Test
    @DisplayName("下发格式与 mock 的 /track/getTrackInfo item 一致")
    void toMockList_usesMockShape() {
        PersonTrackMock.Track track = mock.find("张三").orElseThrow();
        List<Map<String, Object>> points = PersonTrackMock.toMockList(track);

        assertEquals(6, points.size());
        Map<String, Object> first = points.get(0);
        assertEquals(List.of("deviceId", "time", "name", "spaceId", "spaceName"),
            List.copyOf(first.keySet()));
        assertEquals("jk_zl_3f_0002", first.get("deviceId"));
        assertEquals("电梯口", first.get("name"));
        assertEquals("F3", first.get("spaceName"));
        assertFalse(first.containsKey("floor"));
    }
}
