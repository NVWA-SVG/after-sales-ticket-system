# 带人工审批兜底的小红书虚拟课件智能售后 / 工单系统

与前期 `Test/`（小红书虚拟课件自动化生产与交付工作台）构成同一段实习经历的**前后期业务闭环**：
- **前期（`Test/`）**：Python 3.12 + LangGraph + SQLite，完成小红书课件调研、缺口分析、策划、人工审校断点、PPT 解析、4 份 DOCX、10 篇小红书文案与 35 组教室视觉场景打包交付。
- **后期（本项目）**：Java 21 + Spring Boot 3.3.5 + Spring AI 1.0.0 + MyBatis-Plus 3.5.9，承接虚拟课件售后（查网盘提取码、买错年级换版、下载超限重发、部分/全额退款、补券），通过 Spring AOP 高危切面拦截、数据库快照挂起恢复（HITL）与唯一幂等流水确保零越权资金泄露，并集成**八层上下文分层 + 前缀 KV Cache 复用引擎**降低多轮推理与断点恢复开销。

## 核心特性
- **Spring Boot 工程化与可观测**：`local` / `docker` 双 Profile 隔离、`AfterSalesProperties`（`@ConfigurationProperties` + `@Validated`）集中管理风控阈值、Spring Boot Actuator（`/actuator/health` 含自定义 `afterSales` 指标）。
- **Spring MVC 与 Web 层规范**：`@RestController` + `@Valid` 入参校验、`TraceIdInterceptor`（MDC `traceId` + `X-Trace-Id` 全链路追踪）、`JwtAuthInterceptor`（`USER` / `SUPERVISOR` 角色鉴权隔离）、`SseEmitter` 打字机流式推送、`@RestControllerAdvice` 统一异常兜底。
- **Spring AOP 高危风控切面**：`HighRiskToolRiskAspect`（`@Aspect` + `@Around`）透明拦截 `@ToolRisk(RiskLevel.HIGH)` 方法（`HighRiskActionTools`），不执行目标方法体，强制校验实付/优惠券上限后写入快照并挂起。
- **MyBatis 与声明式事务**：8 张表（含 4 张核心引擎表 + 3 张模拟业务表 + 1 张审计表），`#{}` 参数化 SQL 防注入、`@Version` 乐观锁与短事务提交后投递异步任务。
- **分布式锁、现代 MQ 与超时双保险**：`DistributedLockPort`（Local / Redisson）+ `AsyncTaskQueuePort`（虚拟线程 / RabbitMQ），并配合 `@Scheduled` 分布式定时扫描 `ApprovalTimeoutScanner` 处理审批超时兜底。
- **八层上下文分层与前缀 KV Cache 优化**：L1-L2 静态前缀、L3-L5 会话快照与超阈值压缩（`compaction_epoch`）、L6 Append-Only 历史轨、L7 状态增量 Diff 与幂等守卫、L8 当前输入，`GET /api/v1/tickets/{ticketId}/context-metrics` 实时查看命中率。
- **确定性 DQL 智能问数（Text2SQL）**：主管工作台内置自然语言问数（`POST /api/v1/text2sql/query`），基于语义层外键属性化点号路径与多事实表按维对齐编译多表 JOIN，彻底消除大模型猜表幻觉，并经只读安全审查沙盒（拦截 DML/DDL/堆叠分号、隔离 `agent_checkpoint`、强加 `LIMIT`、买家行级 `user_id` 隔离与 `audit_log` 审计）。

## 快速运行与验收测试

本机已内置项目级 Maven 3.9.9（位于 `.tools/apache-maven-3.9.9`），默认 `local` Profile 使用 H2 文件型持久化（MySQL 兼容模式）+ 本地锁/虚拟线程延迟队列适配器，**无需启动 Docker 即可直接运行与验证**。

### 1. 一键运行（推荐直接双击）
- **启动工作台**：双击项目根目录的 `启动_智能售后工作台.cmd`（启动就绪后会自动用默认浏览器打开 `http://localhost:8080/`）；
- **运行全部测试**：双击项目根目录的 `运行_全部测试.cmd`。

也可以在 PowerShell 手动运行：
```powershell
Set-Location 'c:\Users\yixing\Desktop\work\after-sales-ticket-system'
$env:JAVA_HOME = 'C:\java'
& '.\.tools\apache-maven-3.9.9\bin\mvn.cmd' test
```

### 2. 启动本地 Web 服务（含双端演示页、打字机 SSE 与 KV Cache 监控条）
```powershell
Set-Location 'c:\Users\yixing\Desktop\work\after-sales-ticket-system'
$env:JAVA_HOME = 'C:\java'
& '.\.tools\apache-maven-3.9.9\bin\mvn.cmd' spring-boot:run
```
启动后访问：
- 用户售后聊天窗口：`http://localhost:8080/`
- 主管审批工作台（HITL）：`http://localhost:8080/approvals`（访问 `/approvals.html` 会自动 302 重定向到此地址）
- Actuator 健康检查：`http://localhost:8080/actuator/health`

