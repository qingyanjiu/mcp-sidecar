# 人员轨迹 MCP 接口说明

> 工具名：`scene_show_person_track`
> 代码位置：`Service/mcp/scene/SceneMcp#showPersonTrack`、`scene/PersonTrackMock`、`scene/SceneActions#SHOW_PERSON_TRACK`
> 前端执行器：`tf_park_ue/src/utils/uePlayer/sceneExecutor.ts` 的 `scene_show_person_track`
> 更新日期：2026-12-08

---

## 1. MCP 工具定义

| 项 | 值 |
|---|---|
| 工具名 | `scene_show_person_track` |
| 用途 | 按人员姓名查询该人在**所有楼层**的抓拍轨迹，并下发给场景页；前端自己分组、逐层切楼、绘制路径 |
| 入参 | `name`（string，必填）：要查询轨迹的人员姓名 |
| 返回 | 给 LLM 的文本摘要；完整轨迹数据在动作帧 `params` 里下发给场景页 |
| 数据来源 | 当前为 mock：`张三`、`李四` 两人；其他姓名随机返回一条示例轨迹，`personName` 用查询名 |

### 1.1 工具描述（LLM 可见）

```text
查询指定人员的轨迹：返回该人在所有楼层的抓拍点位，并下发到场景页；
场景页会自己按楼层依次切换并绘制行走路径。
用户说"看张三的人员轨迹""画一下张三的轨迹""张三去哪了"时用它。
当前为示例数据：姓名是张三/李四时返回对应轨迹，其他姓名随机返回一条示例轨迹。
```

### 1.2 入参 Schema

```json
{
  "type": "object",
  "properties": {
    "name": {
      "type": "string",
      "description": "要查询轨迹的人员姓名，如 张三"
    }
  },
  "required": ["name"]
}
```

### 1.3 MCP 调用示例

```json
{
  "jsonrpc": "2.0",
  "id": 3,
  "method": "tools/call",
  "params": {
    "name": "scene_show_person_track",
    "arguments": { "name": "张三" }
  }
}
```

### 1.4 给 LLM 的返回示例

成功：

```text
已下发 张三 的人员轨迹：共 6 个抓拍点位，经过 F3 → F2，场景页将按楼层依次切换并绘制路径。
注意：这只代表动作帧已送到场景页面，UE 不回执，不代表场景已经改变。回复用户时不要说"已完成"，只能说"已下发"。
```

查无此人（随机返回一条示例轨迹，姓名用查询名）：

```text
已下发 王五 的人员轨迹：共 6 个抓拍点位，经过 F3 → F2，场景页将按楼层依次切换并绘制路径。
注意：这只代表动作帧已送到场景页面，UE 不回执，不代表场景已经改变。回复用户时不要说"已完成"，只能说"已下发"。
```

---

## 2. 下发到场景页的动作帧

MCP 服务端按姓名取到轨迹后，通过 WebSocket 向场景页推送：

```json
{
  "event": "action",
  "data": {
    "actionId": "a-xxxx",
    "sessionId": "<X-Session-Id>",
    "name": "scene_show_person_track",
    "params": {
      "personName": "张三",
      "track": [
        {
          "deviceId": "jk_zl_3f_0002",
          "time": "09:00:00",
          "name": "电梯口",
          "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd",
          "spaceName": "F3"
        },
        {
          "deviceId": "jk_zl_2f_0007",
          "time": "09:05:00",
          "name": "二楼东楼梯口",
          "spaceId": "8f73b88c1cc104266e5af73a04c9fcc5",
          "spaceName": "F2"
        }
      ]
    }
  }
}
```

> `track` 的点位格式与前端 mock 接口 `/track/getTrackInfo` 的 item 完全一致，不额外带 `floor` 字段。
>
> 姓名不是 `张三`、`李四` 时，服务端从上面两条轨迹中随机取一条，并把 `personName` 替换成查询的姓名。

### 2.1 字段语义

| 字段 | 说明 |
|---|---|
| `personName` | 被查询人姓名，仅用于展示 / 日志 |
| `track` | 该人完整轨迹点位，按抓拍时间顺序排列，可跨楼层 |
| `track[].deviceId` | 抓拍设备编号，前端当作 UE actor 的 `tag`，用于 `GetActorInfoByTags` 查坐标 |
| `track[].time` | 抓拍时间，`HH:mm:ss` |
| `track[].name` | 抓拍点位名称，用于展示 |
| `track[].spaceId` | 楼层空间 id，作为 `/pathFinder/findPath` 的 `spaceId` |
| `track[].spaceName` | 楼层名，如 `F3` / `B1F`，前端换算楼层号 |

---

## 3. 前端执行约定

前端收到 `event: "action"` 且 `name === "scene_show_person_track"` 后：

