# 19 客户分层权益（白金/金/普）差异化返现——架构设计

> 状态：开发实现设计（develop 节点，v1.1）：已按本文件实现并附验证结果；业务参数仍待确认
> 关联需求：`docs/requirements/REQ-6d8522e0-customer-tier-cashback.md`（PRD v0.1.1）
> 基线：`docs/design/17-premium-cashback-campaign.md`、ADR-013（已接受 2026-10-26）、ADR-009（历史集成方案）、ADR-007（演示环境鉴权）

## 1. 目标与约束

### 1.1 设计目标

1. 在既有营销能力上表达“白金卡 / 金卡 / 普卡差异化返现”，不新建营销上下文。
2. 在客户“活动中心 / 我的奖励”展示活动适用等级标签，在账户/卡片详情展示客户等级徽章。
3. 管理员活动表单把等级配置改为下拉框，同时兼容存量多等级活动。
4. 不改变返现计算、入账、幂等与账务边界；不引入消息中间件与新服务。
5. 标签/徽章数据随既有查询返回，不增加前端串行请求。

### 1.2 设计约束

- 复用 `campaign.eligible_product_codes`（逗号分隔）与单活动单费率，不新增表列。
- 等级来源限定为 `account.product_code`（`CLASSIC` / `GOLD` / `PLATINUM`），不引入客户等级主数据。
- 变更必须向后兼容：旧响应缺字段时前端不报错；多值编码可正常展示。
- 金额 `BigDecimal` / `numeric(14,2)`，费率 `numeric(8,6)`，舍入 HALF_UP 2 位。
- 演示环境无接口级强制鉴权（ADR-007），生产化前由网关统一鉴权。

## 2. 现状基线（已核验）

| 维度 | 现状 | 证据 |
|------|------|------|
| 活动模型 | `Campaign` 含 `code`、`eligibleProductCodes`（CSV）、`cashbackRate`、单笔/客户上限、预算、`enrollmentRequired`、状态机 | `services/marketing-service/.../domain/model/Campaign.java` |
| 返现计算 | `min(金额×费率, 单笔上限, 客户剩余, 预算剩余)`，2 位 HALF_UP | `RewardCalculator.java` |
| 评估与去重 | 仅评估 ACTIVE；`(campaignId, transactionId)` 唯一；预算创建 PENDING 时预占 | `RewardService.java`、设计 17 号 PC-08/PC-09 |
| 贷记 | `POST /accounts/{id}/credits`，`creditId=rewardId` 幂等，余额可为负 | `AccountClient.java`、ADR-013 决策 3 |
| 资格视图 | `EligibilityView` 仅含活动字段与 eligible/enrolled，**不含** `eligibleProductCodes` | `EligibilityView.java` |
| 奖励视图 | `RewardView` 含 `campaignCode`，**不含**等级编码 | `RewardView.java`、`RewardService.campaignCodes` |
| 等级数据 | `account.product_code`，产品表含 `CLASSIC`/`GOLD`/`PLATINUM` 与名称 | `V4__account_product_and_hold.sql` |
| 账户详情 | 已展示 `position.productCode` 与产品名称 | `app.js` `pageAccounts`（约 475–600 行） |
| 卡片详情 | 仅展示卡片字段，不含产品编码；可按 `card.accountId` 取账户 | `app.js` `pageCardDetail`（约 775–820 行） |
| 客户页 | `#/premium-offers`：查询区 + “可参与活动” + “我的返现”两个区块 | `app.js` `pagePremiumOffers`（约 5960–6156 行） |
| 管理页 | `#/premium-campaigns`：等级为三个复选框（`PLATINUM`/`GOLD`/`CLASSIC`），提交为数组 | `app.js` 约 6181–6189、6373–6389 行 |
| 演示账户 | 白金 `00000000006`（额度 8000）、金卡 `00000000002`（6130）、普卡 `00000000001`（2020）；`00000000007` 停用 | `V2__account_seed.sql` + V4 映射规则 |

