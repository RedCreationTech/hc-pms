# HC-PMS 系统数据流全景设计（内部流转与外部依赖）

> **版本**：V1.0 · **整理日期**：2026-12-24  
> **适用对象**：客户项目决策层、业务关键用户、产品/架构团队与外部系统集成工程师  
> **编写口径**：所有模块、物理表、接口路径与依赖状态均核对自当前仓库 `main` 分支真实代码；**本地已闭环实现**与**待外部合同/规则对接**严格区分，不以模拟数据冒充已连通企业源系统。

---

## 1. 系统边界与全景数据流总图

HC-PMS（红创工业项目管理系统）聚焦**非标装备与整线订单项目**从售前交接到结项归档、受控重开的完整过程管理。系统采用 **Kit（Clojure 1.12）+ Reagent 2 / Ant Design 6 + 嵌入式 Flowable 8.0 + AI / MCP 2025-03-26** 架构，以“项目”为数据隔离边界。

```mermaid
flowchart TB
  subgraph Clients["终端与协同入口"]
    WEB["Web 浏览器 (Reagent 2 / Ant Design 6 / 纯 SVG 图表)"]
    MCPCLI["外部 AI 客户端 (OpenCode / Cursor / Claude Desktop)"]
  end

  subgraph Gateway["HTTP 安全网关 (Ring 中间件链)"]
    JWT["JWT 校验 + sys_token_revoke 撤销检查"]
    AUTH["auth-middleware (强制登录) + perms-middleware (实时 RBAC fail-closed)"]
    PAT["/api/mcp PAT 令牌校验 + 范围裁剪"]
  end

  subgraph Core["HC-PMS 领域服务内核"]
    DOM_PRJ["项目中心 / PBS / 售前交接 A04 / 取消 B17"]
    DOM_PLN["计划排程 / 基线 / 挣值 / 容量"]
    DOM_GOV["治理 / 关口 G1-G8 / 文档 / 风险变更"]
    DOM_DLV["交付 / 订单匹配 A06 / 采购 D07 / 齐套 / 装配 / 出口 E06 / SAT"]
    DOM_FIN["工时分摊 / 概预核决四算 / 预算红线 / 税务毛利"]
    DOM_CLS["结项门控 / 归档快照 / 受控重开"]
    DOM_AI["AI 编排器 (agent.clj) + 21 项 MCP 工具注册表"]
    DOM_BPM["办公一体化 (请假/报销/OA/HRM/CRM)"]
    INT_RT["通用集成运行时 (Inbox / Outbox / 重试死信)"]
  end

  subgraph Storage["持久化存储层"]
    DB[("业务主库 (SQLite / MySQL / PostgreSQL)")]
    H2[("Flowable 8.0 引擎库 (H2)")]
    FS[("受控文档文件目录 (PMS_FILE_DIR)")]
  end

  subgraph External["外部依赖生态"]
    LLM["外部 OpenAI 兼容大模型 (HTTPS 出站)"]
    ENT["八大企业系统 (CRM / OA / ERP-SAP / PLM / MES / SRM / 销服 / BI)"]
  end

  WEB --> JWT --> AUTH
  MCPCLI --> PAT
  AUTH --> DOM_PRJ & DOM_PLN & DOM_GOV & DOM_DLV & DOM_FIN & DOM_CLS & DOM_AI & DOM_BPM & INT_RT
  PAT --> DOM_AI
  DOM_PRJ & DOM_PLN & DOM_GOV & DOM_DLV & DOM_FIN & DOM_CLS & DOM_BPM & INT_RT --> DB
  DOM_BPM --> H2
  DOM_GOV --> FS
  DOM_AI --> DB
  DOM_AI -->|"HTTPS + 脱敏 API Key"| LLM
  INT_RT <-->|"二期合同适配 (当前待合同)"| ENT
```

### 事实所有权核心原则
- **PMS 是什么**：项目结构（主项目 / 子项目 / 单机 PBS 节点）、计划基线、治理关口、过程追踪、工时与项目四算视图、AI 审计的权威载体。
- **PMS 不替代什么**：不替代 ERP/SAP 财务总账与法定会计凭证、不替代 PLM 图纸主版本库、不替代 MES 车间底层工单执行、不替代专业测试/LIMS 系统。
- **三个独立维度**：**项目生命周期状态**（`draft` → `closed`）、**计划完成率**（加权进度百分比）、**质量关口结论**（Gate / FAT / SAT 审批）三者相互独立，不允许用状态切换绕过质量审批。

