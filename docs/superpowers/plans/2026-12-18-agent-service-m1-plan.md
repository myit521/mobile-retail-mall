# Agent 服务 M1 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在现有数码零售商城上落地一期只读智能导购/客服 Agent（商品咨询 + 我的订单/自提进度 + 售后政策），打通小程序 ↔ Spring Boot ↔ Python LangGraph ↔ Spring 只读工具 API 全链路。

**Architecture:** 小程序通过 WebSocket `/ws/agent` 连 Spring Boot；Spring 校验用户 JWT 后签发短期 HMAC 断言，调用独立 Python FastAPI + LangGraph 服务（内部 SSE）；Python 工具函数携带断言回调 Spring `/internal/agent/tools/**`，Spring 验签后以 `userId` 作用域查询域公开 API 并返回脱敏投影。会话历史由 Spring 存现有 Redis（普通 JSON），Python 按请求无状态。

**Tech Stack:** Spring Boot 2.7.3 / Java 17 / MyBatis / Redis 7.4.2 / OkHttp / JUnit 5 + Mockito + ArchUnit；Python 3.12 / FastAPI / LangGraph / langchain-openai / httpx / pytest；uni-app 微信小程序；Docker Compose；GitHub Actions。

**Spec:** `docs/superpowers/specs/2026-12-18-agent-service-design.md`

## Global Constraints

- 不升级 Spring Boot（保持 2.7.3 / Java 17），不引入 Spring AI。
- 保持六域边界：Agent 跨模块只依赖 `com.sky.product.api`、`com.sky.order.api` 等公开 `api` 包；不直连 Mapper/DB；新 `com.sky.agent` 类只放 `api`/`internal`；更新 `ModuleBoundaryTest` 覆盖 `agent`。
- 一期严格只读：不实现下单、取消、支付、退款、售后工单写操作；不伪造物流/承运商。
- 不返回、不记录 PII：工具响应排除 `userName`、`address`、`remark`、手机号；日志排除 JWT、断言、内部 token、消息原文敏感信息。
- 小程序流式使用 WebSocket `/ws/agent` + 一次性 ticket；不使用 EventSource/SSE 直连小程序。
- 使用现有 `redis:7.4.2-alpine`；不使用 `AsyncRedisSaver` 或任何需要 RedisJSON/RediSearch 的能力；会话键前缀 `agent:`。
- 内部工具 API 不接受 `userId` 入参；唯一身份来源是 `X-Agent-Assertion`（`sub`），缺失即失败关闭。
- 环境变量/密钥只使用占位符，不提交真实值。
- 提交遵守 `COMMIT_CONVENTION.md`（`type(scope): subject`，≤100 字符，不以句号结尾）；`.githooks/commit-msg` 已启用；`.githooks/pre-push` 会运行 `mvn -B -f sky-take-out/pom.xml verify`（需 Docker 运行）。
- 实现阶段必须使用 **`superpowers:test-driven-development`** 技能（若当前会话 Skill 工具未列出该技能，直接阅读 `C:\Users\17148\.claude\plugins\cache\claude-plugins-official\superpowers\7.0.2\skills\test-driven-development\SKILL.md` 并严格执行）：先写最小失败测试 → **实际运行并看到预期失败** → 最小实现 → 运行通过 → 重构 → 再跑全量测试；未看到测试失败不得写生产代码，不得先写实现再补测试。
- 每个任务先写失败测试再实现（TDD），任务结束单独提交。

## Review Focus

以下输入/失败模式最容易出错，必须在对应任务的测试中钉住：

1. **订单查询 userId 为空**：`pageQueryForUser(null, ...)` / 内部工具无断言 → 返回 401/空/拒绝，绝不返回任何用户订单（SQL 也必须 fail closed）。
2. **断言被篡改/过期/错误 aud**：`AgentAssertionService.verify` 必须返回空/拒绝；内部工具 API 返回 401。
3. **工具无结果或工具报错**：Python 必须返回拒答/引导文本，不得编造商品、价格、订单、政策。
4. **脱敏投影泄漏 PII**：`AgentMaskingMapper` 输出序列化后不得含 `userName`、`address`、`remark`、`userId` 字段。
5. **LLM/工具尝试传入 userId 或越权订单号**：工具 schema 无 userId 参数；`showByNumberForUser` 校验归属，非本人订单返回不存在；断言 5 分钟过期后工具返回 401。

---

## File Structure（M1 完成后）

```
docs/superpowers/specs/2026-12-18-agent-service-design.md   (已存在，本计划引用)
docs/superpowers/plans/2026-12-18-agent-service-m1-plan.md   (本文件)

sky-take-out/sky-server/src/main/java/com/sky/
├── order/api/OrderApplicationService.java           (改：+3 个显式 userId 方法)
├── order/internal/application/OrderServiceImpl.java (改：实现/委托)
├── product/api/ProductSearchCriteria.java           (新)
├── product/api/ProductService.java                  (改：+searchBrief)
├── product/internal/application/ProductServiceImpl.java (改：+searchBrief)
├── product/internal/persistence/ProductMapper.java  (改：+searchBriefs)
└── agent/
    ├── api/
    │   ├── AgentChatEvent.java
    │   ├── AgentChatRequest.java
    │   ├── AgentMessage.java
    │   ├── AgentProductSummary.java / AgentProductDetail.java
    │   ├── AgentOrderListItem.java / AgentOrderDetail.java
    │   └── AgentPolicyView.java
    └── internal/
        ├── config/AgentProperties.java
        ├── config/AgentWebMvcConfig.java
        ├── auth/AgentAssertionService.java
        ├── auth/AgentAssertion.java
        ├── auth/AgentAuthException.java
        ├── auth/AgentInternalAuthInterceptor.java
        ├── auth/AgentRequestContext.java
        ├── controller/AgentTicketController.java
        ├── controller/AgentConversationController.java
        ├── websocket/AgentWebSocketEndpoint.java
        ├── websocket/AgentWebSocketEndpointInstaller.java
        ├── websocket/AgentWsSessionRegistry.java
        ├── ticket/AgentTicketService.java
        ├── ticket/AgentTicketStore.java
        ├── ticket/RedisAgentTicketStore.java
        ├── gateway/AgentChatGateway.java
        ├── gateway/AgentServiceClient.java
        ├── gateway/AgentStreamListener.java
        ├── session/AgentConversationStore.java
        └── tools/AgentToolController.java
            tools/AgentProductToolAdapter.java
            tools/AgentOrderToolAdapter.java
            tools/AgentMaskingMapper.java
            tools/AgentPolicyProvider.java

sky-take-out/sky-server/src/main/resources/
├── application.yml                                  (改：sky.agent.*)
├── mapper/OrderMapper.xml                           (改：userId 空 fail closed)
├── mapper/ProductMapper.xml                         (改：searchBriefs)
└── agent/after-sale-policy.md                       (新：售后政策文本)

sky-take-out/sky-server/src/test/java/com/sky/
├── architecture/ModuleBoundaryTest.java             (改：+agent)
├── order/OrderUserQueryOwnershipTest.java           (新)
├── order/OrderMapperDynamicSqlTest.java             (改：fail-closed 断言)
├── product/ProductSearchBriefTest.java              (新)
└── agent/...                                        (新：断言/拦截器/工具/会话/gateway 测试)

agent-service/                                       (新：Python 服务)
├── app/{main,config,schemas,llm,prompts,spring_client,tools,graph}.py
├── tests/test_{spring_client,tools,graph,chat_api}.py
├── requirements.txt
├── Dockerfile
├── .dockerignore
└── .env.example

project-rjwm-weixin-uniapp-develop-wsy/
├── pages/agentChat/index.vue                        (新)
├── pages.json                                       (改：注册页面)
├── pages/api/api.js                                 (改：ticket/clear 接口)
├── utils/agentSocket.js                             (新：纯函数 + 连接)
├── pages/my/my.vue                                  (改：入口跳转)
└── tests/agent-chat.test.cjs                        (新)
```

