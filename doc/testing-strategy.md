# 测试与覆盖率策略

本文记录 hc-pms 的测试组织方式, 覆盖率口径的判定规则, 以及一轮 CRAP 收敛与去重
重构的决策依据. 目的是让后来者不再重复踩过的坑.

## 1. 测试分层

| 层 | 目录 | 关注点 |
|---|---|---|
| 领域 | `test/clj/com/ruoyi/business/` `test/clj/com/ruoyi/infra/` | 业务规则, 数据库, 真实引擎流程 |
| 控制器 | `test/clj/com/ruoyi/web/controllers/` | 请求解析, 身份映射, 响应信封, 错误出口 |
| 路由 | `test/clj/com/ruoyi/web/routes/` | 查询参数映射, 内容协商 (CSV), 处理器接线 |

控制器与路由层只验证 **接线**: 读哪个路径参数, 是否透传请求体, 业务异常是否按
`:status` 透传, 未知异常是否被吞成 500 且不泄露内部消息. 领域逻辑本身由领域层
测试覆盖, 两层不重复.

## 2. 控制器测试的两种拦截手段

- **单行委派** (`http/invoke svc request #(domain/f! ...)`)
  用 `with-redefs-fn` 替换领域函数, 断言传入的参数. 注意:
  - `with-redefs-fn` 的键必须是 **var 对象**, 不能用符号. 用 `hash-map` 在运行时
    构造 `{(ns-resolve 'ns 'name) impl}`, 不能写成 map 字面量.
  - 领域门面里 `(def create-task! tasks/create-task!)` 这类 **def 别名** 不能用
    `#'ns/create-task!` 引用 (它是符号不是 var), 必须 `ns-resolve`.
  - `ns-resolve` 依赖 **测试文件所在命名空间** 的别名; 在 `deftest` 内调
    `resolve` 会解析到测试运行器的 `*ns*`, 结果为空. 用全限定符号.
- **共享入口** (`http/invoke` 本身)
  用假服务 `{:query-fn ...}` 驱动 `pms/actor`, 不需要数据库.

## 3. 覆盖率口径: ABSENT 不是 0

这是本项目最容易误判的一点. lcov 文件里:

- `DA:69` 缺失 —— 该行 **未插桩** (cloverage 未记录). 不算未覆盖.
- `DA:69,0` —— 该行已插桩但 **未执行**. 才算未覆盖.

两次误判都源于把缺失当成 0:

- `production.clj/ready-test!` 报 69%, 实际 184-190 行执行了 588 次, 只是没进
  lcov 的 DA 汇总.
- `webhook.clj/writeback-response!` 报 69%, 69-71 行全是 ABSENT, 而已有 4 个测试
  覆盖了失败分支.

**规则**: 先用 cloverage HTML 的 forms 计数确认, 再决定是否补测试. 宏展开会结构性
低估覆盖率, 以 forms 为准.

脚本 `python3 /tmp/covchk.py <路径片段>` 直接打印某文件的 DA / zero / 覆盖率与缺失
行区间, 已按 ABSENT 语义过滤.

## 4. CRAP 指标

CRAP = 复杂度的平方 x (1 - 覆盖率) 的三次方 + 复杂度.

- 目标: 每个函数 CRAP < 10.
- `bb crap` 复用 `target/coverage/lcov.info`; 配合 `crapper --coverage-command`
  可对单文件定向计算.
- 本轮起点: `pms-http/invoke` CRAP 9.96 (28% 覆盖), 其余已全部 < 10.

## 5. 敏感出口必须测试

安全边界不能靠"看起来对". 以下出口都有专门的变异验证:

- `pms-http/invoke`: 把 `pms-error` 分支改成 `if false` -> 5 个测试全失败;
  把 500 消息换成 `.getMessage e` -> 2 个泄露断言失败.
- `report-csv`: 表头改动 -> 1 个测试失败.
- 规划控制器: `:task_id` 改成 `:id` -> 1 个测试失败.

**变异验证** 是判断"测试是否真的在测东西"的唯一可靠手段: 改坏实现, 测试必须失败.

## 6. 去重决策

21 个控制器复制了 `common/ok`, 14 个复制了 `fail`. 收敛依据:

- `common/ok` 语义 **全部相同** (200/操作成功/data), 安全合并, 删 112 行.
- `common/fail` 有 **三种语义**, 只合并可安全合并的部分:
  1. 单参默认 500 (7 份)
  2. 双参含 500 委派 (7 份)
  3. 读 `ex-data :status` 的 `dept`/`role`/`user` 3 份 —— **不可合并**, 否则
     403/404 会退化成 500.