---

## 2. 系统内部六大核心数据流

### 2.1 订单项目 11 阶段主链数据流

从售前资料交接到项目正式关闭与受控重开，所有关键环节均写入同项目聚合，并携带项目级乐观锁版本号 `:version`。

```mermaid
flowchart TB
  subgraph R1["前期与备料齐套 (01–06)"]
    direction LR
    S1["01 售前交接 (A04)<br/>presales-checklist"] --> S2["02 立项与 PBS<br/>pms_project / node"]
    S2 --> S3["03 订单匹配 / URS<br/>A06 与计划基线"]
    S3 --> S4["04 方案设计<br/>G1 / DQ 关口"]
    S4 --> S5["05 备料预投<br/>D01-D05 / 直发"]
    S5 --> S6["06 采购齐套 (D07)<br/>六类采购 / 缺件"]
  end
  subgraph R2["制造验收与收尾归档 (07–11)"]
    direction LR
    S7["07 车间装配<br/>6 步工序 / Gate"] --> S8["08 厂内 SIT / FAT<br/>整改阻断放行"]
    S8 --> S9["09 发运与出口<br/>E06 海外审批"]
    S9 --> S10["10 交底 G7 / SAT<br/>B14 阻断 / 售后"]
    S10 --> S11["11 结项 / 重开<br/>pms_closure_*"]
  end
  S6 --> S7
```

**关键数据联动规则：**
1. **售前交接阻断**：读取平台级 `presales-checklist`（`pms_config_record`）已发布版本，对比交接单已收资料 `items`；缺少必交项直接返回 `409` 阻止提交，齐备后仅允许非提交人的独立审核人批准。
2. **订单行自动派生**：登记或导入订单行（A06）自动生成待匹配任务；所有行确认匹配前不得盲目放行下游采购。
3. **齐套与试验硬门控**：零件齐套率从 BOM 明细实时聚合；装配须通过齐套 Gate 方可开工；SIT / FAT 必检项判定不通过时，自动生成整改问题并阻断后续发运放行。
4. **受控变更与暂停态解冻（B18）**：客户交期调整允许在项目暂停状态下直接发起「交期变更解冻」审批，审批通过后**同一事务**恢复项目状态并刷新目标完工日。
5. **取消与关闭守卫（B17 / 收尾）**：取消单机/整项目须关联已批准变更依据并停止后续下发；结项前自动校验高危风险、未闭环问题、G7 交底关口与决算审批全部清零。
6. **客户交期治理主数据透传（2026-12-24 迁移 `202612240001`）**：`pms_project` 新增 `sales_order_no`（关联销售订单号）、`customer_delivery_date`（客户认可交期）、`procurement_cycle_days`（采购周期天数）与 `delivery_terms`（交付条件），从项目主数据直接透传至一体化详情抬头、项目驾驶舱「最近项目」表及项目组合看板，实时计算客户交期预警，同时新增跨项目只读汇总 `GET /api/pms/issues-board`、`GET /api/pms/risks-board` 与 `GET /api/pms/risk-library`。

---

### 2.2 研发工时分摊与“概 / 预 / 核 / 决”四算经营数据流

```mermaid
flowchart LR
  TE["实际工时登记<br/>pms_time_entry / pms_time_day"] -->|"按批准工时比例守恒"| AL["研发费用池分摊<br/>pms_cost_allocation"]
  AL --> CE["项目成本明细<br/>pms_cost_entry"]
  CE --> CV["四算多版本快照<br/>pms_cost_version (概/预/核/决)"]
  CM["采购承诺占用<br/>pms_cost_commitment"] --> BR["预算红线规则<br/>pms_budget_control_rule"]
  CV --> BR
  TX["已发布税率 / 汇率<br/>pms_config_record"] --> MK["只读经营派生<br/>毛利 / 税后净利 / 四算差异矩阵"]
  CV --> MK
  QT["季度经营目标<br/>pms_config_record"] --> MK
```