---

### Task 1: 订单查询的显式 userId 公开 API（归属安全）

**Files:**
- Modify: `sky-take-out/sky-server/src/main/java/com/sky/order/api/OrderApplicationService.java`
- Modify: `sky-take-out/sky-server/src/main/java/com/sky/order/internal/application/OrderServiceImpl.java`
- Modify: `sky-take-out/sky-server/src/main/resources/mapper/OrderMapper.xml`
- Test: `sky-take-out/sky-server/src/test/java/com/sky/order/OrderUserQueryOwnershipTest.java`（新）
- Test: `sky-take-out/sky-server/src/test/java/com/sky/order/OrderMapperDynamicSqlTest.java`（改）

**Interfaces:**
- Consumes: `OrderMapper.selectPageQuery4User(OrdersPageQueryDTO)`、`OrderMapper.selectByIdAndUserId(Long, Long)`、`OrderMapper.getByNumberAndUserId(String, Long)`、`OrderDetailMapper`、`BaseContext.getCurrentId()`
- Produces（`OrderApplicationService` 新增）:
  - `PageResult pageQueryForUser(Long userId, OrdersPageQueryDTO dto)`
  - `OrderVO showForUser(Long userId, Long id)`
  - `OrderVO showByNumberForUser(Long userId, String orderNumber)`
  - 现有 `pageQuery4User(OrdersPageQueryDTO)`、`show(Long)` 签名与行为对现有 HTTP 控制器保持不变。

- [ ] **Step 1: 写失败测试**

在 `OrderUserQueryOwnershipTest` 中用 Mockito + `ReflectionTestUtils`（参考 `OrderServiceTransitionTest`）：
- `pageQueryForUser(10L, dto)` 后，`dto.getUserId()` 为 10L，且 `orderMapper.selectPageQuery4User(dto)` 被调用一次；返回值是 `PageResult`。
- `pageQueryForUser(null, dto)` 抛出 `OrderBusinessException`（`ORDER_NOT_FOUND` 或等价），且 `orderMapper` 零交互。
- `showForUser(10L, 1L)` 调用 `selectByIdAndUserId(1L, 10L)`，返回属于该用户的 `OrderVO`；`showForUser(10L, 2L)` 在 mapper 返回 null 时抛出 `OrderBusinessException`（不得调用 `selectById`）。
- `showByNumberForUser(10L, "N1")` 调用 `getByNumberAndUserId("N1", 10L)`；不存在/不属于当前用户时抛出 `OrderBusinessException`。
- `pageQuery4User(dto)`（旧入口）在 `BaseContext.setCurrentId(10L)` 时等价于 `pageQueryForUser(10L, dto)`；`show(id)` 等价于 `showForUser(10L, id)`。

在 `OrderMapperDynamicSqlTest` 增加：
- 构造 `OrdersPageQueryDTO` 且 `userId = null`，解析 `mapper/OrderMapper.xml` 中 `com.sky.order.internal.persistence.OrderMapper.selectPageQuery4User` 的 `BoundSql`，断言 SQL 包含 `and 1=0`（空 userId 无结果）。
- 当 `userId = 10L` 时 SQL 包含 `user_id = ?`。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=OrderUserQueryOwnershipTest,OrderMapperDynamicSqlTest test`
Expected: 编译失败（方法不存在）或断言失败。

- [ ] **Step 3: 实现**

`OrderServiceImpl`：
- 新增 `pageQueryForUser(Long userId, OrdersPageQueryDTO dto)`：`if (userId == null) throw new OrderBusinessException(MessageConstant.ORDER_NOT_FOUND);`；设置 `dto.setUserId(userId)`；保留现有分页与 `OrderVO` 组装逻辑。
- 新增 `showForUser(Long userId, Long id)`：`if (userId == null) throw ...`；`orderMapper.selectByIdAndUserId(id, userId)`；null 抛 `ORDER_NOT_FOUND`；`return toOrderVO(orders, userId)`。
- 新增 `showByNumberForUser(Long userId, String orderNumber)`：`if (userId == null || orderNumber == null) throw ...`；`orderMapper.getByNumberAndUserId(orderNumber, userId)`；null 抛 `ORDER_NOT_FOUND`；`return toOrderVO(orders, userId)`。
- 旧 `pageQuery4User` 改为 `return pageQueryForUser(BaseContext.getCurrentId(), ordersPageQueryDTO);`；旧 `show` 改为 `return showForUser(BaseContext.getCurrentId(), id);`。

`OrderMapper.xml#selectPageQuery4User` 的 `<where>` 内增加：
```xml
<if test="userId == null">and 1=0</if>
```
（保留 `userId != null` 的 `and user_id = #{userId}`。）

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=OrderUserQueryOwnershipTest,OrderMapperDynamicSqlTest test`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/sky-server/src/main/java/com/sky/order sky-take-out/sky-server/src/main/resources/mapper/OrderMapper.xml sky-take-out/sky-server/src/test/java/com/sky/order
git commit -m "feat(order): add explicit user-scoped order query API"
```

---

### Task 2: 商品公开 API 的受控简搜（Agent 用）

**Files:**
- Create: `sky-take-out/sky-server/src/main/java/com/sky/product/api/ProductSearchCriteria.java`
- Modify: `sky-take-out/sky-server/src/main/java/com/sky/product/api/ProductService.java`
- Modify: `sky-take-out/sky-server/src/main/java/com/sky/product/internal/application/ProductServiceImpl.java`
- Modify: `sky-take-out/sky-server/src/main/java/com/sky/product/internal/persistence/ProductMapper.java`
- Modify: `sky-take-out/sky-server/src/main/resources/mapper/ProductMapper.xml`
- Test: `sky-take-out/sky-server/src/test/java/com/sky/product/ProductSearchBriefTest.java`（新）

**Interfaces:**
- Produces:
  - `ProductSearchCriteria`（`@Data`）：`String keyword; Long categoryId; BigDecimal minPrice; BigDecimal maxPrice; Integer limit;`
  - `List<ProductVO> ProductService.searchBrief(ProductSearchCriteria criteria)`
  - `List<ProductVO> ProductMapper.searchBriefs(ProductSearchCriteria criteria)`

- [ ] **Step 1: 写失败测试**

`ProductSearchBriefTest`（Mockito）：
- `searchBrief(null)` 与 `searchBrief(全空)` 返回空列表，且不调用 `productMapper.searchBriefs`。
- `keyword = "  手机  "` 时 mapper 收到的 `keyword` 为 `"手机"`。
- `limit = 99` 时 mapper 收到的 `limit` 为 `10`；`limit = null` 时为 `5`；`limit = 0` 时为 `1`。
- 传 `categoryId`、`minPrice`、`maxPrice` 时原样传给 mapper。

另加一个 XML 动态 SQL 测试（可放在同文件）：解析 `mapper/ProductMapper.xml` 的 `searchBriefs` BoundSql，验证 `status = 1`、`limit ?` 总存在，keyword/category/price 条件按参数出现。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=ProductSearchBriefTest test`
Expected: 编译失败（类/方法不存在）。

- [ ] **Step 3: 实现**

- `ProductSearchCriteria` 放 `com.sky.product.api`（满足 ArchUnit 包规则）。
- `ProductServiceImpl#searchBrief`：归一化 keyword（trim，空→null）；若 `keyword/categoryId/minPrice/maxPrice` 全为 null → 返回空列表；limit 夹取到 `[1, 10]`，默认 5。
- `ProductMapper` 新增 `List<ProductVO> searchBriefs(ProductSearchCriteria criteria);`
- `ProductMapper.xml` 新增 `searchBriefs`：复用 `productMap` 结果映射，`where p.status = 1`，条件 `<if>`：keyword 对 `p.name/p.brand/p.model` like；categoryId；minPrice `p.price >=`；maxPrice `p.price <=`；`order by p.update_time desc limit #{limit}`。
- 不改动现有 `search(String)` 及商品管理接口。

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=ProductSearchBriefTest test`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/sky-server/src/main/java/com/sky/product sky-take-out/sky-server/src/main/resources/mapper/ProductMapper.xml sky-take-out/sky-server/src/test/java/com/sky/product
git commit -m "feat(product): add constrained brief search for agent"
```