刻意保留的两处: `register.clj` 的 `ok` 签名不含 `:data`; `system/online.clj` 的
`ok` 只调用 1 次. 强行统一只会增加间接层.

## 7. 测试基础设施陷阱

- 系统状态取法: `(:engine (:app.business/bpm-service (system-state)))`. **没有**
  顶层 `:engine` 键.
- Flowable 链式查询 **不能用 proxy 伪造**: 匿名路径走 Reflector 取到 null 字段,
  `running?` 恒判为已结束. 必须部署真实 BPMN 用 fixture 跑.
- `common/ok` 返回 `{:code :msg :data}`; Ring 响应体是 `(:body resp)`,
  内层数据是 `(:data (:body resp))`.
- `common/fail` **不设置 HTTP 状态**, 业务状态只在 `:body :code`. 断言 404 要读
  `(:code (:body resp))`, 不是 `(:status resp)`.
- 运行覆盖率期间 **绝不能改源码**, 否则覆盖率产物作废 (曾导致 38 个失败).

## 8. 当前基线

- 全量: 1054 tests / 9640 assertions / 0 failures
- 行覆盖 93.77%, forms 覆盖 97.67% (`target/coverage/lcov.info`)
- 函数总数 2103, CRAP >= 10 为 0 (最高 9.49 `resolve-form-user`)
- dryer >= 0.9 重复对: 343 -> 248

### 一轮收敛的代表性成果

| 目标 | 之前 | 之后 |
|---|---|---|
| `pms-http/invoke` | 28% 行覆盖, 无直接测试 | 5 测试, 变异验证 |
| `pms-planning` 控制器 | 62.2% | 22 入口全部触达 |
| `pms-delivery` 控制器 | 42.9% | 100% |
| `pms-config` 路由 | 79.7% | search/knowledge/csv/scan 全覆盖 (但测试用字符串键, 掩盖了参数键类型的 bug, 见 9.5) |
| 报销内置模型部署保障 | 38.75%, CRAP 10.74 | 98.7%, CRAP 5.0 |

## 9. 用工具找缺口, 而不是靠猜

三个工具的分工与本项目的实测代价:

| 工具 | 用途 | 代价 |
|---|---|---|
| `crapper` (`bb crap`) | 函数级 CRAP, 找复杂度与覆盖的组合风险 | 秒级, 复用 lcov |
| `dryer -s src/clj` | 结构重复 (>=0.8 需处理) | 秒级 |
| `mutator --scan <file>` | 列出变异站点, 标的覆盖率 | 秒级 |
| `mutator --use-existing-coverage --mutate-all <file>` | 真正跑变异 | **14.4 分钟/文件** |

一次变异等于跑一遍全量测试. 全项目 5755 个站点约需 10 天, 所以只对
"改错了也不会有测试失败" 的关键路径定向跑.

注意两点:
- 变异前必须先跑 `clojure -M:cov --lcov`. 没有覆盖数据时 mutator 把全部站点
  标为 uncovered, 快照会显示 0 survivors —— 那是假象, 不是"没有存活的变异".
- mutator 会启动 JVM 占用 9000/7000 之类端口. 被中断后要清理本轮产生的
  JVM, 否则后续 clojure 启动报 Address already in use. 清理前先用
  `ps -o command` 确认进程用的是本仓库的 classpath.

## 9.5 端到端测试 (Playwright)

`tests/e2e/` 下 216 个 spec / 272 个 `test(`, 覆盖 68 个页面. `playwright.config.js`
里 `workers: 1`、`fullyParallel: false`, 因为所有 spec 共用同一个后端库.

### 环境启动顺序

后端与前端都要先起来, 且后端必须用 `:dev` alias (它的 main-opts 会带 `env/dev/clj`):

```bash
clojure -M:dev -m com.ruoyi.core          # 不要用 -M, 会报 env__init.class not found
pnpm exec shadow-cljs release app         # 改了 cljs 必须重构建 resources/public/js
pnpm exec playwright test --project=chromium
```

### 两个环境坑

- **Playwright 浏览器半装**: `icudtl.dat not found in bundle` + `SIGTRAP` 说明
  `chromium_headless_shell-1228` 是上次超时中断的残留. 删掉该目录与 `__dirlock`
  后重装: `pnpm exec playwright install chromium-headless-shell`.
- **前端 bundle 滞后**: `app.js` 不跟随源码, cljs 改动不重新 release 时, E2E 测的
  是旧前端.

### 端口

`baseURL` 是 3000. 另有 7 个 spec 硬编码 `localhost:3100`, 那是第二个实例; 没起
时会报 `ERR_CONNECTION_REFUSED`.

### 陷阱: 共享库的测试污染