## 3. 方案比较

| 方案 | 描述 | 优点 | 缺点 | 结论 |
|------|------|------|------|------|
| A：分级活动（推荐） | 每个等级一个活动，活动费率/上限按等级配置；复用 `eligibleProductCodes` 与既有计算 | 零表结构变更；风险最低；与“在现有营销能力上增加”一致；可独立发布/暂停/预算 | 同一活动内无法表达三档费率；活动数量增加（3 个） | **采用** |
| B：单活动三档费率 | `campaign_tier_rate` 表或 JSON 字段，按账户等级取费率 | 一个活动管理三档，配置集中 | 需要迁移、评估逻辑与预算口径改造；上限/预算归属需重新定义；风险高 | 本期不实现；若 12.3-3/12.3-9 确认需要，作为下一阶段 |
| C：客户等级服务 | 新建客户等级主数据与权益中心 | 长期可扩展 | 超出本期范围；与 ADR-013 精简营销上下文冲突 | 不采用 |

**决策**：采用方案 A。等级差异由活动配置表达，返现计算、去重、预算与入账完全复用；方案 B 的演进路径保留在 §9。

## 4. 组件与数据流

```text
web-ui (app.js)
  ├─ GET /api/v1/eligibilities  ──► marketing-service EnrollmentService ──► account-service credit-position (productCode)
  │        └─ 响应 + eligibleProductCodes ──► 活动卡片等级标签
  ├─ GET /api/v1/rewards        ──► marketing-service RewardService ──► campaign (批量取编码数组)
  │        └─ 响应 + eligibleProductCodes ──► 返现记录等级标签
  ├─ GET /api/v1/accounts/{id}/credit-position ──► 账户详情等级徽章
  └─ GET /api/v1/accounts/{id} (卡片详情按 accountId) ──► 卡片详情等级徽章

transaction-service ──(入账后 best-effort)──► POST /api/v1/reward-evaluations
                                                   └─ 遍历 ACTIVE 活动：等级/期间/报名/金额 → 计算 → PENDING → 贷记
account-service ◄── POST /accounts/{id}/credits (creditId 幂等) ── marketing-service
```

要点：

- 等级标签是**活动属性**，不是客户属性；同一活动对所有客户展示同一标签，资格另由 `eligible` 表达。
- 等级徽章是**账户属性**；卡片详情通过 `accountId` 间接取得，避免卡片服务与账户服务字段重复。
- 没有新增跨服务调用；卡片详情新增的账户查询发生在 web-ui 侧，已有代理与接口。

## 5. 接口设计

### 5.1 `GET /api/v1/eligibilities`

响应项新增字段（追加，不改变既有字段顺序语义）：

```json
{
  "campaignId": "…",
  "code": "GOLD_TIER_CASHBACK",
  "name": "金卡分层返现",
  "description": "…",
  "startDate": "2026-12-01",
  "endDate": "2027-02-28",
  "durationMonths": 3,
  "eligible": true,
  "enrolled": false,
  "enrollmentRequired": true,
  "eligibleProductCodes": ["GOLD"],
  "rewardSummary": "消费满 50.00 返 1%，单笔上限 30.00，客户累计上限 300.00"
}
```

实现：`EligibilityView` 增加 `List<String> eligibleProductCodes`；`EligibilityView.of` 使用 `campaign.productCodes()` 填充。`EnrollmentService` 无需新增依赖。

### 5.2 `GET /api/v1/rewards`

响应项新增字段：

```json
{
  "rewardId": "…",
  "campaignId": "…",
  "campaignCode": "PLATINUM_TIER_CASHBACK",
  "eligibleProductCodes": ["PLATINUM"],
  "transactionId": "…",
  "transactionAmount": 1000.00,
  "cashbackAmount": 15.00,
  "status": "GRANTED",
  "createdAt": "2026-12-07T10:00:00",
  "grantedAt": "2026-12-07T10:00:01"
}
```