---

### Task 3: Agent 域骨架、配置、HMAC 断言与内部鉴权 + ArchUnit

**Files:**
- Create:
  - `sky-take-out/sky-server/src/main/java/com/sky/agent/api/AgentChatEvent.java`（先建事件模型，后续任务使用）
  - `.../internal/config/AgentProperties.java`
  - `.../internal/auth/AgentAssertion.java`
  - `.../internal/auth/AgentAssertionService.java`
  - `.../internal/auth/AgentAuthException.java`
  - `.../internal/auth/AgentRequestContext.java`
  - `.../internal/auth/AgentInternalAuthInterceptor.java`
  - `.../internal/config/AgentWebMvcConfig.java`
- Modify:
  - `sky-take-out/sky-server/src/test/java/com/sky/architecture/ModuleBoundaryTest.java`
  - `sky-take-out/sky-server/src/main/resources/application.yml`（增加 `sky.agent.*` 配置，值均可用环境变量占位）
- Test:
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentAssertionServiceTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentInternalAuthInterceptorTest.java`

**Interfaces:**
- `AgentProperties`（`@Component` + `@ConfigurationProperties(prefix="sky.agent")`）：
  - `boolean enabled = true`
  - `String pythonBaseUrl = "http://localhost:8000"`
  - `String internalToken = ""`
  - `String assertionSecret = ""`
  - `Duration assertionTtl = Duration.ofMinutes(5)`
  - `Duration ticketTtl = Duration.ofSeconds(30)`
  - `String ticketKeyPrefix = "agent:ws-ticket:"`
  - `String conversationKeyPrefix = "agent:conv:"`
  - `Duration conversationTtl = Duration.ofDays(7)`
  - `int maxHistoryMessages = 20`
  - `int maxToolTurns = 5`
  - `Duration requestTimeout = Duration.ofSeconds(60)`
- `AgentAssertion` record：`long userId, String conversationId, Instant expiresAt, String jti`
- `AgentAssertionService`：
  - `String mint(long userId, String conversationId)`
  - `Optional<AgentAssertion> verify(String token)`
  - 构造 `(AgentProperties, Clock)`（另提供单参构造用系统时钟）
  - 格式：`base64url(payloadJson) + "." + base64url(HmacSHA256(payloadBytes))`；payload 含 `sub`(String userId)、`aud`("agent-service")、`convId`、`iat`、`exp`(epoch seconds)、`jti`；常量时间比较；secret 为空时 `mint` 抛 `IllegalStateException`，`verify` 返回空。
- `AgentRequestContext`：`set(Long)`, `get()`, `requireUserId()`（空抛 `AgentAuthException`），`clear()`。
- `AgentInternalAuthInterceptor`：`preHandle` 校验 `X-Internal-Token`（常量时间）与 `X-Agent-Assertion`（`AgentAssertionService.verify`），失败写 401 JSON 并返回 false；成功 `AgentRequestContext.set(userId)`；`afterCompletion` clear。

- [ ] **Step 1: 写失败测试**

`AgentAssertionServiceTest`（JUnit 5，直接 new）：
- `mint(42, "c1")` → `verify` 返回 `Optional`，`userId=42`、`conversationId="c1"`、`expiresAt` 约等于 `now + 5m`。
- 篡改 payload 或签名任一部分 → `verify` 为空。
- 使用 `Clock.fixed(now.plusMinutes(6))` 构造服务验证之前 token → 空。
- 用另一 secret 签发的 token → 空。
- `aud` 不为 `agent-service` 的 token → 空。
- secret 为空时 `mint` 抛 `IllegalStateException`，`verify` 为空。

`AgentInternalAuthInterceptorTest`（MockHttpServletRequest/Response）：
- 正确 internal token + 有效断言 → 返回 true，`AgentRequestContext.requireUserId()` 为 42。
- 缺 internal token / 错 internal token → 401，false。
- 缺断言 / 无效断言 → 401，false。
- `afterCompletion` 后 `AgentRequestContext.get()` 为 null。

`ModuleBoundaryTest`：`MODULES` 增加 `"agent"`；`moduleClassesMustUseApiOrInternalPackages` 的 `resideInAnyPackage` 列表增加 `"com.sky.agent.."`。运行现有 ArchUnit 测试确认通过。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentAssertionServiceTest,AgentInternalAuthInterceptorTest,ModuleBoundaryTest test`
Expected: 编译失败（类不存在）。

- [ ] **Step 3: 实现**

实现上述类；`AgentWebMvcConfig implements WebMvcConfigurer` 注册：
```java
registry.addInterceptor(agentInternalAuthInterceptor).addPathPatterns("/internal/agent/**");
```
`application.yml` 增加 `sky.agent` 段（字段与 AgentProperties 对应，使用 `${SPRING_AGENT_*:...}` 占位；`internal-token`/`assertion-secret` 默认空字符串）。
`AgentChatEvent` 先定义 JSON 字段：`type`（`token|card|done|error|pong`）、`conversationId`、`delta`、`cardType`、`data`、`code`、`message`、`messageId`（均可用 `@JsonInclude(NON_NULL)`）。

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentAssertionServiceTest,AgentInternalAuthInterceptorTest,ModuleBoundaryTest test`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/sky-server/src/main/java/com/sky/agent sky-take-out/sky-server/src/test/java/com/sky/architecture/ModuleBoundaryTest.java sky-take-out/sky-server/src/test/java/com/sky/agent sky-take-out/sky-server/src/main/resources/application.yml
git commit -m "feat(agent): add hmac assertion and internal auth boundary"
```

---

### Task 4: Spring 内部只读工具 API + 脱敏投影 + 政策提供

**Files:**
- Create:
  - `sky-take-out/sky-server/src/main/java/com/sky/agent/api/AgentProductSummary.java`
  - `.../api/AgentProductDetail.java`
  - `.../api/AgentOrderListItem.java`
  - `.../api/AgentOrderDetail.java`
  - `.../api/AgentOrderItem.java`
  - `.../api/AgentPolicyView.java`
  - `.../internal/tools/AgentToolController.java`
  - `.../internal/tools/AgentProductToolAdapter.java`
  - `.../internal/tools/AgentOrderToolAdapter.java`
  - `.../internal/tools/AgentMaskingMapper.java`
  - `.../internal/tools/AgentPolicyProvider.java`
  - `sky-take-out/sky-server/src/main/resources/agent/after-sale-policy.md`