这是全套跑下来最大的失败来源 (一轮 90 个失败里 56 个是同一个原因).

某些 spec 会把**全局配置**改成测试需要的形状, 却只在**用例末尾**恢复. 一旦用例
中途失败, 清理代码永远不执行, 污染就固化进库, 后续所有 spec 连锁失败:

| spec | 改了什么 | 后果 |
|---|---|---|
| `pms-a-templates` | 发布一条 `enforced` 的项目编码规则 `HCE-{YYYY}-{SEQ:4}` | 之后所有用自由编号建项目的 spec 全部 `400 编号不符合生效的编码规则` |
| `approval-chain` | 修订共享的 `cost-version` 审批策略为三级 `on_empty=reject` | 之后费用版本提交 `409 审批级别"部门负责人审批"没有可用审批人` |
| `pms-c-portfolio` | 依赖 `cost-version` 上没有逐级审批策略 | 策略复原后 `/review` 直批 `409`, 需在 `beforeAll` 显式退役并在 `afterAll` 复原 |

**规则: 任何修改全局配置的 spec 都必须放在 `test.afterAll` 里恢复, 不要放在用例
体内.** 恢复逻辑本身用独立 `browser.newContext()` 登录, 这样用例失败也能跑.

### 陷阱: spec 假设与库的真实数据形状

`pms-h15kb` 选了一个非项目成员当经验跟进责任人, 服务端 `kernel/user!` 要求责任人
必须是项目成员或项目经理, 于是 `400`. 这类问题不是产品 bug, 是 spec 假设的存量数据
形状与实际不符; 修法是让 spec 先把该用户加为成员再登记.

### 已查实的真实产品 bug (E2E 发现, 单测漏掉)

`pms_config.clj` 的 `next-code` / `search` / `knowledge` / `projects/:id/approvals`
四个处理器用**字符串键**读 `:query-params` (`(get params "q")`), 但 `/pms` 路由组
声明了 `:params/parse? true`, 中间件 `wrap-parse-params` 会把查询参数统一转成
**keyword 键**. 于是 `object_type` / `q` / `stage` / `category` / `biz_type` /
`biz_id` 全部静默变 `nil`:

- 全局检索任意关键字都返回 `400 检索内容不能为空或超出长度限制` (用户可见)
- 知识检索、下一编号预览、审批进度按业务对象过滤全部失效

单测之所以没发现, 是因为 `pms_config_test.clj` 的 `req` 直接塞了字符串键的
`:query-params`, **把 bug 的形状当成了契约**. 修法是处理器改读 keyword 键, 测试
同步改成 keyword 键, 并新增 `next-code` 的透传测试. 用变异验证过: 把处理器改回
字符串键, 新测试立刻失败 (`84bc7b6`).

### 陷阱: 同名按钮与"看得见但有前缀"的行

三类选择器在这套页面上会**静默命中错误元素**, 断言仍然通过, 属于假通过:

- **顶部全局搜索图标与表单搜索按钮同名.** `layout.cljs` 先渲染 `Layout.Header`
  再渲染 `Layout.Content`, 所以 `getByRole('button', {name: /搜\s*索/}).first()`
  落在顶栏图标上, 表单筛选从未生效; 断言之所以过, 是因为未筛选的表格本来就有那行.
  统一改成 `page.locator('button.ant-btn-primary').filter({hasText: /搜\s*索/})`,
  在 config/dict/role/user 四页都恰好 1 个. 另外可访问名是 `"search 搜索"`
  (图标文字 + 标签), 所以 `name: '搜索', exact: true` 匹配 0.
- **结项页的准入检查面板会把未完成事项写成 `尚未完成: <标题>`**, 按文本取
  `.first()` 会命中这行只读文本, 它没有操作按钮. 定位"带操作按钮的那一行":
  `rows.filter({has: button}).first()`.
- **`hasText` 是子串匹配且会跨列**: 抽屉顶部的汇总卡片也含 `3/3` 这类计数, 需要
  精确到单元格 `locator('.ant-table-cell').filter({hasText: /^3\/3$/})`.

### 共享库上的两条稳态

全量跑期间库里必须同时满足:

1. **没有生效的 `cost-version` 审批策略.** 有 published 策略时, 费用版本提交会
   自动开审批流, 之后 `/review` 直批被 `guard-legacy-decision!` 拒绝 (`409`).
   相关 spec 的 `afterAll` 只**退役**, 绝不重新发布.
2. **没有 locked 的 `period-lock`.** `config.clj` 的 `retire!` 对 locked 记录即
   "解锁封期", 而 locked 期间所有 cost-version / commitment / time 写入都是
   `409 期间 YYYY-MM 已封账`. h13a / h13c 在 `afterAll` 里无条件解锁, 并用变异
   验证过: 去掉 guard 后库中残留 `2026-09` locked.

