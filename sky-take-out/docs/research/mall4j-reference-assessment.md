# Mall4j 借鉴清单

核对日期：2026-10-14。依据 Mall4j 开源仓库可见源码及本项目当前工作区。远端引用指向 master，后续可能变化；研究阶段没有运行 Mall4j；下表记录改造前现状，实施进度见文末及验证记录。

## 建议借鉴的三项

| 顺序 | Mall4j 的做法 | 本项目当前实现 | 最小落地方向 |
| --- | --- | --- | --- |
| 1 | 购物车提供失效商品查询与清理接口 | 下单会拒绝失效商品，但购物车列表主要返回商品和现价，缺少明确的可购买状态和原因 | 返回商品下架、删除、库存不足等原因；用户能移除失效项并继续结算有效项 |
| 2 | 下单分为 confirm 和 submit，确认阶段由服务端形成结算数据 | submit 已按当前商品价格重新计算金额，并拒绝前端金额不一致；尚未提供独立的结算预览接口 | 预览所选购物车项、当前单价、数量和总额；提交再次核验价格和库存。单店场景不引入按店铺拆单 |
| 3 | SKU 具有独立 ID、规格组合、价格、库存与启用状态 | ProductSpec 有规格价和规格库存，但购物车只保存 productId/specInfo；提交按 Product.price 计价，库存路径按商品处理 | 如果不同颜色、容量需要独立定价和备货，以 skuId 贯穿规格选择、购物车、订单明细、库存扣减和返还 |

推荐先完善购物车与结算体验，再实施跨数据库、接口和前端的 SKU 改造。SKU 改造前应明确“颜色＋容量”是否是一件独立销售单品；只用于介绍的参数继续作为展示属性。

## 具体证据

- Mall4j [ShopCartController](https://github.com/gz-yami/mall4j/blob/master/yami-shop-api/src/main/java/com/yami/shop/api/controller/ShopCartController.java)：changeItem 使用 skuId；expiryProdList、cleanExpiryProdList 提供失效商品操作；totalPay 计算所选项金额。
- Mall4j [OrderController](https://github.com/gz-yami/mall4j/blob/master/yami-shop-api/src/main/java/com/yami/shop/api/controller/OrderController.java)：confirm 组装结算信息，submit 提交确认后的订单。
- Mall4j [Sku](https://github.com/gz-yami/mall4j/blob/master/yami-shop-bean/src/main/java/com/yami/shop/bean/model/Sku.java)：skuId、prodId、properties、price、stocks、status 构成销售单品模型。
- 本项目 `sky-pojo/src/main/java/com/sky/entity/ProductSpec.java`：已有 specPrice/specStock 字段；`ShoppingCart.java` 使用 productId/specInfo，没有 skuId。
- 本项目 `sky-server/src/main/java/com/sky/order/internal/application/OrderServiceImpl.java:91`：submit 读取购物车，按商品现价计算金额，创建明细、扣库存、清购物车；第 170 行创建明细时仍使用商品价格。
- 本项目 `sky-server/src/main/resources/mapper/ShoppingCartMapper.xml`：列表关联商品当前价格；这项能力已存在，不能算作新增改造。

## 验收条件

1. **购物车状态**：商品下架、删除或缺货后，刷新能看到具体原因；无效项无法结算；购物车归属校验继续生效；移除无效项后有效项仍能下单。
2. **结算预览**：金额完全由服务端计算；预览之后涨价或缺货，提交能拒绝并提示重新确认；提交只消费所选购物车项；重复提交不会重复扣库存。
3. **SKU 闭环**：同款商品两个规格组合能分别定价和备货；相同 SKU 合并购物车，不同 SKU 分开；订单保存成交价格及规格快照；取消、超时按原 SKU 返还库存；最后一件 SKU 的并发购买只有一个成功。

SKU 迁移还需要覆盖已有商品、购物车和历史订单。没有规格的商品可映射为默认 SKU；历史订单保留成交快照，迁移前核对实际数据，不能仅凭空库测试宣称升级通过。

## 本项目的实现取舍

- 金额继续使用 BigDecimal。Mall4j 的 Sku.price 使用 Double，不适合直接照搬字段类型。
- 保持现有模块化单体和跨域 API 边界，业务规则放在应用服务中。
- 结算预览本身不预留库存，最终提交继续在事务中核验并扣减；不要把缓存的预览结果当成库存承诺。
- 延续已有订单状态条件更新、库存幂等和各自的消息处理路径。当前下单超时消息仍通过 RabbitTemplate 直接发布；不能将其表述为与订单原子提交的 Outbox。Mall4j 的应用内事件与持久化异步消息职责不同，借鉴业务流程时分别评估。
- 本项目订单状态包含待取货。后续后台操作应按实际门店自提流程设计，不能直接套用商城的快递发货、收货状态。

## 来源及边界

[Mall4j 仓库说明](https://github.com/gz-yami/mall4j#readme)将开源版定位为单商户 B2C；多商户、SaaS、跨境等属于其他版本。本清单研究业务模型与交互，没有引入其源码。仓库声明使用 AGPLv3；若后续直接复用源码，需要按其许可处理。

实施进度（2026-10-16）：三项功能均已实现。全部独立任务审查、整条链路审查及两项 P2 的统一修复复核已完成，无遗留 Critical/Important。最终源码5d104e3：后端282单元+92集成通过；前端未受最终修复影响，管理端27组件测试与生产构建、小程序55行为/渲染测试和4模板编译通过。完整证据及未验收边界见 openspec/changes/mall4j-cart-checkout/verification.md 与 openspec/changes/mall4j-sku/verification.md、coverage.md。用户选择本地合并后，代码已快进合入原目录的 codex/enterprise-project-hardening；合并后复验282单元+92集成、管理端27项与构建、小程序55项、7模板及两份规格均通过。未推送或发布，原有未提交改动保留。


独立复查修复（2026-10-16）：7ffa538修复旧重复购物车行加减定位及双空历史订单关闭；原独立审查者复核均关闭，无新增问题。完整293单元+96集成、小程序56项、管理端27项及直接Vue CLI构建通过；当前依赖.bin启动器缺失仍存在。合并后复验及未验收边界见SKU验证记录。