实现：`RewardView` 增加 `List<String> eligibleProductCodes`；`RewardService` 把现有 `Map<String,String> campaignCodes` 扩展为 `Map<String,Campaign>`（或新增 `Map<String,List<String>>`），逐页批量解析，保持 O(活动数) 查询。

### 5.3 创建活动（不变）

请求仍为既有 `eligibleProductCodes: string[]`；前端下拉框提交单元素数组：

```json
{
  "code": "GOLD_TIER_CASHBACK",
  "name": "金卡分层返现",
  "startDate": "2026-12-01",
  "durationMonths": 3,
  "eligibleProductCodes": ["GOLD"],
  "minTransactionAmount": 50.00,
  "cashbackRate": 0.01,
  "maxCashbackPerTransaction": 30.00,
  "maxCashbackPerCustomer": 300.00,
  "budget": 50000.00,
  "enrollmentRequired": true
}
```

后端不新增字段、不改校验；`Campaign` 已对大写、去重、非空、总长 255 做归一与校验。

### 5.4 账户与卡片

- 账户详情继续使用 `GET /api/v1/accounts/{accountId}/credit-position` 的 `productCode`。
- 卡片详情使用卡片记录的 `accountId` 调用 `GET /api/v1/accounts/{accountId}`（响应含 `productCode`），失败仅降级徽章，不影响卡片主体。
- 不修改 card-service 契约与表结构。

## 6. 前端设计

### 6.1 等级字典

```js
const CUSTOMER_TIERS = {
    PLATINUM: { label: '白金卡', tone: 'premium', order: 0 },
    GOLD:     { label: '金卡',   tone: 'gold',    order: 1 },
    CLASSIC:  { label: '普卡',   tone: 'standard', order: 2 }
};
```

- 归一：`String(code || '').trim().toUpperCase()`。
- 未知编码：`{ label: 原编码, tone: 'neutral', order: 99 }`。
- 排序：按 `order`，未知排末尾；去重。
- 多值折叠：超过 3 个时展示前 3 个 + `+N`（BR-TIER-07）。

### 6.2 组件

| 组件 | 位置 | 行为 |
|------|------|------|
| `tierBadges(codes)` | 活动卡片、我的返现行 | 输出 `<span class="badge tier-…">` 列表；空数组返回空串 |
| `tierBadge(code)` | 账户/卡片详情 | 单个徽章；未知编码展示原编码 |
| 下拉框 | `#/premium-campaigns` 表单 | `<select name="eligibleLevel">`，选项来自 `CUSTOMER_TIERS`；提交包装为 `eligibleProductCodes: [value]`；默认 `PLATINUM` |

- 文案全部经 `esc()` 转义；徽章使用文本 + 颜色，不仅靠颜色区分（无障碍）。
- `i18n.js` 增加“白金卡 / 金卡 / 普卡 / 等级未知”词条，避免中英混排。
- 现有 `CAMPAIGN_PRODUCT_CODES` 常量保留用于活动列表多标签渲染；表单改为引用 `CUSTOMER_TIERS`。

### 6.3 页面改造点

| 文件/函数 | 改造 |
|-----------|------|
| `app.js` `pagePremiumOffers` | 活动行标题后插入 `tierBadges(campaign.eligibleProductCodes)`；返现行同样插入 |
| `app.js` `pagePremiumCampaigns` | 复选组替换为下拉框；提交时包装数组；列表行展示 `tierBadges` |
| `app.js` `pageAccounts` | 产品编码旁插入 `tierBadge(position.productCode)`；产品区展示等级名称 |
| `app.js` `pageCardDetail` | 并行请求 `GET /accounts/{accountId}`，缓存/局部失败降级；展示 `tierBadge(productCode)` |
| `i18n.js` | 新增等级词条与“等级未知” |

## 7. 数据与兼容

