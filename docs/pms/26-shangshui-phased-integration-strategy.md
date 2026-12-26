# 尚水智能面向未来的 PMS 分阶段数据对接策略与架构演进蓝图

> **版本**：V1.0 · **编写日期**：2026-12-27  
> **适用对象**：尚水智能高层、PMO（蔡总团队）、IT 部门与 HC-PMS 联合实施团队  
> **设计前提**：立足尚水当前真实 IT 状态（**ERP/OA/汇联易已有但未自动连通、PDM 向 PLM 过渡中、暂无 MES 与 QMS**），遵循 HC-PMS 已实现的通用集成运行时合同（`pms_inbox`、`pms_outbox`、`transition-import`、`data_source_mode`、`?embed=1` 与 `/api/pms/external-interfaces` 22 项能力目录），**绝不假定外围系统已连通，也不要求业务上线前等待全部外围系统建设完成。**

---

## 1. 尚水 IT 现状约束与五大对接指导原则

1. **单一权威源（SSOT）原则**：每个主数据与业务事实只认一个权威系统（例如项目号、物料齐套认 ERP，报销金额认汇联易/OA，计划基线/子计划与项目 Gate 认 PMS），禁止双向无序互写。
2. **能倒推绝不二次手工录单**：凡是后端系统已经产生结果的环节（ERP 物料齐套、ERP 生产工单入库、汇联易报销单），一律通过单向导入或自动接口倒推回写 PMS，不让计划员、库管或一线员工重复填报。
3. **业务先行、接口渐进演进**：先用低侵入过渡方案在 1 个月内跑通主业务闭环，再按 ROI 排序逐步替换高频率手工导表为自动 API，绝不因某个外围系统未建好而阻塞 PMS 整体上线。
4. **统一契约解耦外围变化**：所有过渡 CSV 与未来外部 API 统一汇入 HC-PMS 的 **`pms_inbox` / `pms_outbox` 通用内核**，外部系统升级（如 PDM → PLM、新增 MES）时只需更换边缘适配器，**PMS 核心业务表、计划树与四算看板零改造**。
5. **可并行对账、可降级回滚**：任何接口从 CSV 切换至自动 API 时，必须经历“并行对账 2 周 → 试点切换 → 差异清零下线旧导表”；任意外部接口故障时可无缝降级回 CSV 补录，不阻断项目交付。

---

## 2. 分阶段演进架构全景与权威源矩阵

```mermaid
flowchart LR
  subgraph P1["Phase 1（第 1-2 月 · 已就绪）低侵入过渡"]
    E1["ERP 导出 CSV<br/>齐套 / 工单入库"]
    H1["汇联易 / OA 导出 CSV<br/>费用报销"]
    Q1["PMS 内置质量闭环<br/>DQ / SIT / FAT / SAT"]
    B1["管理层大屏<br/>?embed=1 直嵌"]
  end

  subgraph Core["HC-PMS 统一集成内核（已上线）"]
    IN["pms_inbox 收件箱<br/>批次/事件幂等去重"]
    CORE["计划树 · data_source_mode<br/>四算动态核算 · Gate 门禁"]
    OUT["pms_outbox 发件箱<br/>退避重试 / 死信重放"]
  end

  subgraph P2["Phase 2（第 3-6 月）高 ROI 核心自动打通"]
    DD["钉钉 / OA<br/>组织人员与待办通知"]
    ERP2["ERP 自动接口<br/>立项 / 齐套 / 工单 / 采购承诺"]
    HLY2["汇联易 / OA API<br/>审批通过报销自动归集"]
  end

  subgraph P3["Phase 3（第 6-18 月）生态即插即用"]
    PLM3["PLM（在建）<br/>切换 plm_release 回写"]
    SRM3["SRM / 销服<br/>交期与装箱单回传"]
    MQ3["未来 MES / QMS<br/>工序实绩与质量偏差"]
    BI3["经营 BI 数仓<br/>指标双向联动"]
  end

  E1 & H1 -->|"transition-import"| IN
  DD & ERP2 & HLY2 -->|"API / Webhook"| IN
  PLM3 & SRM3 & MQ3 -->|"标准化事件"| IN
  IN --> CORE
  CORE --> OUT
  OUT --> DD & ERP2 & PLM3 & BI3
  CORE -.->|"只读视图 / iframe"| B1 & BI3
```

