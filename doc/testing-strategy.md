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
| `pms-config` 路由 | 79.7% | search/knowledge/csv/scan 全覆盖 |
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

## 10. 变更记录

按时间倒序. 每一条都可 `git show <hash>` 查看为什么/做了什么/怎么证明三段.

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