**关键数据约束与脱敏规则：**
- **四算独立版本化**：概算（`estimate`）、预算（`budget`）、核算（`actual`）、决算（`settlement`）各自保留多版本与审批轨迹，对比口径自动选取各类型最新**已批准**版本。
- **期间封账保护**：锁账期间禁止继续登记或提交对应期间的成本版本与采购承诺（命中返回 `409`）。
- **比例守恒分摊**：研发工时按有效费率表折算人工成本，公共研发费用池摊出总额与原始池严格守恒，舍入零头显式记录。
- **财务权限强裁剪**：无财务查询权限的账号（如一线执行 `eng_wang`）在项目费用页、报表中心、经营简报工具（`pms_executive_brief`）及 AI 回答中均自动隐藏金额口径。

---

### 2.3 认证、实时 RBAC、乐观锁与双审批引擎数据流

```mermaid
sequenceDiagram
  autonumber
  actor U as 登录用户
  participant FE as Web 前端
  participant MW as Ring 中间件链
  participant DB as 业务主库 (SQLite/MySQL)
  participant SVC as 领域服务 / 审批策略
  participant FLW as Flowable 8.0 (H2)

  U->>FE: 发起业务写入请求 (携带 JWT + version)
  FE->>MW: HTTP POST/PUT /api/pms/projects/:id/...
  MW->>DB: 校验 JWT 未过期且 jti 不在 sys_token_revoke
  MW->>DB: 实时查询有效用户 / 角色 / 启用菜单 perms (fail-closed)
  MW->>SVC: 权限放行后进入命令处理
  SVC->>DB: 开启事务，校验项目成员范围 + :version 乐观锁 + 职责分离
  alt 命中多级审批策略
    SVC->>DB: 写入 pms_approval_flow / pms_approval_step 逐级流转
  else 办公一体化流程 (请假/报销/自定义表单)
    SVC->>FLW: 按 business_key 驱动 BPMN 实例与待办任务
  end
  SVC->>DB: 递增 project.version + 写入 pms_event 领域事件
  MW-->>DB: wrap-operlog 写入 sys_oper_log 操作审计
  SVC-->>FE: 返回 data.result 与最新 data.project_version
```

**关键安全设计：**
- **实时 fail-closed 鉴权**：路由未声明 `:perms` 一律返回 `403`；撤销令牌、停用账号或收回角色权限**下一次请求立即生效**，无需等待 JWT 自然过期。
- **提交与审批强制分离**：所有关口、售前交接、出厂验收、交期解冻、取消及结项审批均校验审批人不得为提交人本人。
- **双审批引擎职责清晰**：PMS 强一致性业务审批走 `pms_approval_flow` / `pms_approval_step` 与业务主库同事务；通用办公表单流程（请假、报销、自定义表单）走嵌入式 Flowable 8.0（H2），通过 `business_key` 与业务记录关联。

---

### 2.4 写模型落库与只读派生看板数据流

HC-PMS 将**写命令落库**与**多维只读聚合**彻底解耦，避免维护大量易漂移的冗余统计表：

| 只读视图 / 入口 | 数据来源 | 核心派生逻辑 | 权限边界 |
| :--- | :--- | :--- | :--- |
| 项目驾驶舱（`/pms/dashboard`） | `pms_project`、`pms_plan_task`、`pms_gov_record` | 按授权范围实时统计总数、执行中、已逾期、待立项 | 仅可见授权项目 |
| 项目组合看板（`/pms/portfolio`） | 跨项目主表、计划、治理、交付记录 | 聚合风险升级、交期滞后、缺件与资源拥堵 | 按数据权限与成员范围过滤 |
| 专项过程看板（G03） | `pms_node`、关口、备料、BOM、采购、装配、试验 | 11 阶段里程碑灯带 + 三级 PBS 树下钻 + 缺件与整改表 | 仅限本项目授权成员 |
| 我的待办（`/pms/todo`） | 审批流、关口、风险升级、个人负责事项、Flowable 待办 | 汇总跨项目待审批、待确认与临期/逾期倒计时 | 仅本人任务与指定审核项 |
| 定时扫描提醒 | `cronut/scheduler` → 领域扫描 | 按服务器日期生成站内通知（去重幂等，不冒充外部推送） | 仅投递授权收件人 |

---

### 2.5 AI 智能工作台与 21 项 MCP 开放平台数据流