- Test:
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentToolControllerTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentMaskingMapperTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentPolicyProviderTest.java`

**Interfaces:**
- `AgentToolController`（`@RestController`，`@RequestMapping("/internal/agent/tools")`）：
  - `POST /products/search` body `ProductSearchCriteria` → `List<AgentProductSummary>`（或 `{items,total}` 包装；与设计文档对齐，用 `Map`/`AgentProductList`，包含 `items`、`total`）。
  - `GET /products/{productId}` → `AgentProductDetail`
  - `POST /orders/list` body `{status, page, pageSize}`（新建 `AgentOrderListQuery` 或 `Map`；不接受 userId）→ `{orders:[...]}`（`AgentOrderListResponse`）
  - `GET /orders/{orderNumber}` → `AgentOrderDetail`；不存在/非本人 → 404
  - `GET /after-sale-policy` → `AgentPolicyView`
- `AgentMaskingMapper`：
  - `AgentProductSummary toSummary(ProductVO)`：`productId=id, name, price, categoryName, brand, model, summary`（description 截断 100）
  - `AgentProductDetail toDetail(ProductVO)`：`productId, name, price, categoryName, brand, model, specs(截断300), description(截断300), available = status == 1`
  - `AgentOrderListItem toOrderListItem(OrderVO)`：`orderNumber=number, status, statusLabel, amount, itemCount=orderDetailList.size(), orderTime, pickupStatus`
  - `AgentOrderDetail toOrderDetail(OrderVO)`：`orderNumber, status, statusLabel, amount, orderTime, pickupStatus, items`（name, quantity=number, price=amount）
  - 不含 `userName`、`address`、`remark`、`userId`、`phone`。
- `statusLabel` 映射：`1 待付款`、`2 待处理`、`3 处理中`、`4 待自提`、`5 已完成`、`6 已取消`、`7 退款`；未知状态 `未知状态`。`pickupStatus`：状态 4 `待自提`、5 `已自提`、其余 `—`（或 `null`）。

- [ ] **Step 1: 写失败测试**

`AgentMaskingMapperTest`：
- 构造含 `userName="张三"`, `address="某地址"`, `remark="电话138..."`, `userId=9` 的 `OrderVO`，映射后序列化 JSON（Jackson `ObjectMapper`）断言不含这些字符串/字段；包含期望的订单号、状态、金额、商品名。
- 商品映射：description 长度为 500 时输出 `summary` 长度 ≤ 100、`description` ≤ 300；`status=0` 时 `available=false`。

`AgentToolControllerTest`（直接构造 controller + Mockito 域服务；使用 `AgentRequestContext.set(42L)`，`@AfterEach clear`）：
- 商品搜索：owner 调用 `ProductService.searchBrief` 并返回映射结果；空条件返回空。
- 订单列表：断言传给 `OrderApplicationService.pageQueryForUser` 的 `userId` 来自上下文 42L；默认 page=1/pageSize=5（夹取 ≤10）。
- 订单详情：`showByNumberForUser(42L, "N1")` 被调用；域抛 `OrderBusinessException` 时返回 404。
- `AgentRequestContext` 为空时（直接调用 controller）抛 `AgentAuthException`/401（在无拦截器的单测中可断言异常；集成由 Task 3 拦截器保证）。
- 政策：返回 `AgentPolicyView`，content 非空。

`AgentPolicyProviderTest`：资源文件加载成功，返回 title/content/contactHint；资源缺失时返回安全默认（空内容或引导联系店铺）。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentToolControllerTest,AgentMaskingMapperTest,AgentPolicyProviderTest test`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `AgentPolicyProvider` 读取 `classpath:agent/after-sale-policy.md`（UTF-8），解析为 title/content/contactHint 或直接整体 content；`after-sale-policy.md` 内容示例：
  ```markdown
  # 售后服务政策
  1. 数码商品自提后如存在质量问题，请在 7 天内携带订单与商品联系门店工作人员处理。
  2. 已激活/已拆封商品的退换按门店及品牌官方政策执行。
  3. 当前版本暂不支持线上自助售后，请联系门店或店铺工作人员。
  ```
  （contactHint 可为 `"请前往门店或联系店铺工作人员"`；不编造电话。）
- 工具控制器只从 `AgentRequestContext.requireUserId()` 取 userId；请求体字段无 userId。
- `AgentOrderToolAdapter` 对 `OrderBusinessException` 转为 404 响应（`@ExceptionHandler` 或 controller try/catch 返回 `ResponseEntity.status(404)`）；不要返回“无权限”细节造成订单号枚举（统一 404）。
- `AgentToolController` 的所有端点位于 `/internal/agent/tools/**`，由 Task 3 拦截器保护。
- `ModuleBoundaryTest` 若新增类名冲突，补充 `OWNERS_BY_SIMPLE_NAME` 映射（如 `AgentToolController -> agent`）。

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentToolControllerTest,AgentMaskingMapperTest,AgentPolicyProviderTest,ModuleBoundaryTest test`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/sky-server/src/main/java/com/sky/agent sky-take-out/sky-server/src/main/resources/agent sky-take-out/sky-server/src/test/java/com/sky/agent
git commit -m "feat(agent): add masked read-only tool APIs"
```

---

### Task 5: 用户 ticket、会话存储与清空接口

**Files:**
- Create:
  - `sky-take-out/sky-server/src/main/java/com/sky/agent/internal/ticket/AgentTicketStore.java`
  - `.../ticket/RedisAgentTicketStore.java`
  - `.../ticket/AgentTicketService.java`
  - `.../controller/AgentTicketController.java`
  - `.../session/AgentConversationStore.java`
  - `.../controller/AgentConversationController.java`
  - `.../api/AgentMessage.java`
- Test:
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentTicketServiceTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentConversationStoreTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentConversationControllerTest.java`

**Interfaces:**
- `AgentTicketStore`：`void put(String ticket, AgentTicketRecord record, Duration ttl); Optional<AgentTicketRecord> take(String ticket);`；`AgentTicketRecord(long userId, String sessionId, Instant expiresAt)`。
- `AgentTicketService`：`String issue(long userId, String sessionId, Instant authenticationExpiresAt)`、`Optional<AgentPrincipal> consume(String ticket)`；`AgentPrincipal(long userId, String sessionId)`。issue 校验 `TokenSessionService.isUserSessionValid(sessionId, userId)` 与未过期；consume 校验过期与用户会话仍有效，一次性消费。
- `AgentConversationStore`：`List<AgentMessage> load(long userId, String conversationId)`、`void append(long userId, String conversationId, AgentMessage message)`、`void clear(long userId, String conversationId)`；键 `prefix + userId + ":" + conversationId`；JSON 存 `List<AgentMessage>`；TTL 每次写入刷新；保留最近 `maxHistoryMessages` 条；Redis 异常时 load 返回空、append 记录 warn 并跳过（降级）。
- `AgentTicketController`：`POST /user/agent/ticket`；从 `jwtProperties.getUserTokenName()` 头解析 JWT（`JwtUtil.parseJWT(userSecretKey, token)`），校验 `USER_ID` 与 `BaseContext.getCurrentId()` 一致、`SESSION_ID` 存在、未过期；调用 `AgentTicketService.issue`；返回 `ResponseEntity.ok().cacheControl(noStore()).body(Result.success(Map.of("ticket", ticket)))`。
- `AgentConversationController`：`POST /user/agent/conversations/{conversationId}/clear`；仅允许 `conversationId = "default"`（否则 400），userId 取 `BaseContext.getCurrentId()`；调用 `store.clear`；返回 `Result.success()`。

- [ ] **Step 1: 写失败测试**

`AgentTicketServiceTest`（参考 `WebSocketTicketServiceTest`，用固定 `Clock` 与 mock store / TokenSessionService）：
- issue 产生 ≥32 字符随机 ticket，存储 TTL 30s，记录含 userId/sessionId/exp；consume 返回 principal 且调用 store.take（一次性）。
- 过期 ticket、已消费 ticket、无效应答 session（`isUserSessionValid=false`）、userId/session 不匹配 → consume 为空。
- 未登录/会话失效 → issue 抛 `IllegalArgumentException`。

`AgentConversationStoreTest`（mock `StringRedisTemplate` + `ValueOperations` 或使用真实序列化工具）：
- append 两次后 load 返回两条；超过 `maxHistoryMessages` 时只保留最近 N 条；clear 删除键；TTL 参数为 `conversationTtl`。
- Redis 抛异常时 load 返回空列表、append 不抛出。

`AgentConversationControllerTest`：
- `default` 清空调用 store；其他 conversationId 返回 400；`BaseContext` 为空时拒绝（401/异常）。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentTicketServiceTest,AgentConversationStoreTest,AgentConversationControllerTest test`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- `RedisAgentTicketStore` 使用 `StringRedisTemplate` 与 Lua 原子 `GET+DEL`（参考 `RedisWebSocketTicketStore`），键 `ticketKeyPrefix + ticket`，值编码 `userId|base64(sessionId)|expMillis`；ticket 长度 32–128 校验。
- `AgentConversationStore` 使用 Jackson `ObjectMapper` 序列化 `List<AgentMessage>`；对 Redis 异常 catch 并 warn；append 时读-改-写（M1 单会话单用户串行，可接受；必要时用 synchronized 或按 key 锁）。
- 在 `AgentTicketController` 中使用 `JwtProperties`、`JwtClaimsConstant`（参考 `WebSocketTicketController`）。
- 保存 `AgentMessage`（`role`, `content`）到 `com.sky.agent.api`。

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentTicketServiceTest,AgentConversationStoreTest,AgentConversationControllerTest test`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/sky-server/src/main/java/com/sky/agent sky-take-out/sky-server/src/test/java/com/sky/agent
git commit -m "feat(agent): add user ticket and redis conversation store"
```