1. 按 `spaceId` 对 `track` 分组，**保持轨迹顺序**（同层连续点位归一组）。
2. 依次遍历每个楼层分组：
   - 用 `spaceName` 换算楼层号：`F3 → 3`，`B1F → -1`。
   - `showFloor(floor, "科研办公楼", false)` 切到该层。
   - 该组点位的 `deviceId` 作为 tags，调 UE `GetActorInfoByTags` 取 `{x, y}`。
   - 调 `POST /pathFinder/findPath`，参数：
     ```json
     {
       "engineType": "UE",
       "spaceId": "<该组第一个点位的 spaceId>",
       "coordList": [{ "x": 0, "y": 0 }]
     }
     ```
   - 拿到折线坐标后调 UE `ShowPath`：
     ```json
     {
       "points": [{ "x": 0, "y": 0, "z": 1420 }],
       "color": "#FFAA00",
       "width": 0.75,
       "light": 0.8,
       "opacity": 0.3
     }
     ```
   - `z` 用楼层高度映射（与 `useTrack.ts` 的 `zMap` 一致）：
     `B1F=-233, F1=330, F2=925, F3=1420, F4=1965, F5=2395, F6=2820, F7=3260, F8=3670, F9=4133, F10=4571`。
3. 楼层之间可停留 1~2 秒，形成逐层回放；最后一层保持显示。
4. 重画前清掉上一次的 `ShowPath` 对象（`DestroyById`）；`scene_reset_all` 时也一并清理。
5. 回报 `action_result`：
   - 成功：`state: "dispatched"`
   - 点位查不到坐标：`error: "TRACK_POINTS_NOT_FOUND"`
   - 寻路失败：`error: "FIND_PATH_FAILED"`
   - 缺 `track`：`error: "BAD_PARAM:track"`

> UE 不回执 `ShowPath` 是否真正渲染；`dispatched` 只代表动作帧已送到页面。

---

## 4. Mock 数据

### 4.1 张三（F3 → F2）

```json
[
  { "deviceId": "jk_zl_3f_0002", "time": "09:00:00", "name": "电梯口",       "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" },
  { "deviceId": "jk_zl_3f_0008", "time": "09:01:00", "name": "走廊",         "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" },
  { "deviceId": "jk_zl_3f_0006", "time": "09:02:00", "name": "办公室1门口",  "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" },
  { "deviceId": "jk_zl_3f_0016", "time": "09:03:00", "name": "办公室2门口",  "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" },
  { "deviceId": "jk_zl_2f_0007", "time": "09:05:00", "name": "二楼东楼梯口", "spaceId": "8f73b88c1cc104266e5af73a04c9fcc5", "spaceName": "F2" },
  { "deviceId": "jk_zl_2f_0004", "time": "09:07:00", "name": "二楼西楼梯口", "spaceId": "8f73b88c1cc104266e5af73a04c9fcc5", "spaceName": "F2" }
]
```

### 4.2 李四（F4 → F3）

```json
[
  { "deviceId": "jk_zl_3f_0014", "time": "09:00:00", "name": "办公室1",     "spaceId": "208642bd12b45116f4aded1053d7725e", "spaceName": "F4" },
  { "deviceId": "jk_zl_4f_0001", "time": "09:01:00", "name": "走廊东",      "spaceId": "208642bd12b45116f4aded1053d7725e", "spaceName": "F4" },
  { "deviceId": "jk_zl_4f_0006", "time": "09:02:00", "name": "4楼电梯口",   "spaceId": "208642bd12b45116f4aded1053d7725e", "spaceName": "F4" },
  { "deviceId": "jk_zl_3f_0013", "time": "09:03:00", "name": "3楼电梯口",   "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" },
  { "deviceId": "jk_zl_3f_0001", "time": "09:05:00", "name": "3楼办公室2",  "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" },
  { "deviceId": "jk_zl_3f_0004", "time": "09:07:00", "name": "3楼走廊西",   "spaceId": "e327b4df7fcb0cad738fb415a5bfd3cd", "spaceName": "F3" }
]
```

### 4.3 楼层空间 id 对照

| 楼层 | spaceId |
|---|---|
| B1F | `ad8f045dd18dcf9ff4271f52bddfbd35` |
| F1 | `0452fec9a53524ee01983a292ea34642` |
| F2 | `8f73b88c1cc104266e5af73a04c9fcc5` |
| F3 | `e327b4df7fcb0cad738fb415a5bfd3cd` |
| F4 | `208642bd12b45116f4aded1053d7725e` |
| F5 | `5e64e60f3744ad95656ad3fb1d9a3ae6` |
| F6 | `d3cbdfbf36f21bd11d739233889e4c93` |
| F7 | `98b249b2840d32f5ae517ce78a6cb4cf` |
