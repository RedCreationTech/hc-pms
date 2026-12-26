# HC-PMS 设计与开发基线

版本: V1, 2026-09-22. 根据既有 PMS 功能讨论, 原始业务蓝图以及指定 `ruoyi-template` 分支核对形成. 业务蓝图原件和逐页提炼保留在本地工作资料中, 不随本仓库公开发布.

## 最终目标与完成口径

用户于2026-09-22明确两个连续目标: 先对齐原PPT展示的PMS全部功能, 再在此基础上完成标准PMS的功能闭环. 本项目以订单项目从批准, 范围与计划, 资源和执行, 风险/问题/变更控制, 质量与验收, 费用结算到收尾归档的完整链路作为工程验收基线. 不把这一基线称为正式标准认证.

需求完成以[功能验收矩阵](11-feature-acceptance-matrix.md)和实际验证记录为准. 页面存在或接口返回成功不足以证明业务闭环; 待澄清的PPT规则保留在矩阵中, 不能静默移出范围. 首批范围仅表示开发顺序, 不缩减最终目标.

## 阅读顺序

| 文档 | 内容 |
|---|---|
| [01 产品定位](01-product-overview.md) | 订单项目边界, 角色, 目标范围 |
| [02 业务蓝图](02-business-blueprint.md) | 两级项目, 三类计划, 四算, 五类过程, 集成 |
| [03 C4 上下文](03-c4-context.md) | 用户, 外部系统, 事实所有权 |
| [04 C4 容器](04-c4-container.md) | 技术架构, ADR, 事务与运维 |
| [05 领域模型](05-domain-model.md) | 聚合, 状态, 约束与关键命令 |
| [06 数据库设计](06-database-design.md) | 首批物理表与后续逻辑模型 |
| [07 API设计](07-api-design.md) | 首批接口, 输入/错误/权限, 后续接口族 |
| [08 界面设计](08-ui-design.md) | 导航, 页面与关键交互 |
| [09 AI设计](09-ai-agent-design.md) | 授权证据, 建议, 人工确认与评估 |
| [10 开发路线](10-development-roadmap.md) | 分批交付, 依赖和验收 |
| [11 功能验收矩阵](11-feature-acceptance-matrix.md) | PPT逐项覆盖, 标准PMS补全, 状态与验收证据 |
| [12 操作体验指南](12-user-guide.md) | 从新建项目到独立审批, 实际交付, 财务收尾与受控重开的操作顺序 |
| [13 整体完成计划](13-completion-plan.md) | 2026-09-24 起无外部依赖范围的增量 5-10 顺序, 放行标准与仍保持的边界 |
| [14 完整展示流程 (演示剧本)](14-demo-script.md) | 用同一个设备订单项目从平台模板走到正式关闭的 37 步演示剧本 (入口/操作/预期/边界), 对应 `tests/e2e/pms-demo-flow.spec.js` 与 `reports/demo-flow/` 真实截图报告 |
| [15 演示视频分镜与字幕](15-demo-video-storyboard.md) | 11 个功能节点章节卡, 48 个镜头的画面/动作/字幕; 由 `scripts/demo-video/` 自动录屏, 渲染章节卡, 合成原创配乐与底部字幕 |
| [16 权限, 组织与审批流程整改](16-permission-org-workflow.md) | 2026-09-24 权限/组织/流程审计结论与若依对照, S1 安全与权限底线, S2 组织数据权限与菜单, S3 审批策略可配置的整改计划与实施记录 |
| [17 组织, 菜单与流程配置演示视频分镜](17-config-video-storyboard.md) | 一家公司多个部门的配置演示: 5 个章节卡, 17 个镜头 (部门与负责人, 角色菜单/按钮/数据权限, 权限效果与实时收回, 审批策略, 跨部门逐级审批) |
| [19 系统数据流全景设计](19-system-data-flow.md) | 系统内部 6 大核心数据流（订单主链、工时四算、RBAC与双审批、只读看板、AI/MCP、物理表地图）及外部 8 大企业系统 22 项对接矩阵与通用集成运行时 |
| [20 端到端业务过程全景详解](20-business-process-guide.md) | 面向客户与团队交流的 9 大业务过程、6 张流程图、G1–G8 门禁矩阵、RACI 分工、①–㉖ 联动对照与 10 项待拍板规则清单 |
| [21 智能项目计划制定专题指南](21-intelligent-plan-authoring.md) | 多级 WBS 树状表格、5 级标准模板蓝图（`TPL-SHANGSHUI-LINE`）、标杆项目复用与 AI 渐进式排计划工作室（含 MCP #22 与安全护栏） |
| [22 标杆界面体验与能力升级全录](22-benchmark-ux-and-feature-roadmap.md) | 对标 62 页蓝图全部落地的 10 项升级及「标杆体验 2.0」（A 组甘特图/单项目总览/PBS 深化 + B 组团队设置/文档树/四算双毛利率/URS 合并表头）与 51 关注点映射 |
| [23 尚水单项目数据脉络与过渡方案](23-shangshui-e2e-data-and-transition-plan.md) | 尚水无 MES/QMS、PDM→PLM、OA/汇联易现状盘点，10 环节现态过渡 vs 目标态打通、三大 CSV 导入规范与四算财务重构 |
| [24 多层级分权计划与自动汇总方案](24-multilevel-plan-governance-and-rollup.md) | L0 大项目群统一树 → L1 订单主计划 → 左侧可折叠「计划层级树」→ L2 独立子计划 → L3 专业任务的后端分权隔离、红线告警与 `?embed=1` 大屏嵌入 |
| [25 尚水外部 IT 系统调研问卷](25-shangshui-external-it-survey-questionnaire.md) | 供尚水 PMO 与 IT 同事联合填写的系统现状调研表（组织/项目号/ERP/OA/汇联易/PDM-PLM/CRM/SRM/BI/MES-QMS 与字段映射初采表） |
| [26 尚水面向未来的分阶段对接策略](26-shangshui-phased-integration-strategy.md) | 0–18 个月 Phase 0→3 渐进式对接蓝图、统一 `Inbox/Outbox` 运行时契约、接入方式决策树、主数据主键映射、并行对账与故障降级预案 |
| [产品功能白皮书](HC-PMS-产品功能白皮书.md) | 面向客户与最终用户的全角色泳道、通俗操作指南、标杆工作台亮点与全生命周期演练摘要 |
| 全生命周期六角色实战视频（`HCPMS-12`） | `scripts/demo-video/full-lifecycle/`：`HC-2026-LF01` 真实走完 `01 草稿 → 06 关闭` 的 12 镜 6 角色录屏工程与剧本（成片与 SRT 归档云效 `HCPMS-12`） |
| [当前验证记录](verification.md) | 本轮双库, 浏览器, 构建与运行的真实证据和限制 |
| [Batch 1 历史验证](verification-batch1.md) | 首批项目中心的历史基线, 不替代本轮回归 |