- **无迁移**：不新增表/列；`campaign.eligible_product_codes` 已存在。
- **存量活动**：多值编码在列表与详情中展示多标签；新建活动 UI 单选，但后端仍接受多值，保证旧数据与 API 客户端不被破坏。
- **未知编码**：不阻断展示；无资格判定变化（未知编码本来就不会与账户产品编码匹配）。
- **空值/缺失**：字段缺失视为空数组；不渲染标签。
- **响应兼容**：仅追加字段；既有消费者忽略新字段即可。
- **数据一致性**：标签来自活动配置，不随客户变化；资格与标签可能不一致（例如金卡客户看到白金活动标签但资格为 false），这是预期设计，页面同时展示“不符合资格”。

## 8. 测试策略

| 层级 | 范围 | 方法 |
|------|------|------|
| 领域/应用单测 | `EligibilityView.of` 与 `RewardView.of` 新字段；`RewardService` 批量映射多活动、同活动多条奖励 | JUnit 5 + AssertJ |
| 控制器测试 | `GET /eligibilities`、`GET /rewards` 响应含 `eligibleProductCodes`；旧字段不变 | MockMvc |
| 前端静态 | `node --check app.js`、`node --check i18n.js` | 命令 |
| 前端行为 | 三等级标签、多值顺序、未知编码、缺失字段、卡片详情降级 | 页面走查/脚本化 DOM 断言（如现有测试方式） |
| 集成 | 创建三活动 → 发布 → 报名 → 三账户同金额评估 → 返现比例与上限 → 重复评估去重 | Compose 端到端 |
| 回归 | 既有 `PLATINUM_3M_CASHBACK` 活动、PENDING 重试、预算耗尽 | 既有测试套件 + 场景用例 |

## 9. 演进路径（方案 B）

若业务确认“一个活动内三档费率”：

1. 新增 `campaign_tier_rate(campaign_id, product_code, cashback_rate, max_per_transaction, max_per_customer)`。
2. 评估时按账户 `product_code` 取档；预算仍按活动维度预占，客户上限按活动维度累计（或按档位重新定义，需业务确认）。
3. 前端下拉框改为“等级档位维护”表格；活动详情展示三档。
4. 保留现有 `campaign.cashback_rate` 作为默认档，保证存量活动兼容。

该演进不影响本期的标签/徽章与下拉框改造。

## 10. 风险与回退

| 风险 | 影响 | 应对 |
|------|------|------|
| 等级口径被业务改为独立客户等级 | 标签/徽章取数需改 | 本期把取数封装为单一函数（前端 `tierOf`、后端 `EligibilityView` 填充点），变更集中 |
| 存量多值活动与单选 UI 冲突 | 运营误以为只能单档 | 列表明示“存量多等级”标签；文档与提示说明 |
| 卡片详情新增账户查询失败 | 徽章缺失 | 局部 try/catch 降级；不阻断卡片信息 |
| 奖励列表逐条查活动 | 性能退化 | 按页批量映射（`campaignMap` 已按活动去重） |
| 未知等级编码 | 展示不一致 | 中性样式 + 原编码；不抛异常 |
| 预算/上限并发 | 超发 | 沿用单实例保护；多实例前补行锁（ADR-013 已知风险） |

**回退**：本改造仅追加响应字段与展示层，不改表与计算。回退时移除前端标签/徽章与表单下拉框即可；后端新增字段可保留（向后兼容）。活动数据无需清理。

## 11. 待确认与设计边界

- 本文件同时作为 develop 节点的软件设计交付基线；接口评审与 ADR 变更仍按设计流程另行开展。
- 待确认事项与 PRD 12.3 一致，重点为：等级口径（12.3-1）、三档参数（12.3-2）、单选/多选（12.3-3）、页面命名（12.3-4）、退款（12.3-7）、叠加（12.3-9）、消费范围（12.3-13）、升降级（12.3-14）。
- 本设计不覆盖：客户等级主数据、等级升降级规则、单活动多档费率、跨实例并发控制、生产级网关鉴权。

## 12. 建议默认参数（演示候选，未确认）