### 尚水 11 大系统与数字主线对接总表

| 外部系统 | 对应主线编号 | 事实权威源 | 方向 | 关联 `data_source_mode` | 落地阶段 | 当前状态 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **ERP（含财务/工单）** | ④ ⑤ ⑥ ⑩ ⑪ ⑫ ⑮ | 物料/齐套/工单/回款归 ERP | 双向（主拉取） | `erp_kitting`（禁报工） / `erp_wo_receipt` | Phase 1 CSV → Phase 2 API | 过渡导入已上线；API 待合同 |
| **OA / 汇联易** | ② ③ ⑬ ⑯ + 报销 | 报销与审批流归 OA/汇联易 | 双向 | —（归集进动态核算草稿） | Phase 1 CSV → Phase 2 API | 过渡导入已上线；API 待合同 |
| **EHR / 钉钉** | ① ③ | 组织与人员归 EHR/钉钉 | 双向（同步+通知） | — | Phase 2 | 待调研确认主源 |
| **PDM → PLM（在建）** | ⑦ ⑧ ⑨ ㉕ | 图纸/BOM/ECN 归 PLM | 双向 | `manual_report` → `plm_release` | Phase 3（随 PLM 上线） | 现态手工报工；接口待合同 |
| **CRM / 销售任务书** | ② ⑲ ⑳ ㉓ | 商机/合同概算归 CRM | 双向 | — | Phase 2/3 | 待明确项目号权威源 |
| **SRM** | ㉔ | 供应商交期归 SRM | 入站为主 | — | Phase 3 | 待规则/待合同 |
| **销服物料系统** | ㉖ | 装箱/入库缺货归销服 | 入站为主 | — | Phase 3 | 待合同 |
| **MES（暂无）** | ⑪ ⑫ ⑰ ⑱ | 上线后工序实绩归 MES | 入站为主 | `erp_wo_receipt` → 工序事件 | Phase 3+ | 暂无，用 ERP 工单兜底 |
| **QMS（暂无）** | 偏差整改 | 现态由 PMS 内置承载 | 内部闭环 | — | Phase 1 内置 → Phase 3+ | 内置 DQ/SIT/FAT/SAT 已就绪 |
| **EDOC / 文档库** | 文件归档 | 元数据/权限归 PMS | 出站链接 | — | Phase 3 | PMS 文档树已就绪 |
| **经营 BI / 大屏** | 组合汇总 | 汇总指标归 PMS | 只读输出 | — | Phase 1 `?embed=1` → Phase 3 | `?embed=1` 已上线 |

---

## 3. 四阶段渐进式对接路线图（0–18 个月）

### Phase 0：联合调研与主数据定稿（2–4 周）
- **核心目标**：IT、PMO、财务、研发、生产共同填写完成 [外部 IT 系统调研问卷](25-shangshui-external-it-survey-questionnaire.md)。
- **必须拍板的 4 个准出门禁（Go / No-Go）**：
  1. **项目号权威源**（方案 A：ERP/CRM 生成同步进 PMS；方案 B：PMS 生成回写 ERP）；
  2. **人员与组织唯一标识**（工号对齐）；
  3. **汇联易报销单「项目号」字段必填化规则**（不规范则无法自动归集到具体项目）；
  4. **ERP 三张基础导出表真实列名与口径**（齐套率口径、工单粒度、采购订单/承诺）。
- **交付物**：已签字调研问卷、`数据字段映射合同 V1.0`、测试环境网络白名单。

### Phase 1：低侵入过渡试运行（第 1–2 个月 · 核心能力现已上线）
- **核心目标**：在 **零改造外部系统** 的前提下，选 2–3 个典型在建订单项目跑通全链路闭环。
- **数据流落地方案**：
  - 每周一/每日导出 3 份 CSV，通过 PMS **「外部数据过渡导入中心」** 一键入库（支持中文预览、缺料红字预警、批次与单号幂等去重、按角色权限动态门控）；
  - **`erp_kitting` 节点硬保护（409 禁手工报工）**，避免出现两套齐套口径打架；
  - 质量验证（DQ/SIT/FAT/SAT）与整改阻断直接走 PMS 内置闭环，替代当前缺失的 QMS；
  - 管理层周会直接使用 `/pms/dashboard?embed=1` 无边框大屏，零 BI 开发成本。
