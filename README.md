# MCP Sidecar

基于 **Spring Boot 3.2.3** 与 **Spring AI 1.1.2** 构建的 MCP（Model Context Protocol）侧车服务，作为大模型应用的统一网关层，提供两类能力：

1. **MCP 服务器模块** —— 按业务模块暴露多个 MCP 端点，将外部系统（platform 平台）的能力封装为标准 MCP 工具，供任意 MCP 客户端（如 Agentic App）发现和调用。
2. **大模型聊天网关模块** —— 将客户端的 WebSocket 对话请求安全地转发到 Python AI Agent，在中间注入 **身份鉴权** 与 **并发限流** 等安全治理逻辑。

## 目录

- [技术栈](#技术栈)
- [功能特性](#功能特性)
- [快速开始](#快速开始)
- [API 说明](#api-说明)
- [架构设计](#架构设计)
- [配置说明](#配置说明)
- [开发指南](#开发指南)
- [监控与运维](#监控与运维)
- [部署说明](#部署说明)

## 技术栈

| 分类 | 技术 |
| --- | --- |
| 框架 | Spring Boot 3.2.3（Java 17） |
| AI 框架 | Spring AI 1.1.2（`spring-ai-starter-mcp-server-webmvc`） |
| MCP 协议 | Streamable HTTP 传输 |
| 通信 | WebSocket（`spring-boot-starter-websocket`）、HTTP |
| 数据库 | MySQL + MyBatis Plus / Druid（**默认不启用**，启动类已排除数据源自动装配） |
| 缓存 | Redis（**默认不启用**，`spring.redis.enabled: false`） |
| 消息队列 | Kafka（预留配置） |
| 文档 | springdoc-openapi（Swagger UI） |
| 监控 | Spring Actuator |
| 其他 | Lombok、fastjson、Guava |

## 功能特性

### 1. MCP 服务器模块（多端点）

服务**关闭**了 Spring AI 对单个 MCP server（`/mcp`）的自动装配与全局 `@McpTool` 扫描（`application.yml` 中 `spring.ai.mcp.server.enabled: false`），改为在 `config/mcp` 下按业务模块**手动装配多端点的 MCP server**。当前暴露两个端点：

| MCP 端点 | Server 名称 | 包含工具 |
| --- | --- | --- |
| `/mcp/platform` | `mcp-platform` | 路径规划类工具（来自 platform 平台） |
| `/mcp/utils` | `mcp-utils` | 时间类、天气类工具 |

#### 已实现工具

**platform 模块**（`service/mcp/platform`）

- `path_find_service:getPathFindGridList`
  - 查询路径规划配置列表
  - 返回值是二维数据，代表空间内墙体的矩阵：`1` 代表可以通过（道路），`0` 代表不能通过（墙）
  - 底层调用 platform 平台接口 `/visualPathFindGrid/listOnly`

**utils 模块**（`service/mcp/utils`）

- `time_service:getCurrentDate`
  - 获取当前日期和星期
- `time_service:getWeekOfDayOfSpecificDate`
  - 参数 `date`（`yyyy-MM-dd`），计算指定日期是星期几
- `weather_service:getWeather`
  - 参数 `city`、`date`（`YYYY-MM-DD`），查询城市当日天气（当前为模拟实现，返回固定值）

#### 调用外部系统

MCP 工具通过 `AbstractApiCallService` 抽象类统一调用外部 HTTP 接口：

- 内存缓存各平台的登录 token，临近过期自动重新登录（默认有效期 30 分钟）
- 封装通用的 GET / POST 调用（自动携带 `Authorization: Bearer <token>`）
- `IApiCallService` 接口定义统一的 `doGetCall` / `doPostCall` / `doGetCallWithTokenInHeader` 能力

### 2. 大模型聊天网关模块（WebSocket 代理）

将客户端与 Python AI Agent 之间的 WebSocket 消息做**安全代理转发**：

#### 核心流程
1. 客户端连接 WebSocket 网关（`/llm/chat` 或 `/llm/gen_doc`）
2. **握手拦截器**（`AuthHandshakeInterceptor`）从 query 参数提取 `userId`、`sessionId`，从请求头提取 `Authorization: Bearer <token>`
3. **身份鉴权**（`AuthServiceImpl`）—— 调用平台认证接口校验 token 与 userId 是否匹配，失败则返回 `UNAUTHORIZED` 并关闭连接
4. **并发限流**（`LLMChatLimiter`）—— 基于 Java `Semaphore` 的信号量限流，超过 `llm.limitSize` 上限时返回 `TOO_MANY_REQUESTS`
5. **后端转发**（`ProxyWebSocketHandler` + `BackendHandler`）—— 按请求路径前缀选择对应的 Python 后端地址，使用 `StandardWebSocketClient` 建立与后端的连接，随后**双向原样转发**消息
6. **连接清理** —— 客户端断开时关闭后端连接并**自动释放**信号量许可

#### 安全与限流特性
- **Token 校验**：Bearer Token 认证，未登录 / token 无效的用户在握手后立即被拦截
- **用户隔离**：基于 `userId` 记录当前连接用户，`completeChat` 时校验该用户是否在连接列表中，防止信号量被随意释放
- **并发上限**：`llm.limitSize` 可配置，信号量获取有 3 秒超时
- **异常处理**：鉴权失败、限流、后端连接异常均有明确的错误码返回

## 快速开始

### 环境要求

- JDK 17+
- Maven 3.6+

> MySQL、Redis、Kafka 均为可选/预留，当前核心链路不依赖数据库。

### 配置文件

启动时默认激活 `local` profile（`application.yml` 中 `spring.profiles.active: local`），主配置 + `application-local.yml` 合并生效；服务器部署使用 `server` profile（`application-server.yml`）。

### 启动方式

```bash
# 方式一：Maven 启动
mvn spring-boot:run

# 方式二：先打包再运行
mvn clean package -DskipTests
java -jar target/mcp-sidecar.jar
```

启动后：

- 主服务端口：`2222`
- Actuator 监控端口：`9970`
- Swagger UI：`http://localhost:2222/swagger-ui.html`

## API 说明

### MCP 服务端点（Streamable HTTP）

供 MCP 客户端连接，例如 Spring AI 客户端配置：

```yaml
spring:
  ai:
    mcp:
      client:
        connections:
          platform:
            url: http://localhost:2222/mcp/platform
            type: sync
          utils:
            url: http://localhost:2222/mcp/utils
            type: sync
```

### 大模型聊天 WebSocket 端点

| 端点 | 说明 | 后端转发地址 |
| --- | --- | --- |
| `/llm/chat` | 智能体聊天 | `llm.wsPath.chat`（默认 `ws://127.0.0.1:8001/chat/%s/%s`） |
| `/llm/gen_doc` | 文档生成 | `llm.wsPath.gen_doc`（默认 `ws://127.0.0.1:8001/gen_doc/%s/%s`） |

连接参数：

- **Query 参数**：`userId`（用户 ID）、`sessionId`（会话 ID）
- **请求头**：`Authorization: Bearer <token>`

> `%s` 占位符依次替换为 `userId`、`sessionId`。

#### 错误码约定

| 场景 | 返回消息 |
| --- | --- |
| 缺少 token 或 userId | `{"error":"UNAUTHORIZED","message":"未检测到token或者userId信息!"}` |
| token 校验失败 | `{"error":"UNAUTHORIZED","message":"用户未登录!"}` |
| 并发超出限制 | `{"error":"TOO_MANY_REQUESTS","message":"当前用户数太多，请稍后再试!"}` |

### 健康检查

```bash
# 健康检查（Actuator，端口 9970）
curl http://localhost:9970/actuator/health

# Swagger API 文档
http://localhost:2222/swagger-ui.html
```

## 架构设计

### 系统架构

```
┌──────────────────────────────────────────────────────────────┐
│                           客户端层                             │
│       MCP 客户端（Agentic App / 其他 LLM 应用）   /   浏览器前端  │
└──────────────────────────────────────────────────────────────┘
                          │                     │
             MCP 协议(HTTP)│                     │ WebSocket
                          ▼                     ▼
┌──────────────────────────────────────────────────────────────┐
│                        MCP Sidecar 网关层                     │
│                                                              │
│  ┌───────────────────────────┐  ┌──────────────────────────┐ │
│  │     MCP 服务器模块          │  │  大模型聊天网关模块       │ │
│  │                           │  │                          │ │
│  │  /mcp/platform            │  │  /llm/chat  /llm/gen_doc │ │
│  │  /mcp/utils               │  │  │                      │ │
│  │  工具注册/路由             │  │  ├─ 握手拦截器(鉴权)      │ │
│  │  AbstractApiCallService   │  │  ├─ 信号量限流           │ │
│  │  (token 缓存 + 登录)       │  │  └─ WS 双向转发          │ │
│  └───────────────────────────┘  └──────────────────────────┘ │
└──────────────────────────────────────────────────────────────┘
                          │                     │
                HTTP + Bearer Token              │ WebSocket
                          ▼                     ▼
┌──────────────────────────────────────────────────────────────┐
│                        后端服务层                              │
│   ┌────────────────────────┐      ┌────────────────────────┐ │
│   │  platform 平台服务       │      │  Python AI Agent       │ │
│   │  (路径规划/认证接口)     │      │  (聊天/文档生成)        │ │
│   └────────────────────────┘      └────────────────────────┘ │
└──────────────────────────────────────────────────────────────┘
```

### WebSocket 转发流程

1. 客户端连接 `/llm/chat` 或 `/llm/gen_doc`，携带 `userId`、`sessionId` 参数与 `Authorization` 请求头
2. `AuthHandshakeInterceptor` 提取并放入会话属性
3. `ProxyWebSocketHandler.afterConnectionEstablished` 依次执行：
   - 校验 token（`AuthServiceImpl` → platform 认证接口）
   - 限流检查（`LLMChatLimiter.tryToChat`）
   - 按路径前缀选择后端地址，`StandardWebSocketClient` 连接 Python 后端
4. 客户端消息 → `handleMessage` 原样转发给后端；后端消息 → `BackendHandler.handleMessage` 转发回客户端
5. 任意一端断开，级联关闭对端并释放信号量许可

### MCP 工具调用流程

1. MCP 客户端向 `/mcp/platform` 或 `/mcp/utils` 发起工具调用
2. Spring AI MCP server 按工具名路由到对应工具类（`@McpTool` 方法）
3. 工具类通过 `IApiCallService` 调用外部平台接口（自动附带缓存的登录 token）
4. 返回结果序列化为 JSON 回传给 MCP 客户端

## 配置说明

### 大模型网关配置（`application.yml`）

```yaml
# mcp 服务器配置：各外部平台的连接信息
mcp:
  servers:
    platform:
      baseUrl: http://localhost:9300/platform   # platform 平台服务地址

# 大模型对话流量限制
llm:
  limitSize: 10                                  # 最大并发对话用户数（Semaphore 许可数）
  wsPath:                                        # Python AI Agent 的 WebSocket 地址
    chat: ws://127.0.0.1:8001/chat/%s/%s         # 智能体聊天
    gen_doc: ws://127.0.0.1:8001/gen_doc/%s/%s   # 文档生成
  auth:                                          # 认证检查接口（platform 后端）
    url: http://localhost:9300/platform/llmChat/auth?token=%s&userId=%s
```

### MCP 自动装配开关

```yaml
spring:
  ai:
    mcp:
      server:
        enabled: false          # 关闭自动装配的单个 MCP server（原 /mcp）
        annotation-scanner:
          enabled: false        # 关闭全局 @McpTool 扫描，工具由各模块配置类手动装配
```

### Profile 说明

| Profile | 配置文件 | 用途 |
| --- | --- | --- |
| `local`（默认） | `application.yml` + `application-local.yml` | 本机开发，端口 `2222`，可配置 Redis / Druid 数据源（默认不启用） |
| `server` | `application-server.yml` | 服务器部署，Docker 镜像默认激活 |

## 开发指南

### 新增一个 MCP 业务模块

以新增一个 `xxx` 模块为例：

1. 新建工具类包 `service/mcp/xxx`，模仿 `TimeMcp` / `WeatherMcp` 创建工具类，用 `@McpTool` 注解定义工具，`@McpToolParam` 定义参数：
   ```java
   @Service
   public class XxxMcp {
       @McpTool(name = "xxx_service:xxxTool", description = "xxx工具说明")
       public String xxxTool(@McpToolParam(description = "参数说明") String param) {
           return "result";
       }
   }
   ```
2. 新建配置类 `config/mcp/XxxMcpServerConfig`，模仿 `UtilsMcpServerConfig`：
   - 复制 `WebMvcStreamableServerTransportProvider`，修改 `mcpEndpoint`（如 `/mcp/xxx`）
   - 复制 `McpSyncServer` Bean，修改 `serverInfo` 名称，并在 `.tools(...)` 中加入新工具对象
3. 若工具需要调用外部平台，创建对应的 API 调用类：继承 `AbstractApiCallService`、实现 `IApiCallService`，实现 `login()`（获取平台 token）、`doGetCall` / `doPostCall` 等方法
4. 在配置文件中新增该平台的连接配置：
   ```yaml
   mcp:
     servers:
       xxx:
         baseUrl: http://xxx/platform
   ```
5. 无需改动自动装配，新端点随配置类自动生效

### 新增一个聊天后端路径

在 `llm.wsPath` 中新增一条，并在 `ProxyWebSocketHandler.afterConnectionEstablished` 中按路径前缀增加分支即可。

### 自定义鉴权逻辑

- 实现 `IAuthService` 接口，重写 `validateToken` 方法；或调整 `llm.auth.url` 指向新的认证接口。

## 监控与运维

### 健康检查与指标

- **健康检查**：`http://localhost:9970/actuator/health`
- **Actuator 端点**：全部开放（`management.endpoints.web.exposure.include: '*'`）
- **Swagger UI**：`http://localhost:2222/swagger-ui.html`

### 日志

- 日志文件：`logs/mcp-sidecar/info.log`（本地）与 `logs/mcp-sidecar/error.log`
- 按 profile 加载 `logback-spring-local.xml` / `logback-spring-server.xml`

## 部署说明

### Docker 部署

```bash
# 构建镜像（先 mvn clean package -DskipTests 产出 target/mcp-sidecar.jar）
docker build -t mcp-sidecar .

# 运行容器（镜像内激活 server profile）
docker run -p 2222:2222 -p 9970:9970 mcp-sidecar
```

### Docker Compose 部署

`docker-compose.yml` 编排了 `mcp-sidecar`（默认镜像 `qingyanjiu/mcp-sidecar`）与 `agentic-app`（默认镜像 `qingyanjiu/langchain:1.0.3`，Python AI Agent）：

```bash
docker-compose up -d
```

## 相关文档

- [AI 智能体架构文档](ai智能体架构.md)：Agentic App 与 MCP Sidecar 的整体协同架构说明