---

### Task 6: WebSocket `/ws/agent`、Python SSE 客户端与聊天网关

**Files:**
- Create:
  - `sky-take-out/sky-server/src/main/java/com/sky/agent/api/AgentChatRequest.java`
  - `.../api/AgentChatEvent.java`（Task 3 已建，按需扩展 `cardType/data`）
  - `.../internal/gateway/AgentStreamListener.java`
  - `.../internal/gateway/AgentServiceClient.java`
  - `.../internal/gateway/AgentChatGateway.java`
  - `.../internal/websocket/AgentWsSessionRegistry.java`
  - `.../internal/websocket/AgentWebSocketEndpoint.java`
  - `.../internal/websocket/AgentWebSocketEndpointInstaller.java`
- Test:
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentServiceClientTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentChatGatewayTest.java`
  - `sky-take-out/sky-server/src/test/java/com/sky/agent/AgentWebSocketFrameTest.java`

**Interfaces:**
- `AgentChatRequest`：`String conversationId; String message; List<AgentMessage> history;`
- `AgentStreamListener`：`void onEvent(AgentChatEvent event); void onError(String code, String message); void onComplete();`
- `AgentServiceClient`：`void streamChat(AgentChatRequest request, String assertion, AgentStreamListener listener)`；
  - 构造 `(AgentProperties, OkHttpClient)`（或内部创建 `OkHttpClient`），`POST {pythonBaseUrl}/chat`，JSON body，headers `Content-Type: application/json`、`X-Internal-Token`、`X-Agent-Assertion`；读取 `text/event-stream`，解析 `data: {...}` 行为 `AgentChatEvent`；非 2xx（401/403 → `AGENT_AUTH_EXPIRED`；其他 → `LLM_FAILED/TOOL_FAILED`）和 IO 异常回调 `onError`，正常结束回调 `onComplete`。
- `AgentChatGateway`：`void handleChat(AgentWsSession session, String conversationId, String message)`（`AgentWsSession` 为 session 抽象或直接 `Session`；测试可用接口）；`void clear(long userId, String conversationId)`；内部：
  - 校验 `conversationId`（仅 `default`，否则发送 error `UNSUPPORTED_CONVERSATION`）；message 非空且长度上限（如 2000）。
  - 加载历史；`String assertion = assertionService.mint(userId, conversationId)`；构造 `AgentChatRequest`；调用 `AgentServiceClient.streamChat`。
  - 收到 `token`/`card`/`done`/`error` 事件 → 转成 WS JSON 帧发送给客户端。
  - 结束时把本次 user message 与 assistant 文本（拼接 token）写入 `AgentConversationStore`；不持久化原始 PII（消息文本按用户输入原样存 Redis 视为会话数据，不出内网；如有需要可在 M2 做脱敏）。
  - 同一会话串行：使用 per-session lock/queue，避免并发写入。
- `AgentWebSocketEndpoint`：`@ServerEndpoint("/ws/agent")`；静态 `configure(registry, tickets, gateway, objectMapper)`；`@OnOpen` 读取 `ticket` 参数 → `AgentTicketService.consume`；失败关闭（`VIOLATED_POLICY`）；成功保存 principal；`@OnMessage` 解析客户端帧（`chat`/`clear`/`ping`）→ 调用 gateway；`@OnClose/@OnError` 清理。
- `AgentWebSocketEndpointInstaller`：`@Component`，构造时 `configure(...)`，`@PreDestroy` `clearConfiguration(...)`（参考 notification 的 `WebSocketEndpointInstaller`）。
- `AgentWsSessionRegistry`：管理 `Session` ↔ `AgentPrincipal`，提供 `send(session, AgentChatEvent)`（Jackson 序列化，同步发送）、`close/cleanup`。

- [ ] **Step 1: 写失败测试**

`AgentServiceClientTest`：用假 `OutputStream`/本地 `HttpServer` 或可注入的 HTTP 处理器（避免依赖外部网络）验证：
- 请求包含两个 header（internal token、assertion）与 JSON 字段（conversationId/message/history）；
- 解析两行 `data: {...}` SSE 为两个 `AgentChatEvent`，并调用 `onComplete`；
- HTTP 401 → `onError("AGENT_AUTH_EXPIRED", ...)`，不回调事件。

`AgentChatGatewayTest`：
- 假 `AgentServiceClient` 依次触发 `token("你好")`、`card(product_list, {...})`、`token("…")`、`done`；断言会话收到的帧序列与 `AgentChatEvent` 对应；`AgentConversationStore.append` 被调用（user + assistant）。
- 客户端发非 `default` conversationId → error 帧，不调用 Python。
- 断言 `AgentAssertionService.mint(userId, "default")` 被调用，且传给 client 的 assertion 与返回一致。
- 错误路径：`onError("AGENT_AUTH_EXPIRED", ...)` → 发送 error 帧，不写 assistant 文本。

`AgentWebSocketFrameTest`：纯 JSON 解析/编码测试：合法 `chat`/`clear`/`ping` 帧、非法 JSON、未知 type、缺字段、超长 message。

- [ ] **Step 2: 运行测试确认失败**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentServiceClientTest,AgentChatGatewayTest,AgentWebSocketFrameTest test`
Expected: 编译失败。

- [ ] **Step 3: 实现**

- OkHttp 已是项目依赖（`AiParseServiceImpl` 用 `okhttp3`）；使用 `OkHttpClient` 同步读取 `ResponseBody.source()` 逐行解析 `data:`；超时来自 `AgentProperties.requestTimeout`。
- SSE 解析器提取为包内可测函数/类（如 `parseSseLine(String)`），跳过空行/注释/event 行。
- WS 帧 JSON 使用 Jackson `ObjectMapper`（Spring Boot 默认依赖）；字段与 6.5 对齐。
- `AgentWebSocketEndpoint` 的 `@OnMessage` 自行解析 JSON（可用 `Map`/小 DTO），`chat` → gateway，`clear` → gateway.clear + 回 `done`/`pong`，`ping` → `pong`。
- 注意 `javax.websocket`（Boot 2.7 / Java EE 命名空间），不要用 `jakarta.websocket`。
- `AgentWebSocketEndpoint` 需在 `WebSocketConfiguration` 的 `ServerEndpointExporter` 下被自动注册；确保 `@ServerEndpoint` 类是 public 且有无参构造（参考 notification 的 `WebSocketServer` 静态配置模式）。

- [ ] **Step 4: 运行测试确认通过**