AI 助手并非绕过权限直查数据库，而是**完全复用统一 MCP 工具注册表（21 项工具）与实时 RBAC**。

```mermaid
sequenceDiagram
  autonumber
  actor U as 用户 (管理层/PM/财务/管理员)
  participant UI as AI 工作台 (workbench.cljs / ai_chart.cljs)
  participant SVC as AI 服务 (agent.clj)
  participant MCP as 工具注册表 (21 项 MCP 工具)
  participant LLM as 外部大模型 / 内置引擎
  participant DB as 业务主库 + biz_ai_tool_log

  U->>UI: 自然语言提问或点击快捷指令
  UI->>SVC: POST /api/ai/workbench/chat
  SVC->>MCP: 按当前用户实时 RBAC 裁剪可见工具列表
  SVC->>LLM: 发送会话历史 + 可见工具 schema (不含密钥回传)
  LLM-->>SVC: 返回 tool_calls (如 pms_executive_brief)
  alt 命中写操作且开启二次确认 (confirm_write=1)
    SVC-->>UI: 暂停执行，返回待确认操作卡片 (pending_action)
    U->>UI: 核对参数并点击「确认执行」
    UI->>SVC: POST /api/ai/workbench/actions/:id/confirm
  end
  SVC->>MCP: 校验权限与 Malli 入参后执行真实业务服务
  MCP->>DB: 读写业务数据
  SVC->>DB: 写入 biz_ai_tool_log (工具名/风险等级/入参/耗时/状态)
  LLM-->>SVC: 整理输出 GFM Markdown + ```chart / ```suggestions 围栏
  SVC-->>UI: 持久化 biz_ai_message 并返回
  UI-->>U: 纯 SVG 渲染 6 类矢量图表 + 数据表切换 + 追问胶囊
```

**外部 MCP 客户端直连路径**：OpenCode / Cursor / Claude Desktop 等工具通过个人访问令牌（`sys_api_token` PAT）访问 `/api/mcp`（Streamable HTTP，协议版本 `2025-03-26`），共享同一套权限裁剪与 `biz_ai_tool_log` 审计链路。管理员可在「MCP 与模型」页面统一管理开关、模型配置（密钥前 4 后 4 掩码脱敏）、令牌签发与全链路调用审计。

---

### 2.6 数据持久化与物理表分层地图

| 领域分层 | 所在存储 | 代表物理表 | 说明 |
| :--- | :--- | :--- | :--- |
| 系统与 RBAC | 业务主库 | `sys_user`、`sys_role`、`sys_menu`、`sys_dept`、`sys_user_role`、`sys_role_menu`、`sys_role_dept`、`sys_token_revoke`、`sys_api_token`、`sys_oper_log`、`sys_login_log` | 实时权限、会话撤销、PAT 令牌与审计日志 |
| 项目与规划 | 业务主库 | `pms_project`、`pms_member`、`pms_node`、`pms_plan`、`pms_plan_task`、`pms_plan_dependency`、`pms_plan_baseline`、`pms_plan_resource`、`pms_plan_allocation`、`pms_plan_capacity`、`pms_plan_feedback` | 项目主数据、三级 PBS 结构、计划与基线 |
| 治理与交付 | 业务主库 + `PMS_FILE_DIR` | `pms_gov_record`、`pms_appointment`、`pms_risk_template`、`pms_delivery_record`、`pms_approval_flow`、`pms_approval_step`、`pms_config_record`、`pms_event` | 售前/URS/关口/风险/文档/交付/多级审批/平台模板 |
| 工时、财务与收尾 | 业务主库 | `pms_time_entry`、`pms_time_day`、`pms_cost_version`、`pms_cost_entry`、`pms_cost_allocation`、`pms_cost_commitment`、`pms_budget_control_rule`、`pms_closure_item`、`pms_closure_approval`、`pms_lesson`、`pms_reopen_request` | 四算、分摊、预算红线、结项快照与重开 |
| 集成运行时 | 业务主库 | `pms_inbox`、`pms_external_fact`、`pms_outbox`、`pms_delivery_attempt` | 入出站去重、外部事实投影、投递重试与死信 |
| AI 与 MCP | 业务主库 | `biz_ai_provider`、`biz_ai_session`、`biz_ai_message`、`biz_ai_tool_log` | 模型配置、会话历史、待确认动作与统一工具审计 |
| 办公一体化 BPM | Flowable H2 + 业务主库 | `biz_bpm_*`、`biz_oa_*`、`biz_hrm_employee`、`biz_crm_customer` + Flowable `ACT_*` 表 | 与项目业务库物理隔离，通过 `business_key` 关联 |