- **退出标准**：试点项目连续 4 周稳定运转，四算预算/动态核算与财务手工账差异 `< 1%`。

### Phase 2：高 ROI 核心系统自动打通（第 3–6 个月）
- **优先级排序（按“节省人工工时 × 决策实时性”排序）**：
  1. **P2-1（第 1 顺位）：钉钉 / OA 组织人员与待办通知（① ③）**——消除手动建号与跨端漏办，建立即时提醒闭环。
  2. **P2-2（第 2 顺位）：汇联易 / OA 费用报销自动回写（+ ⑬ ⑯）**——审批通过事件自动入站至当期动态核算草稿，彻底消灭“周导出/手工核对”。
  3. **P2-3（第 3 顺位）：ERP 齐套、工单入库与采购承诺自动同步（⑪ ⑫ ⑮ ⑤）**——将 Phase 1 跑顺的 3 份 CSV 改为定时只读视图/API 拉取，**底层直接调用同一套 `pms_inbox` 处理内核，业务表零修改**。
  4. **P2-4（第 4 顺位）：立项建项信号自动接入（②）**——CRM/OA/ERP 审批通过后自动进入 PMS「总监待派发项目池」。
- **退出标准**：试点及新签项目告别人工 CSV 导表，接口成功率 `>= 99.5%`，异常重放演练通过。

### Phase 3：随新系统上线即插即用（第 6–18 个月）
- **PLM 上线切换**：研发设计节点由过渡期的 `manual_report` 平滑切换为 `plm_release`，接收图纸/BOM 发布事件自动推进完成度并挂接只读预览链接（⑦ ⑧ ⑨ ㉕）。
- **SRM / 销服接入**：长周期件交期预警（㉔）、发运装箱单与现场缺件（㉖）自动入站，强化跨部门预警。
- **未来 MES / QMS 演进**：MES 上线后将制造节点从“工单入库级”细化为“工序/装配交检级”，QMS 上线后将不合格整改单映射至 PMS Gate 阻断检查项。
- **经营 BI 数仓双向联动**：将 PMS 组合汇总进度、SPI/CPI、四算差异开放只读视图给公司数据仓库或 FineBI/PowerBI。

---

## 4. 接入模式选型与 HC-PMS 统一运行时契约

```mermaid
flowchart TB
  Start["评估外部系统对接能力"] --> A{"对方是否支持<br/>HTTPS REST + 回调?"}
  A -->|"是（如汇联易/钉钉/新PLM）"| M1["优先：Webhook 实时事件推入<br/>POST /integration/inbox"]
  A -->|"否"| B{"是否提供查询 API?"}
  B -->|"是（如标准 ERP/CRM）"| M2["次选：定时拉取适配器<br/>按增量时间戳轮询写 inbox"]
  B -->|"否"| C{"是否可开放只读视图<br/>或 SFTP 定时文件?"}
  C -->|"是（常见老版本 ERP）"| M3["过渡稳妥：只读视图/中间表<br/>或 SFTP 自动抓取 CSV"]
  C -->|"否（Phase 1 试点）"| M4["兜底：人工导出 CSV<br/>走过渡导入中心幂等入库"]
```

### HC-PMS 通用集成运行时契约（代码已实现，见 `docs/pms/contracts/integration.md`）

- **统一入站接口**：`POST /api/pms/projects/:id/integration/inbox`（需 `pms:integration:receive`）
  - 核心字段：`source`、`event_id`（幂等键）、`entity_type`（`order / material / field_progress / cost`）、`external_key`、`source_revision`（版本防倒退）、`data`（JSON `<= 64KiB`）。
  - **幂等与防覆盖保证**：同 `event_id` 同内容自动幂等跳过，同 ID 不同内容返回 `409`；低版本 `source_revision` 保留 `ignored` 不覆盖新事实。
- **统一出站接口**：`POST /api/pms/projects/:id/integration/outbox` + `/deliver` + `/retry`
  - 受控主题：`plan.published`（基线发布）、`cost.approved`（四算批准）、`document.registered`（受控文档登记）。
  - **可靠投递机制**：正文服务端固定生成不可伪造；仅远端返回 HTTP 2xx 且确认 `{"accepted":true,"message_id":"...","receipt_id":"..."}` 才标 `delivered`；失败按 `2^attempt` 秒指数退避（上限 300s），最多 5 次进 `dead_letter`，支持运维人工重放。