Run: `mvn -B -f sky-take-out/pom.xml -pl sky-server -am -Dtest=AgentServiceClientTest,AgentChatGatewayTest,AgentWebSocketFrameTest,ModuleBoundaryTest test`
Expected: BUILD SUCCESS。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/sky-server/src/main/java/com/sky/agent sky-take-out/sky-server/src/test/java/com/sky/agent
git commit -m "feat(agent): add websocket chat endpoint and python gateway"
```

---

### Task 7: Python `agent-service` 基础结构、Spring 工具客户端与工具函数

**Files:**
- Create: `agent-service/requirements.txt`, `agent-service/app/__init__.py`, `app/config.py`, `app/schemas.py`, `app/spring_client.py`, `app/tools.py`, `agent-service/.env.example`
- Test: `agent-service/tests/test_spring_client.py`, `agent-service/tests/test_tools.py`

**Interfaces:**
- `app/config.py`：`Settings(BaseSettings)` 字段（env 名即字段名，大小写不敏感默认）：
  - `SILICONFLOW_API_KEY: str = ""`, `SILICONFLOW_BASE_URL: str = "https://api.siliconflow.cn"`, `SILICONFLOW_MODEL: str = "deepseek-ai/DeepSeek-V3"`, `SILICONFLOW_TIMEOUT: int = 60`
  - `SPRING_BASE_URL: str = "http://localhost:8080"`, `AGENT_INTERNAL_TOKEN: str = ""`, `AGENT_HOST: str = "0.0.0.0"`, `AGENT_PORT: int = 8000`, `AGENT_MAX_TOOL_TURNS: int = 5`, `AGENT_REQUEST_TIMEOUT: float = 60.0`
- `app/schemas.py`：`ChatMessage(role, content)`、`ChatRequest(conversationId: str = "default", message: str, history: list[ChatMessage] = [])`（camelCase 别名兼容）、函数 `event_token(delta)` / `event_card(card_type, data)` / `event_done(message_id)` / `event_error(code, message)` 返回 dict。
- `app/spring_client.py`：
  - `class ToolError(Exception)`（`code`, `message`），`class ToolAuthError(ToolError)`。
  - `class SpringToolClient`：`__init__(base_url: str, internal_token: str, http_client: httpx.AsyncClient | None = None)`；方法：
    - `async search_products(assertion: str, *, keyword=None, category_id=None, min_price=None, max_price=None, limit=5) -> dict`
    - `async get_product_detail(assertion: str, product_id: int) -> dict`
    - `async list_orders(assertion: str, *, status=None, page=1, page_size=5) -> dict`
    - `async get_order_detail(assertion: str, order_number: str) -> dict`
    - `async get_after_sale_policy(assertion: str) -> dict`
    - 统一 `_request(method, path, assertion, json=None, params=None)`：headers `X-Internal-Token`、`X-Agent-Assertion`；401/403 → `ToolAuthError("AGENT_AUTH_EXPIRED", ...)`；其他非 2xx/超时 → `ToolError`；不打印 assertion。
- `app/tools.py`：`build_tools(client: SpringToolClient, assertion: str) -> list[BaseTool]`（LangChain `@tool` 闭包），5 个工具：`search_products(keyword="", category_id=None, min_price=None, max_price=None, limit=5)`、`get_product_detail(product_id)`、`list_my_orders(status=None, page=1, page_size=5)`、`get_my_order_detail(order_number)`、`get_after_sale_policy()`；**不暴露 userId/assertion 参数**；成功返回 `json.dumps(result, ensure_ascii=False)`；`ToolError` 返回 `json.dumps({"error": code, "message": ...}, ensure_ascii=False)`（让模型礼貌告知失败）。

- [ ] **Step 1: 写失败测试**

`tests/test_spring_client.py`（`pytest` + `pytest-asyncio`，`httpx.MockTransport`）：
- 调 `search_products("a1", keyword="手机", limit=5)`：断言请求 URL `/internal/agent/tools/products/search`、headers 含 `X-Internal-Token` 与 `X-Agent-Assertion: a1`、body 含 `keyword`/`limit`，不含 `userId`。
- 401 → 抛 `ToolAuthError`；500 → `ToolError`；超时 → `ToolError`。
- `list_orders`、`get_order_detail`、`get_after_sale_policy` 路径与参数正确。

`tests/test_tools.py`：
- 用 fake `SpringToolClient` 记录调用参数；`build_tools(fake, "assert-1")` 返回 5 个工具；获取每个工具的 `args_schema`/name，确认没有 `userId`、没有 `assertion` 入参。
- 调用工具 `search_products(keyword="手机")` → fake 收到 `assertion="assert-1"`、`keyword="手机"`；返回字符串为合法 JSON。
- fake 抛 `ToolAuthError` → 工具返回包含 `AGENT_AUTH_EXPIRED` 的 JSON，不抛异常。

- [ ] **Step 2: 创建环境并运行测试确认失败**

```bash
cd agent-service
python -m venv .venv
. .venv/bin/activate        # Windows Git Bash 用 source .venv/Scripts/activate
pip install -r requirements.txt
pytest tests/test_spring_client.py tests/test_tools.py -v
```
Expected: 失败（模块/函数不存在）。

`requirements.txt` 至少包含：
```
fastapi
uvicorn[standard]
langgraph
langchain-openai
langchain-core
httpx
pydantic-settings
pytest
pytest-asyncio
```
（如需精确版本，以本机 `pip freeze` 为准并写入提交；不要凭空锁定未验证版本。）

- [ ] **Step 3: 实现**

实现上述配置、schema、client、tools；`agent-service/.env.example` 列出所有环境变量（值为占位符，无真实密钥）。

- [ ] **Step 4: 运行测试确认通过**

Run: `pytest tests/test_spring_client.py tests/test_tools.py -v`
Expected: 全部 PASS。

- [ ] **Step 5: 提交**

```bash
git add agent-service
git commit -m "feat(agent): add python agent service base and spring tool client"
```

---

### Task 8: Python LangGraph ReAct、提示词与 FastAPI `/chat` SSE

**Files:**
- Create: `agent-service/app/llm.py`, `app/prompts.py`, `app/graph.py`, `app/main.py`, `agent-service/Dockerfile`, `agent-service/.dockerignore`
- Test: `agent-service/tests/test_graph.py`, `agent-service/tests/test_chat_api.py`

**Interfaces:**
- `app/llm.py`：`def build_llm(settings: Settings) -> ChatOpenAI`：`ChatOpenAI(base_url=f"{settings.SILICONFLOW_BASE_URL}/v1", api_key=settings.SILICONFLOW_API_KEY, model=settings.SILICONFLOW_MODEL, timeout=settings.SILICONFLOW_TIMEOUT, temperature=0)`（SiliconFlow OpenAI 兼容端点；若 base 已含 `/v1` 则直接使用）。
- `app/prompts.py`：`SYSTEM_PROMPT`（中文），明确：只依据工具结果回答；不得编造订单/价格/库存/物流/政策；无证据/工具失败时拒答并引导；不执行下单/取消/退款/改地址/查他人订单；不泄露内部信息；简洁分点。
- `app/graph.py`：`class AgentRunner`：
  - `__init__(self, llm, settings: Settings)`（或 `build_runner(settings)`）
  - `async def stream(self, request: ChatRequest, assertion: str) -> AsyncIterator[dict]`：用 LangGraph（`StateGraph` 或 `create_react_agent`）实现 ReAct：
    - 构造 `history` + user message；调用带 tools 的 LLM。
    - 有 `tool_calls` → 执行工具（`build_tools(SpringToolClient(...), assertion)`），把工具结果回填；最多 `settings.AGENT_MAX_TOOL_TURNS` 轮；每次工具结果产生 `card` 事件（`cardType` 按工具：`search_products → product_list`，`get_product_detail → product`，`list_my_orders → order_list`，`get_my_order_detail → order`；售后政策只作为 token/文本，或 `card` 可选）。
    - 无 `tool_calls` → 流式产出 `token` 事件（`yield event_token(chunk)`），结束 `yield event_done(message_id)`。
    - 工具错误 → 将错误信息作为 ToolMessage 回填给模型继续；若最终无有效结果，模型按提示拒答；LLM 异常 → `yield event_error("LLM_FAILED", "...")`。
    - 任何情况下不得在事件中输出 assertion/内部 token。
  - `close()`/资源清理按需。
- `app/main.py`：
  - `app = FastAPI()`
  - `GET /health` → `{"status": "ok"}`
  - `POST /chat`：
    - 校验 `X-Internal-Token` == `settings.AGENT_INTERNAL_TOKEN`（缺失/不等 → 401）；
    - 读取 `X-Agent-Assertion`，缺失 → 401；
    - 解析 `ChatRequest`；空 message/超长 → 400；
    - 返回 `StreamingResponse`（`media_type="text/event-stream"`），逐事件写 `data: {json.dumps(event, ensure_ascii=False)}\n\n`；异常 → 输出 `error` 事件。
  - 允许测试通过依赖注入替换 `AgentRunner`（如 `app.state.runner` 或 `create_app(settings, runner)` 工厂）。

- [ ] **Step 1: 写失败测试**

`tests/test_graph.py`（用 fake LLM/tool client 或 monkeypatch `build_llm`）：
- 无工具调用：fake LLM 直接返回文本 → 事件序列含 `token` 和 `done`，不含 `card`。
- 有工具调用：fake LLM 首次返回 `tool_calls`（`search_products`），fake 工具返回商品 JSON → 事件含 `card`（`cardType="product_list"` 且 data 为商品结果）随后 `token` + `done`。
- 工具认证失败：fake 客户端抛 `ToolAuthError` → 不泄露数据；模型收到错误 ToolMessage 后返回拒答/引导文本；不得出现编造订单。
- 超过最大轮数：连续 tool_calls 超过 `max_tool_turns` → 停止并输出错误/引导事件，不无限循环。
- 工具结果中不包含 `userId` 参数：`build_tools` 的 schema 检查（可在 Task 7 已测）。

`tests/test_chat_api.py`（FastAPI `TestClient` / `httpx.AsyncClient`）：
- `GET /health` → 200。
- `POST /chat` 无 `X-Internal-Token` → 401；有无 token 但无断言 → 401。
- 合法请求 + fake runner（yield token/card/done）→ 200，`content-type: text/event-stream`，逐行 `data: {...}` 可解析且顺序正确。
- runner 抛异常 → 流中包含 `{"type":"error","code":"LLM_FAILED",...}`。

`SYSTEM_PROMPT` 断言测试：包含“只依据工具结果”“不得编造”“无法查询时”“不得下单/退款/查询他人订单”等关键词（中文断言）。

- [ ] **Step 2: 运行测试确认失败**

Run: `pytest tests/test_graph.py tests/test_chat_api.py -v`
Expected: 失败。

- [ ] **Step 3: 实现**

- 选择 LangGraph 的稳定 API 并锁定依赖版本（本机验证通过后写入 `requirements.txt`）；保证 `graph.py` 中工具事件与 SSE 契约一致。
- `Dockerfile`：基于 `python:3.12-slim`；`WORKDIR /app`；复制 `requirements.txt` 并 `pip install --no-cache-dir`；复制 `app/`；非 root 用户（可选但推荐）；`EXPOSE 8000`；`CMD ["uvicorn","app.main:app","--host","0.0.0.0","--port","8000"]`。
- `.dockerignore` 排除 `.venv`、`tests`、`__pycache__`、`.env`。

- [ ] **Step 4: 运行测试确认通过**

Run: `pytest tests/test_graph.py tests/test_chat_api.py -v`
Expected: 全部 PASS。

- [ ] **Step 5: 提交**

```bash
git add agent-service
git commit -m "feat(agent): add langgraph react runner and chat sse api"
```

---

### Task 9: 小程序聊天页与 WebSocket 客户端

**Files:**
- Create:
  - `project-rjwm-weixin-uniapp-develop-wsy/utils/agentSocket.js`
  - `project-rjwm-weixin-uniapp-develop-wsy/pages/agentChat/index.vue`
  - `project-rjwm-weixin-uniapp-develop-wsy/tests/agent-chat.test.cjs`
- Modify:
  - `project-rjwm-weixin-uniapp-develop-wsy/pages.json`（注册 `pages/agentChat/index`）
  - `project-rjwm-weixin-uniapp-develop-wsy/pages/api/api.js`（`getAgentTicket`、`clearAgentConversation`）
  - `project-rjwm-weixin-uniapp-develop-wsy/pages/my/my.vue`（增加“AI 导购”入口跳转）

**Interfaces:**
- `utils/agentSocket.js` 导出纯函数（可在 Node 测试）：
  - `buildAgentWsUrl(baseUrl: string, ticket: string): string`：`http→ws`、`https→wss`，拼 `/ws/agent?ticket=`（URL 编码）。
  - `parseAgentFrame(raw: string): object | null`：解析 JSON，校验 `type` 白名单（`token|card|done|error|pong`），非法返回 null。
  - `reduceAgentFrame(state, frame)`：把 `token` 追加到 `assistantText`、`card` 加入 `cards`、`done` 结束 loading/保存、`error` 设置 `error`；不修改输入 state（返回新对象）。
- `pages/api/api.js`：
  - `export const getAgentTicket = () => request({ url: '/user/agent/ticket', method: 'POST' })`
  - `export const clearAgentConversation = (conversationId='default') => request({ url: `/user/agent/conversations/${conversationId}/clear`, method: 'POST' })`
- `pages/agentChat/index.vue`：
  - 页面 data：`messages`（含 role/text/cards）、`input`、`loading`、`connected`、`conversationId: 'default'`。
  - 进入页面：`getAgentTicket()` → 取 `res.data.ticket` → `uni.connectSocket({ url: buildAgentWsUrl(baseUrl, ticket) })`；监听 `onSocketOpen`/`onSocketMessage`/`onSocketError`/`onSocketClose`。
  - 发送：`uni.sendSocketMessage({ data: JSON.stringify({type:'chat', conversationId:'default', message: input}) })`；发送后禁用重复发送（loading）。
  - 收到帧：`token` 追加到当前助手消息；`card` 渲染简单卡片（商品/订单关键字段，不展示敏感字段）；`done` 结束 loading；`error` 显示提示。
  - 清空按钮：先调 `clearAgentConversation('default')`（或发送 `{"type":"clear","conversationId":"default"}`），清空本地消息列表。
  - 离开页面关闭 socket（`uni.closeSocket`），清理回调。
- `pages/my/my.vue`：增加一个“AI 导购”按钮，点击 `uni.navigateTo({ url: '/pages/agentChat/index' })`（按现有样式；不破坏已有页面）。
- 测试 `tests/agent-chat.test.cjs`（`node --test` 风格，参考 `tests/sku-flow.test.cjs`）：
  - `buildAgentWsUrl('https://x.com','t1')` → `wss://x.com/ws/agent?ticket=t1`；`http://localhost:8080` → `ws://localhost:8080/ws/agent?ticket=t1`。
  - `parseAgentFrame` 合法/非法/未知 type。
  - `reduceAgentFrame`：token 累积、card 追加、done/error 状态；不清空已有消息。