### 数据形状假设

- **内置 BPM 模型不可达**: `biz_bpm_model` 有 2000+ 行测试残留, 内置
  `leaveApproval` / `reimburseApproval` 的 `order_num` 与测试模型同为 0, 列表按
  `model_id DESC` 分页后落在第一页之外; `/office/bpm/model` 与 `/office/bpm/start`
  **都没有搜索框**. spec 侧暂用 API 的 `model_name` 过滤定位 (后端支持 INSTR 子串),
  UX 缺口与测试残留未处理.
- **进度快照按日期幂等**: `scan.clj` 的 `snapshot!` 以日期为 `code`, 同日重跑是
  `gov/change!` 覆盖而非新增, 所以"条数从 0 涨到 1"只在干净库首次运行成立;
  断言应写成"该项目当天恰好一条".
- **定时任务接口只投递触发**: `PUT /api/system/job/9001/run` 立即返回"已触发",
  全库扫描在活库要 60-95 秒. 需要在本 spec 时间预算内拿到结果时, 用
  `POST /api/pms/scan` 带 `project_id` 只扫描本项目 (`dd2fc39`).
- **API 写完要重开抽屉**: 通过接口完成派生检查项会推进项目版本, 界面仍持旧
  `version`, 随后在界面上保存会 `409 项目已被其他操作更新`.

### 覆盖缺口: 路由没有 spec

56 条前端路由里, 有 10 条从未被任何 spec 导航:

| 路由 | 判定 |
|---|---|
| `/system/operlog/operlog` `/system/operlog/logininfor` | 与已覆盖的 `/monitor/operlog` `/monitor/logininfor` 是同一页面的别名 |
| `/monitor/integrant` `/system/user/profile` | 静态/个人页, 未补 |
| `/office/bpm/user-group` `/office/bpm/listener` `/office/bpm/expression` `/office/bpm/settings` | 真实 CRUD 页, **已补** `bpm-admin.spec.js` |
| `/office/bpm/instance-manager` `/office/bpm/task-manager` | 只读运维页, **已补**冒烟 |

### 补测时发现并修复的产品缺口

`bpm_admin.cljs` 原先只在 `module = "form"` 时装配表格操作列 (`on-edit` / `on-delete`),
用户分组 / 监听器 / 表达式 / 设置四个模块既没有行内改删按钮, 也没有行选择; 且删除调用
把模块名硬编码成 `"form"`, 主键也硬编码成 `:form_id`. 结果是这四类配置在界面上只能
新增和查看.

现在改为:

- 操作列按"有没有任一动作回调"决定是否装配, 不再看模块名
- 主键从 `cfg` 的 `:id` 取 (`"settings_id"` 是字符串, 而 `js->clj :keywordize-keys`
  产出的键是 keyword, 所以要先 `(keyword (:id cfg))` 再查)
- 删除调用传 `module` 而不是 `"form"`

`bpm-admin.spec.js` 覆盖新增 -> 编辑 -> 删除的完整界面闭环, 并在每一步用后台列表接口
回读核对. `form` 模块仍额外带 设计/复制 两个按钮.

## 10. 变更记录

按时间倒序. 每一条都可 `git show <hash>` 查看为什么/做了什么/怎么证明三段.

- `e942469` E2E 演示全流程恢复通过, 修掉同名按钮假通过等一批选择器与稳态问题
- `dd2fc39` 进度扫描支持单项目, 演示流程可在本项目内实时验证
- `c50b700` bpm/core 状态异常与分发器转发收敛
- `401d9d1` 抽取系统模块 CRUD 装配, 消去 92 处结构重复
- `245a822` 直接测试代理 DataSource 的热切换
- `52e460a` cron 表达式校验与 misfire 策略
- `b1c4c0d` 报销内置审批模型的三档部署保障
- `320e3ee` 日志删除, 请假报销, 配置路由的未覆盖分支
- `cd0b2fa` 规划与交付控制器的路由接线
- `0b3196d` pms-http/invoke 的认证与错误出口
- `cee3559` CRM 与 OA 控制器 12 个写入口
- `8a7b2c9` swap-db! 抽出 close-quietly! 并重绑 query-fn
- `961d23d` 收敛 14 个控制器的 fail 构造器
- `4ba125a` 收敛 21 个控制器的 ok 构造器
- `e375980` 在线登记的两个失败分支
- `4dee5da` 热切换库迁移失败时关闭新连接池 (修 bug)
- `6608da1` 请假/报销单状态同步三档判定