---

## 3. 外部依赖系统数据流全景

### 3.1 通用集成运行时机制（本地已实现，真实企业适配器待合同）

HC-PMS 内置了协议级的入站与出站可靠性机制，避免外部系统重复投递、乱序覆盖或网络超时引发数据错乱。

```mermaid
sequenceDiagram
  autonumber
  participant EXT as 外部企业系统 (CRM/OA/ERP/MES/SRM 等)
  participant IN as 入站接口 (/integration/inbox)
  participant DB as 集成表 (pms_inbox / facts / outbox)
  participant OP as 集成操作员 (显式投递)
  participant OUT as 出站投递 (/integration/outbox/:id/deliver)

  EXT->>IN: POST 外部事件 (source, event_id, external_key, source_revision, data)
  IN->>DB: 按 (source, event_id) 幂等校验 (同ID异内容返回 409)
  alt 新版本 (source_revision 更高)
    IN->>DB: 写入 pms_inbox (applied) + 更新 pms_external_fact 只读投影
  else 低版本 / 乱序
    IN->>DB: 保留 pms_inbox (ignored)，不回退事实投影
  end
  Note over DB: 外部事实仅作只读投影，不越权修改 PMS 内部审批或成本状态

  OP->>OUT: 基于已批准基线 / 成本 / 文档生成 Outbox 消息
  OUT->>DB: 写入 pms_outbox (queued) 并登记发送尝试
  OUT->>EXT: HTTPS POST (禁重定向，携带 message_id 与 Idempotency-Key)
  alt HTTP 2xx 且回执 accepted=true + receipt_id
    OUT->>DB: 标记 delivered 并记录 receipt_hash
  else 超时 / 非 2xx / 回执缺失
    OUT->>DB: 指数退避重试 (2^n 秒，上限 300s，最多 5 次)，超限转 dead_letter
  end
```

---

### 3.2 八大企业系统 22 项对接能力矩阵

下表完整对应代码库静态清单（`src/clj/com/ruoyi/domain/pms/external_catalog.clj`），可在系统侧边栏「外部接口配置」页面直接查阅。所有外部企业对接当前均诚实标记为 **待合同** 或 **待规则**（不以本地 Mock 冒充生产联通）。

#### A. 八大系统适配器（9 项，均含集成运维框架）

| 外部系统 | 矩阵行 | 方向 | 关键交换字段（占位清单） | 事实权威边界 | 当前状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **CRM** | G07, F01, B04 | 双向 | 订单号/行、概算版本/币种、交期、现场事实、发布计划与交底引用、幂等键、对账回执 | CRM 权威管客户与商机承诺 | 待合同 |
| **OA / IAM** | G08, A05, D01–D05, B17, E06 | 双向 | 组织/人员主数据、审批业务键、OA 真实结论、停用/拒绝/撤回事件 | 仅 OA 真实结论改变审批投影 | 待合同 |
| **ERP / SAP** | G09, A06, B04, D07, F02, F03 | 双向 | 项目结构、物料编码与匹配结果、采购单、成本账项、预算科目、批准计划/现场任务出站 | ERP 权威管法定账项与主数据 | 待合同 |
| **PLM** | G10 | 双向 | 设计任务下发、设计进度反馈、受控交付件引用与版本、权威文件标识 | PMS 不覆盖 PLM 权威图纸文件 | 待合同 |
| **MES** | G11, E01–E03 | 双向 | 批准装配/测试任务、工单、齐套/装配/测试/发货事实、重试幂等键 | MES 权威管车间底层报工实绩 | 待合同 |
| **SRM** | G12, D07 | 双向 | 供应商承诺日期、交付进度、采购订单关联、直发调整、失败补偿事件 | SRM 权威管供应商协作承诺 | 待合同 |
| **销服物料系统** | G13, E07 | 入站 | 装箱清单/版本、装车清单/版本、缺件信息、入库信息、每日更新 | 与 MES 来源冲突时显式提示 | 待合同 |
| **BI** | G14, F07 | 双向 | 经确认的变更损失与分析数据入站、授权指标出站、数据模型/取数时点 | BI 权威管跨系统分析主题库 | 待合同 |
| **集成运维** | G15, C11 | 双向 | 认证映射、接口版本、限流、去重键、重试/死信/重放、对账 SLA | 本地通用协议已就绪 | 待合同 |