- [ ] **Step 1: 写失败测试**

Run: `node --test project-rjwm-weixin-uniapp-develop-wsy/tests/agent-chat.test.cjs`
Expected: 失败（文件/函数不存在）。

- [ ] **Step 2: 实现**

实现 `utils/agentSocket.js`、API 函数、页面与入口；注意微信小程序 `uni.connectSocket` 的自定义 header 不可用，因此通过 ticket 查询参数认证；页面卸载调用 `uni.closeSocket`。
不要提交 `pages/agentChat` 的样式到全局；沿用现有页面样式类。

- [ ] **Step 3: 运行测试确认通过**

Run: `node --test project-rjwm-weixin-uniapp-develop-wsy/tests/agent-chat.test.cjs`
Expected: 全部 PASS。

- [ ] **Step 4: 提交**

```bash
git add project-rjwm-weixin-uniapp-develop-wsy
git commit -m "feat(miniapp): add agent chat page and websocket client"
```

---

### Task 10: 配置、Compose、CI、文档与 M1 验收

**Files:**
- Modify: `sky-take-out/compose.yml`
- Modify: `sky-take-out/.env.example`
- Modify: `sky-take-out/sky-server/src/main/resources/application.yml`（若 Task 3 未加全字段，补齐）
- Modify: `.github/workflows/backend-ci.yml`
- Modify: `README.md`、`sky-take-out/README.md`（如有）
- Test/验证：本地命令 + Compose 配置校验