### 热更新说明（Spring Boot DevTools）
- `local` Profile 已启用 `spring-boot-devtools` 且静态目录直连 `src/main/resources/static/` 并禁用 HTML 缓存：
  - 修改 `index.html` / `approvals.html` 后，直接在浏览器按 `F5` 刷新即生效，无需重启服务；
  - 修改 Java 代码后，在 IDEA 按 `Ctrl + F9`（或另开终端运行 `mvn compile`），DevTools 会在几秒内自动完成热重启。

### 3. 切换生产中间件模式（Docker + DeepSeek/OpenAI）
```powershell
docker compose up -d
$env:SPRING_PROFILES_ACTIVE = 'docker'
$env:OPENAI_API_KEY = 'your-api-key'
& '.\.tools\apache-maven-3.9.9\bin\mvn.cmd' spring-boot:run
```

## 系统架构图

```mermaid
flowchart TD
    subgraph UI["1. 前端双工作台"]
        U1["买家售后窗口 index.html
        建单 · 对话 · 7步流程视图 · 历史工单恢复 · KV监控"]
        U2["主管审批工作台 approvals.html
        审批卡片队列 · 改参同意或驳回 · 幂等流水 · 审计日志"]
    end

    subgraph WEB["2. Web 接入与安全层"]
        W1["PageController + LocalStaticNoCacheFilter
        统一路由 / 与 /approvals · 禁缓存与自动清旧缓存"]
        W2["TraceIdInterceptor
        全链路 traceId 追踪"]
        W3["JwtAuthInterceptor + AuthController
        JWT 鉴权 · USER 与 SUPERVISOR 角色隔离"]
        W4["TicketController / ApprovalController / GlobalExceptionHandler
        入参校验 · 统一异常兜底 · SSE 实时推送"]
    end

    subgraph CORE["3. 核心业务与 Agent 编排层"]
        C1["TicketService + TicketStateMachine
        工单防重 · 多用户归属校验 · 8状态白名单流转"]
        C2["AgentOrchestratorService
        意图分流 · 只读查库 · 挂起后冷恢复"]
        C3["ContextLayerManager 八层上下文引擎
        L1-L2静态前缀 · L4压缩 · L6只追加 · L7状态Diff · 命中率统计"]
        C4["HighRiskToolRiskAspect + HighRiskToolInterceptor
        Spring AOP 拦截高危工具 · 金额硬边界风控 · 原子落快照挂起"]
        C5["ApprovalService + ExecutionEngineService
        锁包短事务 · 乐观锁防并发 · 异步指数退避重试"]
        C6["兜底定时扫描器 Scheduled
        ApprovalTimeoutScanner 超时关单 · StuckExecutionRecoveryScanner 卡死恢复"]
    end

    subgraph INFRA["4. 存储与基础设施适配层"]
        I1["MyBatis-Plus + 数据库 8张表
        工单 · 快照 · 审批单 · 幂等流水 UNIQUE · 审计日志"]
        I2["DistributedLockPort
        local 内存锁 / docker Redisson"]
        I3["AsyncTaskQueuePort
        local 内存线程池 / docker RabbitMQ"]
        I4["MockPaymentService
        模拟下游退款与补发接口 按幂等键去重"]
    end

    U1 --> W1
    U1 --> W2
    U2 --> W1
    U2 --> W2
    W2 --> W3
    W3 --> W4
    W4 --> C1
    W4 --> C5
    C1 --> C2
    C2 --> C3
    C2 --> C4
    C5 --> I2
    C5 --> I3
    C5 --> I1
    C5 -.->|"审批后恢复对话"| C2
    C6 --> I1
    C6 --> I3
    C4 --> I1
    I3 --> C5
    C5 --> I4
```

## 端到端核心执行流程图