#### B. 关键业务对接点（13 项）

| 业务对接点 | 归属系统 | 矩阵行 | 方向 | 当前状态 |
| :--- | :--- | :--- | :--- | :--- |
| 合同 / 售前资料交接与产品线资料检查 | CRM / OA | A04 | 入站 | 待合同 |
| 外部立项审批与订单建立后自动建项目 | OA / CRM / ERP | A05 | 入站 | 待合同 |
| 订单 / 订单行接收与物料匹配任务 | ERP | A06 | 双向 | 待合同 |
| 主计划发布与外部同步 | ERP / CRM / 研发计划 | B04 | 出站 | 待合同 |
| 项目交底资料签交并推 CRM | CRM | B14 | 出站 | 待合同 |
| 计划 / 合同 / 客户交期变更与解冻同步 | OA / CRM / ERP | B18 | 双向 | 待合同 |
| 审批驱动项目 / 单机取消与外系统补偿 | OA + 外系统 | B17 | 出站 | 待合同 |
| 通知 / 预警 / 待办外部渠道投递 | 外部消息渠道 | C11 | 出站 | 待合同 |
| 原材料 / 长周期 / 直发申请采购回写 | OA / 采购 / 供应商 | D01, D02, D04, D05 | 双向 | 待合同 |
| 采购分类追踪与供应商进度回传 | SRM / ERP | D07 | 入站 | 待合同 |
| 国际项目出口申请与交付物 | OA | E06 | 双向 | 待合同 |
| 包材申请审批流口径与对接 | OA | D03 | 双向 | 待规则 |
| 企业预算科目与 ERP 映射 | ERP | F02 | 双向 | 待规则 |

---

### 3.3 外部 AI 生态依赖数据流（已就绪）

| 依赖方 | 方向 | 协议与鉴权 | 数据保护与边界 |
| :--- | :--- | :--- | :--- |
| **外部大模型 API**（如移动云 DeepSeek / 通义千问 / 内网 Ollama） | 仅出站 HTTPS | OpenAI 兼容 `/v1/chat/completions` + Bearer API Key | 密钥数据库存储，前端永不回传明文（仅前 4 后 4 掩码）；仅发送当前用户权限可见的上下文与工具摘要；支持随时切换回**内置免密钥引擎** |
| **外部 MCP 客户端**（OpenCode / Cursor / Claude Desktop） | 入站 HTTPS | `/api/mcp` Streamable HTTP（`2025-03-26`）+ PAT 令牌 | 绑定创建人实时 RBAC 与读写范围控制；所有调用落 `biz_ai_tool_log` 审计表；可随时吊销令牌 |

---

### 3.4 分期集成落地建议

- **P0（优先基建）**：OA 组织人员与审批联动 + ERP/SAP 订单/物料/凭证合同 + 生产高可用私有化部署（PostgreSQL / MySQL / K8S）。
- **P1（核心交付拉通）**：CRM 商机合同/交底回推 + MES 车间装配实绩 + SRM 六类采购与供应商交期回传。
- **P2（研发与经营生态）**：PLM 图纸 BOM/ECN 关联 + 销服装箱与售后工单 + BI 跨系统经营分析主题仓。

> **关联文档**：关于尚水真实 IT 约束下的单项目数据脉络与过渡打法，请参阅 [尚水单项目端到端业务流、数据脉络与缺系统过渡方案](23-shangshui-e2e-data-and-transition-plan.md)；关于 L0–L3 四层分权计划、自动汇总与一键下钻，请参阅 [多层级分权计划、向上汇总与一键下钻设计方案](24-multilevel-plan-governance-and-rollup.md)；关于角色使用路径与业务泳道，请参阅 [HC-PMS 产品功能白皮书](HC-PMS-产品功能白皮书.md)；关于系统边界与事实所有权摘要，请参阅 [C4 系统上下文](03-c4-context.md)；关于通用集成运行时接口字段，请参阅 [集成运行时合同](contracts/integration.md)。