- [ ] **Step 1: 配置与 Compose**

- `sky-take-out/compose.yml` 的 `services` 增加：
  ```yaml
  agent-service:
    build:
      context: ../agent-service
    environment:
      SILICONFLOW_API_KEY: ${SILICONFLOW_API_KEY:-}
      SILICONFLOW_BASE_URL: ${SILICONFLOW_BASE_URL:-https://api.siliconflow.cn}
      SILICONFLOW_MODEL: ${SILICONFLOW_MODEL:-deepseek-ai/DeepSeek-V3}
      SILICONFLOW_TIMEOUT: ${SILICONFLOW_TIMEOUT:-60}
      SPRING_BASE_URL: http://app:8080
      AGENT_INTERNAL_TOKEN: ${AGENT_INTERNAL_TOKEN:?AGENT_INTERNAL_TOKEN is required}
      AGENT_HOST: 0.0.0.0
      AGENT_PORT: "8000"
      AGENT_MAX_TOOL_TURNS: ${AGENT_MAX_TOOL_TURNS:-5}
    depends_on:
      app:
        condition: service_healthy
    healthcheck:
      test: ["CMD-SHELL", "python -c \"import urllib.request; urllib.request.urlopen('http://localhost:8000/health')\""]
      interval: 10s
      timeout: 3s
      retries: 12
      start_period: 20s
    restart: unless-stopped
  ```
  （注意：不写 `ports`，仅 Compose 内网访问；build context 以 `agent-service` 实际位置为准；若 compose 在 `sky-take-out/`，则 `context: ../agent-service`。）
- `app` 服务 `environment` 增加：
  `SPRING_AGENT_PYTHON_BASE_URL: http://agent-service:8000`、
  `SPRING_AGENT_INTERNAL_TOKEN: ${AGENT_INTERNAL_TOKEN:?AGENT_INTERNAL_TOKEN is required}`、
  `SPRING_AGENT_ASSERTION_SECRET: ${AGENT_ASSERTION_SECRET:?AGENT_ASSERTION_SECRET is required}`、
  `SPRING_AGENT_ASSERTION_TTL: ${SKY_AGENT_ASSERTION_TTL:-PT5M}`、
  `SPRING_AGENT_TICKET_TTL: ${SKY_AGENT_TICKET_TTL:-PT30S}`、
  `SPRING_AGENT_MAX_HISTORY_MESSAGES: ${SKY_AGENT_MAX_HISTORY_MESSAGES:-20}`、
  `SPRING_AGENT_MAX_TOOL_TURNS: ${SKY_AGENT_MAX_TOOL_TURNS:-5}`。
- `sky-take-out/.env.example` 与 `agent-service/.env.example` 增加占位变量（无真实值）。
- `application.yml` 的 `sky.agent` 配置与 Task 3 对齐。

- [ ] **Step 2: CI 增加 Python 测试**

在 `.github/workflows/backend-ci.yml` 的 `jobs` 下增加（保留现有 `verify` job）：
```yaml
  agent-service:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-python@v5
        with:
          python-version: '3.12'
          cache: pip
          cache-dependency-path: agent-service/requirements.txt
      - name: Install and test agent service
        working-directory: agent-service
        run: |
          pip install -r requirements.txt
          pytest -q
```
（若仓库分支/触发条件需要，沿用现有 `on` 配置；不要把真实密钥写入 CI；测试均使用 mock。）

- [ ] **Step 3: 文档更新**

- `README.md` 增加“智能导购 Agent（M1）”小节：架构一句话、启动步骤（Maven/Docker、Python venv、Compose）、环境变量列表（占位）、调试入口、已知限制（只读/无物流/无售后工单）。
- 可补充 `sky-take-out/README.md` 对应命令；不要写入任何个人路径/凭据。

- [ ] **Step 4: 本地验证**

1. 启动 Docker Desktop（Testcontainers 需要）。
2. 后端全量测试：
   ```bash
   mvn -B -f sky-take-out/pom.xml verify
   ```
   Expected: BUILD SUCCESS（含 `ModuleBoundaryTest`、订单/商品/agent 测试）。
3. Python 测试：
   ```bash
   cd agent-service && pytest -q
   ```
   Expected: 全部 PASS。
4. Compose 配置校验（不实际起容器）：
   ```bash
   docker compose -f sky-take-out/compose.yml config
   ```
   Expected: 输出有效 YAML，`agent-service` 服务存在且无 `ports`。
5. 手动验收（有 API Key 时）：按设计文档 7.1 的 5 个场景验证；无 Key 时至少验证 `/health`、无断言 401、小程序 WS 连接/错误提示。

- [ ] **Step 5: 提交**

```bash
git add sky-take-out/compose.yml sky-take-out/.env.example sky-take-out/sky-server/src/main/resources/application.yml .github/workflows/backend-ci.yml README.md sky-take-out/README.md
git commit -m "chore(agent): wire compose, ci and docs for m1"
```

---

## 自检（写完计划后逐项核对）

- **规格覆盖**：设计文档 6.2 断言/越权 → Task 1/3/4/6；6.3 接口 → Task 4/8；6.4 工具/prompt → Task 7/8；6.5 会话/WS → Task 5/6/9；6.6 防幻觉/测试 → Task 8/10；6.8 目录/ArchUnit → Task 3；6.9 部署 → Task 10。
- **类型/命名一致**：`AgentAssertionService.mint/verify`、`AgentConversationStore.load/append/clear`、`AgentServiceClient.streamChat`、`AgentChatGateway.handleChat`、`AgentTicketService.issue/consume` 在后续任务中保持一致。
- **Review Focus 覆盖**：Order null userId（Task 1）；断言篡改/过期（Task 3）；无工具/工具失败（Task 8）；脱敏字段（Task 4）；userId 参数/越权订单（Task 4/7）。
- **比例**：本计划是 M1 的任务/接口/测试清单，不包含完整实现代码；实现细节留给执行者。

## 执行说明

- **先审查方案**：第一个任务是重新审查本设计文档与 M1 计划（对照真实代码、架构约束、越权/脱敏/接口一致性），输出审查发现与修改建议，等用户确认后再进入编码；审查阶段可对本计划的既定决策提出异议或更简单的替代方案。
- **先调用技能**：实现前先加载 `superpowers:test-driven-development`；执行方式使用 `superpowers:subagent-driven-development`（推荐）或 `superpowers:executing-plans`。若环境同时提供 `opsx:*` / `spec-dev-bridge` 技能，可在不改变本计划工件的前提下配合使用；技能不在 Skill 列表中时直接读取本机技能文件并遵守同样规则，不要为此安装或改配置。
- 本计划分 10 个任务，任务间按顺序依赖（Task 1/2 是领域前置；Task 3 是 agent 基础；Task 4 依赖 1/2/3；Task 5/6 依赖 3；Task 7/8 可与 4–6 并行开发但需以设计契约为准；Task 9 依赖 5/6；Task 10 收尾）。
- 每个任务结束提交一次，使用 Conventional Commits；`feat(agent)` / `feat(order)` / `feat(product)` / `feat(miniapp)` / `chore(agent)`。
- 如本机没有 SiliconFlow API Key，所有自动化测试使用 mock，不阻塞开发；联调时再配置环境变量。
- 如 Docker 未运行，`mvn verify` 的 Testcontainers 集成测试会失败；请先启动 Docker Desktop。仅 docs 提交可用 `git push --no-verify`，代码任务不得跳过测试。
- TDD 铁律：没有先失败过的测试，就不写生产代码；测试通过后仍要跑项目全量测试（`mvn -B -f sky-take-out/pom.xml verify` / `pytest`），并报告任何失败。
