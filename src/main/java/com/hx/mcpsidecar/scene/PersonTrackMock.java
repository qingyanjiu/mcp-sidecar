package com.hx.mcpsidecar.scene;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 人员轨迹示例数据。
 *
 * <p>两条轨迹与 UE 前端 {@code mock/routes/visual.ts} 里 {@code /track/getTrackInfo}
 * 的示例同源：每条 6 个抓拍点位，都跨楼层。按人员姓名查询，返回该人的完整轨迹；
 * 正式接入后由平台侧查询替换本类（见 docs/本周MCP服务开发计划.md 里的 trace 模块）。</p>
 *
 * <p><b>返回格式就是 mock 的点位格式</b>：
 * {@code {deviceId, time, name, spaceId, spaceName}}。其中 {@code deviceId} 会被前端
 * 当作 UE actor 的 tag 用来查坐标，{@code spaceId} 是寻路服务
 * {@code /pathFinder/findPath} 的楼层空间 id，{@code spaceName} 用来换算楼层。
 * 前端自己按楼层分组、切楼并画路径。</p>
 */
@Component
public class PersonTrackMock {

    /** 一个抓拍点位。{@code spaceName} 形如 F3 / B1F，用于换算楼层。 */
    public record Point(String deviceId, String spaceId, String name, String time, String spaceName) {
    }

    /** 一条完整轨迹（含人员姓名）。 */
    public record Track(String personName, List<Point> points) {
    }

    private static final List<Track> TRACKS = List.of(
        new Track("张三", List.of(
            new Point("jk_zl_3f_0002", "e327b4df7fcb0cad738fb415a5bfd3cd", "电梯口", "09:00:00", "F3"),
            new Point("jk_zl_3f_0008", "e327b4df7fcb0cad738fb415a5bfd3cd", "走廊", "09:01:00", "F3"),
            new Point("jk_zl_3f_0006", "e327b4df7fcb0cad738fb415a5bfd3cd", "办公室1门口", "09:02:00", "F3"),
            new Point("jk_zl_3f_0016", "e327b4df7fcb0cad738fb415a5bfd3cd", "办公室2门口", "09:03:00", "F3"),
            new Point("jk_zl_2f_0007", "8f73b88c1cc104266e5af73a04c9fcc5", "二楼东楼梯口", "09:05:00", "F2"),
            new Point("jk_zl_2f_0004", "8f73b88c1cc104266e5af73a04c9fcc5", "二楼西楼梯口", "09:07:00", "F2")
        )),
        new Track("李四", List.of(
            new Point("jk_zl_3f_0014", "208642bd12b45116f4aded1053d7725e", "办公室1", "09:00:00", "F4"),
            new Point("jk_zl_4f_0001", "208642bd12b45116f4aded1053d7725e", "走廊东", "09:01:00", "F4"),
            new Point("jk_zl_4f_0006", "208642bd12b45116f4aded1053d7725e", "4楼电梯口", "09:02:00", "F4"),
            new Point("jk_zl_3f_0013", "e327b4df7fcb0cad738fb415a5bfd3cd", "3楼电梯口", "09:03:00", "F3"),
            new Point("jk_zl_3f_0001", "e327b4df7fcb0cad738fb415a5bfd3cd", "3楼办公室2", "09:05:00", "F3"),
            new Point("jk_zl_3f_0004", "e327b4df7fcb0cad738fb415a5bfd3cd", "3楼走廊西", "09:07:00", "F3")
        ))
    );

    /** 按姓名精确查询（忽略首尾空格）。 */
    public Optional<Track> find(String personName) {
        if (personName == null) {
            return Optional.empty();
        }
        String key = personName.trim();
        return TRACKS.stream()
            .filter(track -> track.personName().equals(key))
            .findFirst();
    }

    /** 当前 mock 里可查询的人员姓名，用于查不到时提示模型。 */
    public List<String> personNames() {
        return TRACKS.stream().map(Track::personName).toList();
    }

    /**
     * 姓名不在 mock 列表中时，随机挑一条轨迹。
     *
     * @param personName 要挂到结果上的姓名（即用户查询的名字）
     */
    public Track random(String personName) {
        Track picked = TRACKS.get(ThreadLocalRandom.current().nextInt(TRACKS.size()));
        return new Track(personName, picked.points());
    }

    /**
     * 转成 mock 接口的点位格式（与前端 {@code /track/getTrackInfo} 的 item 一致）。
     *
     * <p>不额外塞 {@code floor} 字段 —— 前端用 {@code spaceName} 自己换算楼层。</p>
     */
    public static List<Map<String, Object>> toMockList(Track track) {
        return track.points().stream()
            .map(point -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("deviceId", point.deviceId());
                item.put("time", point.time());
                item.put("name", point.name());
                item.put("spaceId", point.spaceId());
                item.put("spaceName", point.spaceName());
                return item;
            })
            .toList();
    }
}