```mermaid
flowchart TD
    Start(["买家进入主页 /
    获取 USER 角色 JWT + TraceId"]) --> Create["发起售后工单 POST /api/v1/tickets
    校验订单归属防越权 · 锁防重复建单"]
    Create --> Chat["发送售后消息 SSE 流式接口
    状态流转: CREATED → AGENT_ANALYZING"]
    Chat --> ReadOnly["调用只读工具核查事实
    查订单 · 查网盘下载次数 · 查售后规则"]
    ReadOnly --> KV["构建八层上下文并计算 KV 命中率
    实时推送 kv_cache 事件到前端"]
    KV --> Intent{"判断意图类型"}

    Intent -->|"普通只读咨询"| ConsultReply["生成回复并落快照
    状态: COMPLETED"]
    ConsultReply --> ConsultEnd(["SSE 打字机推送完成
    未结算工单支持继续追问"])

    Intent -->|"涉及资金或补发"| AOP["Spring AOP 拦截 ToolRisk HIGH
    物理阻断直接执行"]
    AOP --> Boundary{"硬边界风控校验
    退款不超过实付额 且 补券不超过50元"}

    Boundary -->|"超额或 Prompt 注入"| Block["直接拒绝并写 SECURITY_INTERCEPTED 审计日志
    零资金泄露"]
    Block --> BlockEnd(["SSE 推送 security_blocked
    前端红灯拦截提示"])

    Boundary -->|"参数合规"| Suspend["单个本地事务原子挂起
    1. 工单 → PENDING_APPROVAL
    2. 落库 agent_checkpoint 快照
    3. 生成 approval_task 审批单
    4. 投递超时关闭延迟任务"]
    Suspend --> WaitHuman["主管进入 /approvals 查看证据链
    携带 SUPERVISOR 角色 JWT"]

    WaitHuman --> Decision{"主管终审决定或超时"}

    Decision -->|"超时未处理"| Expire["延迟任务或定时扫描器触发
    审批单与工单 → EXPIRED"]

    Decision -->|"驳回并填写原因"| RejectLock["抢分布式锁 → 短事务 + 乐观锁
    审批单与工单 → REJECTED"]
    RejectLock --> RejectResume["事务外重载数据库快照
    写入带驳回原因的安抚回复"]
    RejectResume --> FinalSync

    Decision -->|"同意 支持改参如5折退"| ApproveLock["抢分布式锁 → 短事务 + 乐观锁
    校验新金额不超过实付额 · 写入 final_params_json
    插 execution_ledger 唯一幂等键"]
    ApproveLock --> AsyncExec["事务提交后异步投递执行队列
    按 final_params_json 调用下游"]
    AsyncExec --> Retry{"调用是否成功"}
    Retry -->|"失败且未满3次"| Backoff["指数退避重试
    透传同一 idempotency_key 防重复扣款"]
    Backoff --> AsyncExec
    Retry -->|"3次仍失败"| Fail["状态 → EXECUTION_FAILED
    写告警日志供后续排查"]
    Retry -->|"成功"| SuccessResume["更新流水 SUCCESS + 外部流水号
    重载快照注入真实结果 · 工单 → COMPLETED"]
    SuccessResume --> FinalSync

    FinalSync(["结果双通道送达买家
    1. 在线时 SSE 实时推送
    2. 刷新或返回主页时查库完整恢复对话与状态"])
```

## 自动化测试覆盖（38 个用例）

- **纯单元测试（`CoreUnitTest`，3 个）**：状态机 8 状态合法流转与已结算终局锁定、确定性 JSON 序列化前缀哈希稳定性、JWT 签发/验签与防篡改。
- **Spring Boot 集成测试（`AfterSalesAcceptanceTest`，19 个）**：100 线程并发抢批幂等、主管改参金额一致性、下游异常指数退避重试幂等、挂起快照冷重启恢复、超额退款与 Prompt 注入硬边界拦截、审批超时扫描关单、卡死 `PROCESSING` 流水恢复、Spring AOP `@ToolRisk(HIGH)` 拦截验证、八层 KV Cache 跨会话复用 / 多轮命中率 >= 70% / 达阈值压缩 / `stateVersion` 幂等 Diff 守卫、JWT 角色权限隔离、`@Valid` 与 `X-Trace-Id` 传播、IDOR 防越权、页面路由禁缓存与清缓存响应头、多用户工单列表隔离与驳回历史恢复。
- **Text2SQL 评估与安全测试（`Text2SqlAcceptanceTest`，7 个）**：10 类典型业务问题基准测试（语法准确率 100%、执行准确率 100%）、4 表长路径外键关联、聚合 `WHERE` 与 `HAVING` 自动分离、多事实表按维对齐防笛卡尔积数据翻倍、SQL 注入与敏感表 `agent_checkpoint` 拦截及 `TEXT2SQL_BLOCKED` 审计落库、普通买家行级数据隔离与禁查审计日志、以及 `SqlSecurityReviewer` 直接拦截校验。
- **本地并发与事务压测（`ConcurrencyAndTransactionStressTest`，5 个）**：基于 Java 21 虚拟线程覆盖 64 线程并发建单防重、100 线程“同意 vs 驳回”混合互斥抢夺、非法改参事务回滚与锁释放防死锁、绕过应用锁直测数据库 `@Version` 乐观锁与 `UNIQUE` 唯一索引防线（32 线程）、120 虚拟线程混合并发读与 HikariCP 零连接泄漏检查。
- **真中间件 Docker 压测（`DockerMiddlewareStressTest`，4 个，默认随 `RUN_DOCKER_IT=true` 启用）**：在真实 MySQL 8.0 + Redis 7（Redisson）+ RabbitMQ 3.13 容器上验证 60 线程混合“同意 vs 驳回”竞态、非法改参回滚与 Redisson 解锁重试、100 虚拟线程并发 Text2SQL 查询与连接池归零。双击根目录的 `运行_Docker并发压测.cmd` 可一键运行（自动停启 `app` 容器避免竞争消费）。