| 等级 | 费率 | 单笔上限 | 客户累计上限 | 活动预算 | 最低消费 | 期限 | 报名 |
|------|------|---------|-------------|---------|---------|------|------|
| PLATINUM 白金卡 | 1.5% | 50.00 | 500.00 | 50000.00 | 50.00 | 3 个月 | 需要 |
| GOLD 金卡 | 1.0% | 30.00 | 300.00 | 50000.00 | 50.00 | 3 个月 | 需要 |
| CLASSIC 普卡 | 0.5% | 10.00 | 100.00 | 50000.00 | 50.00 | 3 个月 | 需要 |

上述数值为演示候选，**未登记为业务确认**；开发时应全部配置化，不得写死为业务规则。费率与上限最终取值以 PRD 12.3-2 的确认结果为准。

## 13. 实现映射与验证（v1.1 实际完成）

### 13.1 代码变更

| 变更点 | 文件 | 实现要点 |
|--------|------|---------|
| 资格视图新增等级编码 | `services/marketing-service/.../application/EligibilityView.java` | 追加 `List<String> eligibleProductCodes`，由 `campaign.productCodes()` 填充（去空、大写、去重），既有字段不变 |
| 返现视图新增等级编码 | `.../application/RewardView.java` | 追加 `eligibleProductCodes`；工厂方法改为接收 `Campaign`，活动缺失时编码为 `null`、等级为空数组，避免 NPE |
| 返现列表批量映射 | `.../application/RewardService.java` | `campaignCodes` 改为 `campaignMap`，按页按活动去重查询；列表与重试共用同一工厂 |
| 等级字典与标签 | `services/web-ui/.../static/app.js` | 新增 `CUSTOMER_TIERS`、`tierOf`、`tierBadge`、`tierBadges`（去重、字典序、超 3 个折叠 `+N`、未知编码中性展示原编码） |
| 活动中心 / 我的返现 | `app.js` `pagePremiumOffers` | 活动行与返现行按 `eligibleProductCodes` 渲染标签；字段缺失时不渲染 |
| 活动管理 | `app.js` `pagePremiumCampaigns` | 等级复选组改为单选下拉框，提交时包装为单元素数组；列表行展示等级标签；保留后端多值契约 |
| 账户与卡片详情 | `app.js` `pageAccounts`、`pageCardDetail` | 账户产品编码旁展示徽章；卡片详情按 `accountId` 查询账户后展示“客户等级”，查询失败仅徽章降级为 `—`，产品编码缺失展示“等级未知” |
| 样式与词条 | `styles.css`、`i18n.js` | 三档徽章配色（白金/金/普）与中性降级；新增等级、客户等级、选择提示等中英词条 |

未新增表结构、未修改返现计算公式、未新增跨服务调用。

### 13.2 验证结果

| 验证项 | 命令 | 结果 |
|--------|------|------|
| 营销服务单元/控制器测试 | `mvn -o -pl services/marketing-service -am test` | 67 个测试，0 失败 / 0 错误 / 0 跳过 |
| Web UI 模块测试 | `mvn -o -pl services/web-ui test` | 8 个测试，0 失败 / 0 错误 / 0 跳过 |
| 前端语法 | `node --check app.js`、`node --check i18n.js` | 均通过（退出码 0） |
| 等级标签辅助函数 | 以 Node `vm` 从 `app.js` 抽取 `CUSTOMER_TIERS`～`tierBadges` 实际代码执行断言 | 通过：大小写/空格归一、未知编码中性、空值不渲染、重复去重、字典序、超 3 个折叠 |
| 接口字段 | `MarketingControllerTest`、`EnrollmentServiceTest`、`RewardServiceTest` | 资格、返现列表、重试响应均含 `eligibleProductCodes` |

**未验证**：浏览器端视觉走查与 Compose 端到端场景（本环境无浏览器/服务运行环境）；三档活动参数取值仍待业务确认，未按业务规则写死。