本轮新增模块的实际字段, 状态命令, 权限和业务前提见 [规划合同](contracts/planning.md), [治理合同](contracts/governance.md), [交付合同](contracts/delivery.md), [工时财务与收尾合同](contracts/finance-closure.md), [集成运行时合同](contracts/integration.md), 以及 2026-09-24 蓝图对齐四增量的 [平台模板/关口/现场/组合看板/四算合同](contracts/blueprint-extension.md). 设计中的后续逻辑模型不能当作已经实现的接口.

## 来源核对与修正

- 基础代码: [ruoyi-template](https://github.com/RedCreationTech/ruoyi_clojure/tree/ruoyi-template), 固定基线 `99706b06fea4ff9efed6822a70cbda1c2bd98552`.
- 产品参考: [ruoyi-office-vben](https://github.com/yuqing2026/ruoyi-office-vben), [ruoyi-office](https://github.com/yuqing2026/ruoyi-office). 在本次读取的默认分支目录中没有检索到可直接复用的 PMS 模块路径. README 中的功能介绍仅作为产品参考, 不能据此宣称已取得或移植其 PMS 实现.
- 实际模板为 Kit + ClojureScript/Reagent/AntD6, 本轮延续此栈, 采用 SQLite 开发和 MySQL 兼容验证. Vue3/Vben 与 PostgreSQL 不作为本轮已实现技术.
- 原业务蓝图中的嵌入式集成表图标未提供可读取的完整字段合同. Gate前段编号, 企业日历适用规则和成本细项仍需业务确认; 已实现的工程默认规则均有明确边界.

## 当前边界

当前交付已包含项目中心及本地工业订单主链: 章程独立批准, WBS/排程/容量/基线, URS版本与真实文本证据, 风险/问题/变更和Gate, 物料申请/冻结BOM/齐套/装配/SIT/FAT/发运签收/SAT/售后, 工时与本地四算, 正式收尾快照和受控重开. 各模块使用真实持久化, 项目权限, 独立审批, 版本并发保护及事务审计. 通用集成运行时具备入出站去重, 版本保护, 实际HTTP回执验证, 重试和死信处理.

源码提交 `cfe4b15` 的 [CI运行35682432061](https://github.com/RedCreationTech/hc-pms/actions/runs/35682432061) 中 SQLite 与 MySQL 后端已通过, SQLite 62 tests / 423 assertions, MySQL 62 tests / 392 assertions. 本地 8 个真实浏览器用例通过, 生产前端和 uberjar 构建通过; 独立启动验证 health=true, 项目页面200, 未认证请求401. Linux CI浏览器同组8例5.1分钟首次全部通过,无重试/flaky,SQLite/MySQL/web三项全success. 详细结果见 [验证记录](verification.md).

2026-09-24 蓝图对齐四增量 (分支 `feat/blueprint-a-templates`, 提交 `0b7b9c9`/`0422e60`/`1876031`/`1fded62`) 在同一内核上补齐了不依赖外部合同的 PPT 功能: 平台级项目模板/编码规则/项目类别与一次性项目网络实例化, 关口目录与阻断检查点, 阶段进度卷积与单机局部暂停, 工勘/DQ/启动会会前包, 齐套多层卷积/包材申请/装配步骤/发货前条件/交底时限/现场任务, 追踪偏差与覆盖率, 文档多层下钻与机密访问, 逾期追溯升级, 我的待办/全局检索/项目组合看板/过程看板, 四算拉通/工时更正与封期/跨项目研发费用池/季度经营目标看板. 全新 SQLite 全量回归 123 tests / 1204 assertions, shadow-cljs 0 warnings, 新增浏览器用例 5 passed 且截图真实; MySQL 本轮未执行 (无实例, 迁移已双库同步). 明细见 [验证记录](verification.md) 与 [端到端验收报告](../../reports/blueprint-alignment/README.md). 其后按 [整体完成计划](13-completion-plan.md) 逐增量推进: 增量5 证据文档二进制附件 (C04/C05/C06, 云端 MySQL 8 真实回归), 增量6 计划与进度深化 (B03 派生主/子/单机计划与主子冲突定位, H04 节点重排保留基线, B02 项目级阶段权重覆盖, H06 实际日期/挣值/快照趋势, B19 本地定时扫描提醒, B12/B15 检查项细化与例外放行); 各增量的实际测试数字与矩阵行变化记录在完成计划的进度表.

全部PPT能力与标准PMS补全目标仍未完成. 八套真实企业系统适配器尚待接口和沙箱 (用户已选择本轮不做外部依赖功能, 不以模拟冒充); 编码规则/Gate 适用编号/交底自然日或工作日等待批准口径的行保持 partial; 二进制文档与正式签章, 沟通通知渠道推送, 费率/汇率/税务/合并经营, AI仍有明确待办. 生产升级恢复, 容量兼容性, 历史数据迁移和业务UAT尚未验收. machine是交付结构节点, 不冒称第三级组织项目; 本地人工事实与HTTP协议测试不冒称已连接企业源系统. 逐项范围及证据见 [106项验收矩阵](11-feature-acceptance-matrix.md).

架构图使用本机 PlantUML 内置 C4 库渲染. 源码位于 `doc/diagrams`, 不需要向公共渲染服务发送设计内容.