- **零泄密连接配置**：通过环境变量 `PMS_CONNECTORS_JSON` 引用密钥变量名（`token_env`），UI 接口运维台账永不暴露 URL 或密钥。
- **平台能力目录**：`GET /api/pms/external-interfaces`（已上线只读页 `/pms/external-interfaces`）集中追踪 8 大系统 22 项对接点的字段清单与合同状态。

---

## 5. 主数据编码映射、灰度切换与降级预案

### 5.1 五大核心主键映射规范
| 业务主键 | 建议权威编码 | 跨系统对齐规则 |
| :--- | :--- | :--- |
| 项目标识 | `project_no` | 全系统统一唯一；子单机通过 `node_code`（如 `SS-M1`）挂接在项目下 |
| 任务与工单 | `wbs_code` ↔ `external_work_order` | ERP 工单号绑定至制造叶任务，入库回写精准命中唯一任务 |
| 物料与 BOM | `bom_code` + `material_code` | 与 ERP 物料主数据保持一字不差，避免同物多码导致齐套率失真 |
| 报销单据 | `voucher_no` → `source_ref` | 以汇联易/OA 单号作为 `cost_entry.source_ref` 唯一幂等去重键 |
| 人员身份 | `employee_no`（工号） | 不以姓名匹配（防重名），同步映射至系统 `user_name` / `user_id` |

### 5.2 从 CSV 过渡平滑切换至自动 API 的四步清单
1. **字段冻结**：按调研问卷完成接口合同评审，在测试沙箱跑通至少 1 批真实脱敏样本。
2. **并行对账（2 周）**：保留人工 CSV 导出作为基准，API 写入核对池，每日比对行数、齐套率、工单完工数与报销总额，目标差异 `= 0`。
3. **试点切流**：先在 1–2 个试点项目切换为自动入站，确认 `pms_inbox` 与四算看板运行无误且无重复记账。
4. **全量切换与归档**：推广至全部在建/新签项目，下线人工 CSV 动作（保留 `transition-import` 按钮作为管理员应急补录通道）。

### 5.3 故障降级预案
- **外部接口中断 / 超时**：`pms_outbox` 自动进入 `retry_wait` / `dead_letter`，不阻塞 PMS 内部审批与进度维护；站内「接口运维」页红标提醒 IT 运维。
- **紧急业务对账（如月底结账）**：财务/PM 可通过同一套 **`外部过渡导入中心`** 上传当期导出快照补齐数据；由于底层共享同一套 `source_ref` / `event_id` 幂等键，后续接口恢复重放时不会重复记账。

---

## 6. 联合推进 RACI 分工与风险缓解

| 关键工作项 | 尚水 PMO | 尚水 IT | 财务 / 业务部门 | HC-PMS 团队 |
| :--- | :---: | :---: | :---: | :---: |
| 完成调研问卷（`25`）与项目号拍板 | **A/R** | R | C | C |
| 汇联易项目号必填化与 ERP 视图准备 | C | **R** | A | C |
| Phase 1 过渡导入试点与业务验收 | **A** | C | R | R |
| Phase 2 API 适配器开发与并行对账 | C | **R** | C | **R** |
| 生产割接、权限审计与降级演练 | A | **R** | C | R |

> **主要风险与提前对冲**：
> - **风险 1：汇联易历史报销未填项目号** → 策略：设定切换日（Cutoff Date），仅要求新提交单据强制必填，历史旧账允许按季度汇总导入。
> - **风险 2：老 ERP 无现代 API 或并发受限** → 策略：退回“夜间 T+1 只读视图/中间表”模式，保护 ERP 生产库性能零冲击。
> - **风险 3：PLM 上线延期影响整体进度** → 策略：因有 `data_source_mode` 隔离开关，PLM 上线前后均可独立运行，零阻塞主流程。

> **关联文档**：[尚水智能外部 IT 系统调研问卷（IT 联合填写版）](25-shangshui-external-it-survey-questionnaire.md) ｜ [单项目端到端业务流与过渡方案（V2.0）](23-shangshui-e2e-data-and-transition-plan.md) ｜ [多层级分权计划与自动汇总方案（V2.0）](24-multilevel-plan-governance-and-rollup.md) ｜ [集成运行时合同](contracts/integration.md)
