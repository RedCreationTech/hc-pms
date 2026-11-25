const { test, expect } = require('@playwright/test');
const path = require('node:path');
const fs = require('node:fs');
const S = require('../../scripts/demo-video/storyboard-bpm.js');
const kit = require('./demo-video-kit.js');

// "BPM 与办公一体化" 演示视频的自动录屏 (分镜与字幕见 scripts/demo-video/storyboard-bpm.js).
// 结构对齐 config-demo-video.spec.js: 每章按分镜用到的账号各开一个录像上下文 (可见光标, 逐字输入, 底边时间码),
// 镜头起止与字幕时刻写入 reports/bpm-video/timeline.json, 由 compose.py (DEMO_VIDEO_DIR=reports/bpm-video) 剪辑合成.
//
// 真实操作策略 (响应用户反馈: 建模要看到总体流程, 请假/报销/OA/HRM/CRM 要看到具体操作):
//   所有镜头都在真实浏览器里逐步操作 -- 打开流程设计器渲染总体流程, 点节点开配置抽屉, 点发布生成运行时定义;
//   员工在页面"发起请假/报销", 审批人在"我的待办"逐级点"通过"填意见直至办结; OA/HRM/CRM 均现场"新增"填表保存; 报表看真实统计.
//   准备阶段 (不录像) 只创建账号 (演示员工 + hr 候选人), 不在 HTTP 层预落业务数据, 保证录屏画面即"操作发生"的本身.
// 关键取舍: 01 章只对内置请假模型 (500) 做 查看设计器 + 发布, 不点"保存流程" -- 因为保存会用节点树回写 BPMN 而丢掉
//   种子里的 flowable:candidateUsers (admin/admin/hr), 令 02/03 章的逐级审批无候选人可办. 发布(model-deploy!)直接部署
//   现有 bpmn_xml, 保留审批人, 且把 500 的部署先行落好, 后续请假发起复用之.
// 默认跳过, 仅在 BPM_DEMO_VIDEO=1 时运行. 需隔离后端已起 (BASE_URL, 独立 SQLite + 独立 Flowable H2).
test.skip(!process.env.BPM_DEMO_VIDEO, '演示视频录屏较慢, 仅在 BPM_DEMO_VIDEO=1 时运行');

const OUT = path.resolve(__dirname, '../../reports/bpm-video');
const RAW = path.join(OUT, 'raw');
const { VIEWPORT, wait, installCursor, installClock, glide, tap, typeInto, settle, login, api } = kit;
const BASE_URL = process.env.BASE_URL || 'http://localhost:3000';
const PASSWORD = 'Demo-2026';
const OK_RE = /确\s*定|OK/;
const LEAVE_MODEL_ID = process.env.LEAVE_MODEL_ID || '500';

const tbody = page => page.locator('.ant-table-tbody tr:not(.ant-table-measure-row)');

// 展示性滑动: 只把镜头移到页面主内容区 (表格/容器), 不依赖具体某一行.
// 空表时 antd 会同时渲染占位 <tr class="ant-table-placeholder"> (被 tbody 行选择器命中) 与 <div class="ant-empty">,
// 若用 A.first().or(B.first()) 联合定位会命中 2 个元素触发严格模式冲突, 故统一改用单一稳定容器 .first().
const contentArea = page => page.locator('.ant-table-wrapper, .ant-pro-page-container, main').first();

// 打开某模块页并等表格/空态稳定, 供镜头展示真实内容 (建模列表 / 报表看板等非填表镜头用).
// 页面整页导航后, 应用在首帧画出来之前会先录到一段纯白 (录像里就是 0.4 秒白屏):
// 等布局骨架与列表就位, 并且再等两帧绘制, 镜头起点才不会从白屏开始.
async function paintReady(page) {
  await page.locator('.app-layout, .ant-layout, main, #app').first().waitFor({ timeout: 15000 }).catch(() => {});
  await settle(page);
  await page.waitForTimeout(320);
}

async function openList(page, route) {
  await page.goto(route);
  await page.waitForLoadState('networkidle');
  try { await page.locator('.ant-table-tbody, .ant-empty').first().waitFor({ timeout: 4000 }); }
  catch (_) { await page.waitForTimeout(1500); }
  await settle(page);
  await paintReady(page);
}

// ── 通用: 点某按钮弹出对话框 -> 逐字填表 -> 点确定 -> 等对话框关闭 -> (可选)等台账出现新行 ──
async function dialogCreate(page, { path, addButton, fill, rowMarker }) {
  await page.goto(path);
  await page.waitForLoadState('networkidle');
  await settle(page);
  await paintReady(page);
  await tap(page, page.getByRole('button', { name: addButton }).first());
  const modal = page.getByRole('dialog').last();
  await expect(modal, `应弹出对话框: ${addButton}`).toBeVisible({ timeout: 10000 });
  await fill(page, modal);
  await tap(page, modal.getByRole('button', { name: OK_RE }));
  await expect(modal, '保存后对话框应关闭').toBeHidden({ timeout: 15000 });
  if (rowMarker) {
    await expect.poll(async () => tbody(page).filter({ hasText: rowMarker }).count(),
      { timeout: 15000, message: `台账应出现新行: ${rowMarker}` }).toBeGreaterThan(0);
  }
}

// ── 审批链: 在"我的待办"里定位某任务行 -> 点"通过" -> 填意见 -> 确定 -> 弹窗关闭 ──
// 拆成"打开并填意见"与"提交"两步, 镜头内可在两步之间切字幕; approveTodoTask 保持整段一气呵成.
const todoRow = (page, taskName) => tbody(page).filter({ hasText: taskName }).first();

// 待办行是异步分页查询的结果: 逐行滑到可见位置会偶发 30 秒定位超时, 先等出现再滑动.
async function expectTodoRow(page, taskName) {
  await expect(todoRow(page, taskName), `待办应出现任务: ${taskName}`).toBeVisible({ timeout: 20000 });
  await settle(page);
}

async function openApproveDialog(page, taskName, comment) {
  await expectTodoRow(page, taskName);
  await tap(page, todoRow(page, taskName).getByRole('button', { name: /通\s*过/ }));
  const modal = page.getByRole('dialog').filter({ hasText: taskName }).last();
  await expect(modal, `应弹出审批对话框: ${taskName}`).toBeVisible({ timeout: 10000 });
  const box = modal.getByPlaceholder(/意见/);
  await box.fill('');
  await box.pressSequentially(comment, { delay: 45 });
  await settle(page);
}

async function runApprove(page, taskName) {
  const modal = page.getByRole('dialog').filter({ hasText: taskName }).last();
  await tap(page, modal.getByRole('button', { name: OK_RE }));
  await expect(modal, '审批对话框提交后应关闭').toBeHidden({ timeout: 15000 });
}

async function approveTodoTask(page, taskName, comment) {
  await page.goto('/office/bpm/todo');
  await page.waitForLoadState('domcontentloaded');
  await settle(page);
  await openApproveDialog(page, taskName, comment);
  await runApprove(page, taskName);
}

// ── 一次性准备 (不录像): 只建演示账号 -- common 角色员工 + hr 候选人 (请假终审节点 candidateUsers=hr). ──
async function ensureUser(page, { user_name, nick_name, role_id }) {
  const found = await api(page, 'GET', `/api/system/user?user_name=${user_name}&page=1&size=5`);
  if ((found.rows || []).length) return found.rows[0];
  await api(page, 'POST', '/api/system/user', {
    user_name, nick_name, password: PASSWORD, dept_id: 103, roles: [role_id], posts: [], status: '0' });
  const list = await api(page, 'GET', `/api/system/user?user_name=${user_name}&page=1&size=5`);
  if (!(list.rows || []).length) throw new Error(`创建用户失败: ${user_name}`);
  return list.rows[0];
}

async function prepare(page, suffix) {
  const roles = await api(page, 'GET', '/api/system/role?role_key=common');
  const common = roles.find(r => r.role_key === 'common');
  if (!common) throw new Error('种子角色 common 不存在, 无法演示员工自助视图');
  const empName = `bemp${suffix}`;
  const emp = await ensureUser(page, { user_name: empName, nick_name: '演示员工', role_id: common.role_id });
  const hr = await ensureUser(page, { user_name: 'hr', nick_name: 'HR专员', role_id: common.role_id });
  return {
    suffix, empName, empId: emp.user_id, hrName: 'hr',
    // 员工按每轮新建的账号录屏; 运维靶实例与 "我的已办" 需要 admin 名下数据, 故 admin 也补齐管理员角色.
    adminName: 'admin',
    leaveReason: `家中有事申请年假三天_${suffix}`,
    reimburseReason: `出差交通报销_${suffix}`,
    calTitle: `项目周会_${suffix}`,
    meetingSubject: `季度经营复盘_${suffix}`,
    hrmName: `新入职员工_${suffix}`, hrmCode: `E${suffix}`,
    crmName: `红创示例客户_${suffix}`,
  };
}

// ── 章节: 每章进入分镜指定的真实页面, 用 kit.tap/typeInto 逐步操作, 三拍走完字幕 (shot -> next -> end). ──
const CHAPTERS = {
  '01': async ({ pages, rec }) => {
    const page = pages.admin;
    // 01-1 流程模型列表 (真实内置模板行)
    await openList(page, '/office/bpm/model');
    await rec.shot('01-1');
    await glide(page, tbody(page).first().or(page.locator('.ant-empty')).first());
    await rec.next();
    await glide(page, page.locator('.ant-table').first());
    await rec.end();

    // 01-2 进入请假模型编辑器, 点击"流程设计"步骤, 设计器渲染总体流程节点
    // 深链接 /office/bpm/model/edit?id=... 从地址栏打开时页面不挂载 (整页刷新后白屏, 自动化里表现为页面被关掉):
    // 和真实用户一样从列表行点"设计"进入, 编辑器就是新开的页签, 地址栏也是正常的 SPA 路由.
    const leaveRow = tbody(page).filter({ hasText: '请假' }).first();
    await expect(leaveRow, '流程模型列表应有请假模板').toBeVisible({ timeout: 20000 });
    await tap(page, leaveRow.getByRole('button', { name: /设\s*计/ }));
    await page.getByText('流程设计', { exact: true }).first().waitFor({ timeout: 30000 });
    await settle(page);
    await rec.shot('01-2');
    await tap(page, page.getByText('流程设计', { exact: true }).first());
    await page.waitForSelector('.bpm-flow-wrap', { timeout: 15000 });
    await page.waitForSelector('.bpm-node-card, .bpm-capsule', { timeout: 15000 });
    await settle(page);
    await glide(page, page.locator('.bpm-node-card').first());
    await rec.next();
    await glide(page, page.locator('.bpm-node-name').first());
    await rec.end();

    // 01-3 点击审批节点 -> 打开节点配置抽屉 -> 关闭 (仅查看, 不保存, 保护种子审批人)
    await rec.shot('01-3');
    const node = page.locator('.bpm-node-card').filter({ hasText: /审批|经理|确认|办理/ }).first();
    const target = (await node.count()) > 0 ? node : page.locator('.bpm-node-card').first();
    await tap(page, target);
    await page.waitForSelector('.ant-drawer-open', { timeout: 10000 });
    await settle(page);
    await glide(page, page.locator('.ant-drawer-title').first());
    await rec.next();
    await page.locator('.ant-drawer-close').first().click().catch(() => page.keyboard.press('Escape'));
    await page.waitForTimeout(600);
    await rec.end();

    // 01-4 点击"发布"部署模型 -> 运行时流程定义出现该 Key 定义
    await rec.shot('01-4');
    const deployResp = page.waitForResponse(r => r.url().includes(`/bpm/model/deploy/${LEAVE_MODEL_ID}`), { timeout: 25000 }).catch(() => null);
    await tap(page, page.getByRole('button', { name: '发布' }).first());
    const resp = await deployResp;
    if (resp) { const body = await resp.json().catch(() => ({})); expect(body.code, `发布模型: ${body.msg}`).toBe(200); }
    await openList(page, '/office/bpm/definition');
    await glide(page, tbody(page).first().or(page.locator('.ant-empty')).first());
    await rec.next();
    await glide(page, page.locator('.ant-table').first());
    await rec.end();
  },

  '02': async ({ pages, rec, st }) => {
    const emp = pages.employee;
    const admin = pages.admin;
    const hr = pages.hr;

    // 02-1 员工在页面发起请假 (填天数与原因), 提交入流程, 台账出现"审批中"
    await rec.shot('02-1');
    await dialogCreate(emp, {
      path: '/office/oa/leave', addButton: '发起请假',
      fill: async (p, modal) => {
        await typeInto(p, modal.getByRole('spinbutton'), '3');
        await typeInto(p, modal.getByPlaceholder('请输入请假原因'), st.leaveReason);
      },
      rowMarker: st.leaveReason,
    });
    await glide(emp, tbody(emp).filter({ hasText: st.leaveReason }).first());
    await rec.next();
    await expect(tbody(emp).filter({ hasText: st.leaveReason }).first()).toContainText('审批中');
    await settle(emp);
    await rec.end();

    // 02-2 管理员待办出现部门经理审批, 点通过填意见
    await rec.shot('02-2');
    await approveTodoTask(admin, '部门经理审批', '情况属实, 同意');
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();

    // 02-3 待办推进到分管领导审批 -> 点通过填意见 -> 提交 -> 刷新待办, 该任务已流转给 HR.
    // 待办页在镜内打开, 打开的等待与提交后的刷新都用 rec.next 对齐下一句字幕 (见 kit 的 cut 说明).
    await rec.shot('02-3');
    await openList(admin, '/office/bpm/todo');
    await expectTodoRow(admin, '分管领导审批');
    await glide(admin, todoRow(admin, '分管领导审批'));
    await rec.cut(() => openApproveDialog(admin, '分管领导审批', '同意, 转人力备案').then(() => settle(admin)));
    await runApprove(admin, '分管领导审批');
    await rec.cut(() => openList(admin, '/office/bpm/todo').then(() => settle(admin)));
    // 任务已流转给 HR: 待办里可能只剩其它流程的同名任务或干脆没有, 停在待办列表画面即可, 不再点具体行.
    await glide(admin, contentArea(admin));
    await settle(admin);
    await rec.end();

    // 02-4 hr 侧 HR确认 任务按候选人归属出现 -> 点通过填意见 -> 实例办结
    await rec.shot('02-4');
    await openList(hr, '/office/bpm/todo');
    await expectTodoRow(hr, 'HR确认');
    await glide(hr, todoRow(hr, 'HR确认'));
    await rec.cut(() => openApproveDialog(hr, 'HR确认', '已备案, 批准').then(() => settle(hr)));
    await runApprove(hr, 'HR确认');
    await rec.cut(() => openList(hr, '/office/bpm/todo').then(() => settle(hr)));
    await glide(hr, contentArea(hr));
    await settle(hr);
    await rec.end();

    // 02-5 员工回到请假页, 该请假状态由"审批中"翻为"已通过"
    await rec.shot('02-5');
    await emp.goto('/office/oa/leave');
    await emp.waitForLoadState('domcontentloaded');
    await settle(emp);
    const myLeave = tbody(emp).filter({ hasText: st.leaveReason }).first();
    await expect(myLeave, '请假单应已通过').toContainText('已通过', { timeout: 15000 });
    await glide(emp, myLeave);
    await rec.next();
    await settle(emp);
    await rec.end();
  },

  '03': async ({ pages, rec, st }) => {
    const emp = pages.employee;
    const admin = pages.admin;

    // 03-1 员工发起报销 (金额与事由), 提交入流程, 台账出现"审批中"
    await rec.shot('03-1');
    await dialogCreate(emp, {
      path: '/office/oa/reimburse', addButton: '发起报销',
      fill: async (p, modal) => {
        await typeInto(p, modal.getByRole('spinbutton'), '1280');
        await typeInto(p, modal.getByPlaceholder('请输入报销事由'), st.reimburseReason);
      },
      rowMarker: st.reimburseReason,
    });
    await expect(tbody(emp).filter({ hasText: st.reimburseReason }).first()).toContainText('审批中');
    await glide(emp, tbody(emp).filter({ hasText: st.reimburseReason }).first());
    await rec.next();
    await settle(emp);
    await rec.end();

    // 03-2 管理员待办出现报销的部门经理审批, 点通过 -> 推进财务审核
    await rec.shot('03-2');
    await approveTodoTask(admin, '部门经理审批', '费用合理, 同意');
    await admin.goto('/office/bpm/todo');
    await admin.waitForLoadState('domcontentloaded');
    await settle(admin);
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();

    // 03-3 财务审核为报销第二节点, 通过后实例进入结束节点
    await rec.shot('03-3');
    await approveTodoTask(admin, '财务审核', '票据齐全, 准予核销');
    await admin.goto('/office/bpm/todo');
    await admin.waitForLoadState('domcontentloaded');
    await settle(admin);
    await glide(admin, contentArea(admin));
    await rec.next();
    await emp.goto('/office/oa/reimburse');
    await emp.waitForLoadState('domcontentloaded');
    await settle(emp);
    await rec.end();
  },

  '04': async ({ pages, rec, st }) => {
    const page = pages.admin;
    // 04-1 页面新增日程 -> 台账即时出现
    await rec.shot('04-1');
    await dialogCreate(page, {
      path: '/office/oa/calendar', addButton: '新增日程',
      fill: async (p, modal) => { await typeInto(p, modal.getByPlaceholder('日程标题'), st.calTitle); },
      rowMarker: st.calTitle,
    });
    await glide(page, tbody(page).filter({ hasText: st.calTitle }).first());
    await rec.next();
    await settle(page);
    await rec.end();

    // 04-2 页面新增会议 (主题/地点/参与人) -> 会议列表即时可见
    await rec.shot('04-2');
    await dialogCreate(page, {
      path: '/office/oa/meeting', addButton: '新增会议',
      fill: async (p, modal) => {
        await typeInto(p, modal.getByPlaceholder('会议主题'), st.meetingSubject);
        await typeInto(p, modal.getByPlaceholder('会议地点'), '会议室A');
        const attendees = modal.getByPlaceholder(/张三|参与人/);
        if (await attendees.count()) await typeInto(p, attendees.first(), '张三,李四');
      },
      rowMarker: st.meetingSubject,
    });
    await glide(page, tbody(page).filter({ hasText: st.meetingSubject }).first());
    await rec.next();
    await settle(page);
    await rec.end();
  },

  '05': async ({ pages, rec, st }) => {
    const page = pages.admin;
    // 05-1 HRM 页面新增员工 (工号/姓名/部门/电话)
    await rec.shot('05-1');
    await dialogCreate(page, {
      path: '/office/hrm/employee', addButton: '新增员工',
      fill: async (p, modal) => {
        await typeInto(p, modal.getByPlaceholder('工号'), st.hrmCode);
        await typeInto(p, modal.getByPlaceholder('姓名'), st.hrmName);
        const deptField = modal.locator('.ant-form-item').filter({ hasText: '部门' }).first();
        const deptPicker = deptField.locator('.ant-select').first();
        await deptPicker.click();
        // 部门树用 portal 渲染到 body 下 (不是 modal 后代), 选项须从页面级定位.
        await page.locator('.ant-select-tree-title').filter({ hasText: /^研发部门$/ }).first().click({ timeout: 15000 });
        await expect(deptPicker).toContainText('研发部门', { timeout: 5000 });
        await typeInto(p, modal.getByPlaceholder('电话'), '13800001234');
      },
      rowMarker: st.hrmName,
    });
    await glide(page, tbody(page).filter({ hasText: st.hrmName }).first());
    await rec.next();
    await settle(page);
    await rec.end();

    // 05-2 CRM 页面新增客户 (客户名/公司/电话)
    await rec.shot('05-2');
    await dialogCreate(page, {
      path: '/office/crm/customer', addButton: '新增客户',
      fill: async (p, modal) => {
        await typeInto(p, modal.getByPlaceholder('客户名'), st.crmName);
        await typeInto(p, modal.getByPlaceholder('公司'), `红创科技_${st.suffix}`);
        await typeInto(p, modal.getByPlaceholder('电话'), '13900002345');
      },
      rowMarker: st.crmName,
    });
    await glide(page, tbody(page).filter({ hasText: st.crmName }).first());
    await rec.next();
    await settle(page);
    await rec.end();
  },

  '06': async ({ pages, rec }) => {
    const page = pages.admin;
    await page.goto('/office/report');
    await page.waitForLoadState('domcontentloaded');
    await settle(page);
    // 06-1 办公报表看板真实聚合统计 (跨请假/报销/员工/客户)
    await rec.shot('06-1');
    await glide(page, page.locator('.ant-statistic').first().or(page.locator('.ant-card')).first());
    await rec.next();
    await glide(page, page.locator('main, .ant-pro-page-container').first());
    await rec.end();
  },

  // ── 07 流程实例跟踪: 员工在"我的流程"看到发起的请假实例, 打开实例详情看高亮流程图与历史轨迹. ──
  '07': async ({ pages, rec, st }) => {
    const page = pages.employee;

    // 07-1 "我的流程"列表, 展示带 business_key 的实例行
    // 07 章须随整片录制: 本员工的请假/报销实例由前序章节现场产生, 只重录本章时这里必然是空表.
    await openList(page, '/office/bpm/instance');
    await rec.shot('07-1');
    // 列表里可能已有其它账号发起的实例 (演示库不是每次全新), 优先指向本片员工自己的实例行.
    const ownRow = tbody(page).filter({ hasText: st.empName }).first();
    const anyRow = (await ownRow.count()) ? ownRow : tbody(page).first().or(page.locator('.ant-empty')).first();
    await glide(page, anyRow);
    await rec.next();
    await glide(page, page.locator('.ant-table').first());
    await rec.end();

    // 07-2 点某实例的"详情"打开流程详情抽屉, 滚到"流程图"看高亮 (已完成绿色, 进行中蓝色; 未走到保持默认灰)
    await rec.shot('07-2');
    const detailBtn = tbody(page).first().getByRole('button', { name: /详\s*情/ }).first();
    if (await detailBtn.count()) {
      await tap(page, detailBtn);
    } else {
      await page.goto('/office/bpm/instance');
    }
    const drawer = page.getByRole('dialog').filter({ hasText: /流程详情/ }).last();
    await expect(drawer, '应打开实例详情抽屉').toBeVisible({ timeout: 15000 });
    await expect(drawer.getByText('审批历史'), '详情抽屉应渲染审批历史').toBeVisible({ timeout: 15000 });
    // 流程图画布是 bpmn-js 的 SVG (不带 .djs-container): 按抽屉里唯一的 svg 定位.
    const canvas = drawer.locator('svg').first();
    await canvas.waitFor({ state: 'visible', timeout: 20000 });
    await drawer.getByText('流程图').first().scrollIntoViewIfNeeded();
    await page.waitForTimeout(900);
    await glide(page, drawer.getByText('流程图').first());
    await rec.next();
    await canvas.scrollIntoViewIfNeeded();
    await page.waitForTimeout(600);
    await glide(page, canvas);
    await rec.end();

    // 07-3 在同一个详情抽屉里回到"审批历史"时间轴 (基本流程之后的留痕段落)
    await rec.shot('07-3');
    await drawer.getByText('审批历史').first().scrollIntoViewIfNeeded();
    await page.waitForTimeout(600);
    await glide(page, drawer.getByText('审批历史').first());
    await rec.next();
    await settle(page);
    await rec.end();
  },

  // ── 08 已办与抄送: 审批人打开"我的已办"回看当时审批的表单与意见; 员工打开"抄送我的". ──
  '08': async ({ pages, rec }) => {
    const admin = pages.admin;
    const emp = pages.employee;

    // 08-1 已办: 曾经审批过的任务 -> 点开某行查看表单与意见
    await openList(admin, '/office/bpm/done');
    // 已办列表是异步查询. 骨架屏撤下、行渲染完再开镜头, 否则镜头里先是十几秒不动的占位骨架.
    await expect(admin.locator('.ant-spin-spinning')).toHaveCount(0, { timeout: 20000 });
    await expect(tbody(admin).first()).toBeVisible({ timeout: 20000 });
    await settle(admin);
    await rec.shot('08-1');
    const doneRow = tbody(admin).first().or(admin.locator('.ant-empty')).first();
    await glide(admin, doneRow);
    await rec.next();
    if (await tbody(admin).count()) {
      await tap(admin, tbody(admin).first().getByRole('button', { name: /详\s*情|查看/ }).first()).catch(() => {});
      await admin.waitForLoadState('domcontentloaded');
      await glide(admin, admin.locator('.ant-drawer, .ant-modal, main').first());
    }
    await rec.end();

    // 08-2 抄送我的: 员工视角看 cc 记录
    await openList(emp, '/office/bpm/copy');
    await rec.shot('08-2');
    await glide(emp, tbody(emp).first().or(emp.locator('.ant-empty')).first());
    await rec.next();
    await glide(emp, emp.locator('.ant-table, main').first());
    await rec.end();
  },

  // ── 09 运维: admin 在流程实例运维页挂起 -> 激活 -> 终止(作废) 一个正在运行的实例. ──
  '09': async ({ pages, rec, st }) => {
    const admin = pages.admin;

    // 起一条新的运行中请假实例作为运维靶 (真实 HTTP 走员工 token, 不在录屏画面)
    await api(admin, 'POST', '/api/business/oa/leave', {
      leave_type: 'annual', start_date: '2026-11-01', end_date: '2026-11-02',
      reason: `运维持行实例_${st.suffix}`, days: 2,
    }).catch(() => {});

    await openList(admin, '/office/bpm/instance-ops');
    // 定位到"挂起"按钮所在行 (running 状态)
    const runningRow = tbody(admin).filter({ hasText: /挂起|running|进行中/ }).first();

    // 09-1 挂起
    await rec.shot('09-1');
    if (await runningRow.count()) {
      await tap(admin, runningRow.getByRole('button', { name: /挂\s*起/ }).first()).catch(() => {});
      await admin.waitForTimeout(900);
    }
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();

    // 09-2 激活
    await rec.shot('09-2');
    await admin.reload();
    await admin.waitForLoadState('domcontentloaded');
    await settle(admin);
    const suspRow = tbody(admin).filter({ hasText: /激\s*活/ }).first();
    if (await suspRow.count()) {
      await tap(admin, suspRow.getByRole('button', { name: /激\s*活/ }).first()).catch(() => {});
      await admin.waitForTimeout(900);
    }
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();

    // 09-3 终止(作废)
    await rec.shot('09-3');
    await admin.reload();
    await admin.waitForLoadState('domcontentloaded');
    await settle(admin);
    const termRow = tbody(admin).filter({ hasText: /终\s*止/ }).first();
    if (await termRow.count()) {
      await tap(admin, termRow.getByRole('button', { name: /终\s*止/ }).first()).catch(() => {});
      const modal = admin.getByRole('dialog').last();
      if (await modal.isVisible({ timeout: 5000 }).catch(() => false)) {
        const box = modal.locator('textarea, input').first();
        if (await box.count()) await box.fill('演示终止原因');
        await tap(admin, modal.getByRole('button', { name: OK_RE }).first()).catch(() => {});
      }
      await admin.waitForTimeout(900);
    }
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();
  },

  // ── 10 复杂审批: 驳回 / 转办 / 加签 (真实点击待办行操作列). ──
  // 注意: 我的待办表按"任务/流程名称"展示, 摘要来自表单配置, 不显示请假 reason,
  // 因此定位待办靶须按任务名 "部门经理审批" 过滤 (旧代码按 reason 过滤恒为 0 行 -> 三个动作全被跳过 -> 空白画面).
  '10': async ({ pages, rec, st }) => {
    const admin = pages.admin;

    // 起三条运行中实例 (真实 HTTP) 提供三张待办靶: 驳回消耗一张, 转办消耗一张, 加签保留一张.
    for (const i of [1, 2, 3]) {
      await api(admin, 'POST', '/api/business/oa/leave', {
        leave_type: 'annual', start_date: `2026-12-0${i}`, end_date: `2026-12-0${i + 1}`,
        reason: `复杂审批靶_${st.suffix}_${i}`, days: 1,
      });
    }

    const mgrRow = () => tbody(admin).filter({ hasText: /部门经理审批/ }).first();
    const toast = text => admin.locator('.ant-message-notice-content').filter({ hasText: text });
    // 待办/子任务清单走真实 HTTP 复核 (非画面操作): 与前端同一条 Flowable 查询, 首个部门经理审批即界面第一行.
    const mgrIds = async () => (((await api(admin, 'GET', '/api/business/bpm/todo?page=1&size=100')).rows) || [])
      .filter(t => /部门经理审批/.test(t.name || '')).map(t => String(t['task-id']));
    const signCount = async id => (((await api(admin, 'GET', `/api/business/bpm/task/sign-list?taskId=${id}`)).rows) || []).length;

    // 10-1 驳回: 部门经理待办点"驳回" -> 填意见 -> 提交, 该任务被办结并从待办消失 (HTTP 复核)
    await openList(admin, '/office/bpm/todo');
    await rec.shot('10-1');
    await expect(mgrRow(), '待办须至少有一条部门经理审批靶').toBeVisible({ timeout: 15000 });
    const target1 = (await mgrIds())[0];
    expect(target1, '应能取到一张部门经理审批待办').toBeTruthy();
    await tap(admin, mgrRow().getByRole('button', { name: /驳\s*回/ }));
    const rejModal = admin.getByRole('dialog').filter({ hasText: /审批驳回/ }).last();
    await expect(rejModal, '应弹出审批驳回对话框').toBeVisible({ timeout: 10000 });
    const rejBox = rejModal.getByPlaceholder(/意见/);
    if (await rejBox.count()) await rejBox.pressSequentially('材料不齐, 请补充后重报', { delay: 40 });
    await tap(admin, rejModal.getByRole('button', { name: OK_RE }));
    await expect(rejModal, '驳回提交后对话框应关闭').toBeHidden({ timeout: 15000 });
    await toast('已驳回').first().waitFor({ timeout: 6000 }).catch(() => {});
    await expect.poll(async () => (await mgrIds()).includes(target1),
      { timeout: 15000, message: `驳回后任务 ${target1} 应移出待办` }).toBeFalsy();
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();

    // 10-2 转办: 选中一条待办 -> "转办"给 HR 用户, 任务归属转移 -> 从 admin 待办消失 (HTTP 复核)
    await openList(admin, '/office/bpm/todo');
    await rec.shot('10-2');
    await expect(mgrRow(), '待办须仍有部门经理审批靶').toBeVisible({ timeout: 15000 });
    const target2 = (await mgrIds())[0];
    expect(target2, '应能取到一张部门经理审批待办').toBeTruthy();
    await tap(admin, mgrRow().getByRole('button', { name: /转\s*办/ }));
    const traModal = admin.getByRole('dialog').filter({ hasText: /转办任务/ }).last();
    await expect(traModal, '应弹出转办对话框').toBeVisible({ timeout: 10000 });
    await tap(admin, traModal.locator('.ant-select').first());
    // 下拉是虚拟列表 (演示库里 300+ 用户, hr 排在第 340 位之后), 必须滚动到 hr 出现再点它.
    const traDropdown = admin.locator('.ant-select-dropdown:visible').first();
    // 选项文字是昵称"hr:" 之外的 "HR专员" (用户名 hr 不直接显示), 用昵称匹配最稳.
    const traOpt = admin.locator('.ant-select-item-option:visible').filter({ hasText: 'HR专员' }).first();
    // 一次性滚到底 (逐步累加会被虚拟列表渲染回滚, 滚不到末尾), 再往上找 hr.
    await traDropdown.locator('.rc-virtual-list-holder').first()
      .evaluate(el => { el.scrollTop = el.scrollHeight; }).catch(() => {});
    const holder = traDropdown.locator('.rc-virtual-list-holder').first();
    for (let i = 0; i < 40 && !(await traOpt.count()); i++) {
      await holder.evaluate(el => { el.scrollTop = Math.max(0, el.scrollTop - 300); }).catch(() => {});
      await admin.waitForTimeout(150);
    }
    await expect(traOpt, '转办下拉应出现 HR 用户').toBeVisible({ timeout: 5000 });
    await tap(admin, traOpt);
    await tap(admin, traModal.getByRole('button', { name: OK_RE }));
    await toast('转办成功').first().waitFor({ timeout: 6000 }).catch(() => {});
    await expect.poll(async () => (await mgrIds()).includes(target2),
      { timeout: 15000, message: `转办后任务 ${target2} 应移出 admin 待办` }).toBeFalsy();
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();

    // 10-3 加签: 选中一条待办 -> "加签"引入额外审批人 -> 该任务派生加签子任务 (HTTP 复核, 父任务仍在)
    await openList(admin, '/office/bpm/todo');
    await rec.shot('10-3');
    await expect(mgrRow(), '待办须仍有部门经理审批靶用于加签').toBeVisible({ timeout: 15000 });
    const target3 = (await mgrIds())[0];
    expect(target3, '应能取到一张部门经理审批待办').toBeTruthy();
    await tap(admin, mgrRow().getByRole('button', { name: /加\s*签/ }));
    const signModal = admin.getByRole('dialog').filter({ hasText: /加签/ }).last();
    await expect(signModal, '应弹出加签对话框').toBeVisible({ timeout: 10000 });
    await tap(admin, signModal.locator('.ant-select').first());
    // 与转办同一套虚拟列表: 先滚到底再往上找"HR专员".
    const signDropdown = admin.locator('.ant-select-dropdown:visible').first();
    await signDropdown.locator('.rc-virtual-list-holder').first()
      .evaluate(el => { el.scrollTop = el.scrollHeight; }).catch(() => {});
    const signOpt = admin.locator('.ant-select-item-option:visible').filter({ hasText: 'HR专员' }).first();
    for (let i = 0; i < 40 && !(await signOpt.count()); i++) {
      await signDropdown.locator('.rc-virtual-list-holder').first()
        .evaluate(el => { el.scrollTop = Math.max(0, el.scrollTop - 300); }).catch(() => {});
      await admin.waitForTimeout(150);
    }
    await expect(signOpt, '加签人下拉应出现 HR 用户').toBeVisible({ timeout: 5000 });
    await tap(admin, signOpt);
    await admin.keyboard.press('Escape');
    const signReason = signModal.getByPlaceholder(/意见/);
    if (await signReason.count()) await signReason.pressSequentially('请 HR 会签备案', { delay: 40 });
    await tap(admin, signModal.getByRole('button', { name: OK_RE }));
    await toast('加签成功').first().waitFor({ timeout: 6000 }).catch(() => {});
    await expect.poll(async () => signCount(target3),
      { timeout: 15000, message: `加签后任务 ${target3} 应派生加签子任务` }).toBeGreaterThan(0);
    await glide(admin, contentArea(admin));
    await rec.next();
    await settle(admin);
    await rec.end();
  },

  // 11 表单设计器: 从流程表单列表点"设计"进入设计器, 用模板铺字段, 改字段属性后保存 (真实 PUT 落库).
  '11': async ({ pages, rec, st }) => {
    const admin = pages.admin;

    // 11-1 流程表单列表 -> 某表单的"设计" (设计器在 cut 之后才打开, 画布就绪后再切下一句字幕)
    const designer = admin.getByRole('dialog').filter({ hasText: '表单设计' }).last();
    // 登录页与首次导航必须在 shot 之前完成, 否则镜头会从登录页开始 (同 10-1 / 12-1).
    await openList(admin, '/office/bpm/form');
    const formRow = tbody(admin).first();
    await expect(formRow, '流程表单列表应有可设计的内置表单').toBeVisible({ timeout: 15000 });
    await rec.shot('11-1');
    await rec.cut(async () => {
      await tap(admin, formRow.getByRole('button', { name: /设\s*计/ }));
      await expect(designer, '应打开表单设计器').toBeVisible({ timeout: 15000 });
      await expect(designer.locator('.bpm-fd-lib-item').first(), '设计器应渲染组件库').toBeVisible({ timeout: 15000 });
      await settle(admin);
    });
    await glide(admin, designer);
    await rec.end();

    // 11-2 套用模板 -> 改标题与必填 -> 保存表单 (PUT /business/bpm/form/:id)
    await rec.shot('11-2');
    const formName = `演示请假单_${st.suffix}`;
    await tap(admin, designer.getByPlaceholder('表单名称'));
    await designer.getByPlaceholder('表单名称').fill('');
    await designer.getByPlaceholder('表单名称').pressSequentially(formName, { delay: 45 });
    const tplSelect = designer.locator('.ant-select').first();
    await glide(admin, tplSelect);
    await tap(admin, tplSelect);
    // AntD Select 的选项挂在 body 下的 .ant-select-item-option 里 (role=option 的节点在某些主题下被隐藏).
    await tap(admin, admin.locator('.ant-select-dropdown:visible .ant-select-item-option').filter({ hasText: '请假申请' }).first());
    const cards = designer.locator('.bpm-fd-card');
    await expect.poll(() => cards.count(), { timeout: 10000, message: '套用模板后画布应出现字段' }).toBeGreaterThan(0);
    // 选中第一个字段, 在右栏把标题改掉并勾选必填.
    await tap(admin, cards.first());
    const props = designer.locator('.bpm-fd-props, .bpm-fd-right').first();
    const titleInput = (await props.count() ? props : designer).locator('input').first();
    await tap(admin, titleInput);
    await titleInput.fill('');
    await titleInput.pressSequentially('请假事由(演示)', { delay: 40 });
    const saveResp = admin.waitForResponse(r => r.url().includes('/business/bpm/form/') && r.request().method() === 'PUT', { timeout: 20000 }).catch(() => null);
    await tap(admin, designer.getByRole('button', { name: '保存表单' }));
    const saved = await saveResp;
    if (saved) { const body = await saved.json().catch(() => ({})); expect(body.code, `保存表单: ${body.msg}`).toBe(200); }
    await expect(designer, '保存后设计器应关闭').toBeHidden({ timeout: 15000 }).catch(() => {});
    await settle(admin);
    // 保存后回到列表: 第一条表单行仍在 (设计器保存的是字段 JSON, 名称沿用原值).
    await expect(tbody(admin).first()).toBeVisible({ timeout: 10000 });
    await glide(admin, contentArea(admin));
    await settle(admin);
    await rec.end();
  },

  // 12 模型与分类维护: 新建流程分类 (真实 POST 落库), 再回模型列表对照分类归属.
  '12': async ({ pages, rec, st }) => {
    const admin = pages.admin;
    const catName = `演示分类_${st.suffix}`;

    // 12-1 流程分类 -> 新增 -> 填名称/编码/排序 -> 确定
    // 与 11-1 同理: 登录页与首次导航先走完再开镜头.
    await openList(admin, '/office/bpm/category');
    await rec.shot('12-1');
    await glide(admin, contentArea(admin));
    await rec.next();
    await dialogCreate(admin, {
      path: '/office/bpm/category', addButton: /新增流程分类|新增/,
      fill: async (p, modal) => {
        await typeInto(p, modal.getByPlaceholder('分类名称'), catName);
        await typeInto(p, modal.getByPlaceholder('编码'), `demo_${st.suffix}`);
        // 排序是 antd InputNumber: 这个主题下渲染成 text 输入框, 没有 role=spinbutton.
        await typeInto(p, modal.getByPlaceholder('排序'), '9');
      },
    });
    // 演示库累积了上百条历史分类 (测试遗留), 列表按 order_num/sort 排序, 新分类落在末页:
    // 落库真值改用与前端同一条查询的 HTTP 复核 (按名称过滤), 画面停在分类台账第一页.
    const found = await api(admin, 'GET', `/api/business/bpm/category?name=${encodeURIComponent(catName)}&page=1&size=10`);
    expect(found.total, `新建的分类应可经分类列表查到: ${catName}`).toBeGreaterThan(0);
    await settle(admin);
    await glide(admin, contentArea(admin));
    await settle(admin);
    await rec.end();

    // 12-2 回到流程模型列表, 展示模型与分类的归属关系
    await rec.shot('12-2');
    await openList(admin, '/office/bpm/model');
    const modelRow = tbody(admin).filter({ hasText: '请假' }).first();
    await expect(modelRow, '流程模型列表应有请假模板').toBeVisible({ timeout: 20000 });
    await glide(admin, modelRow);
    await settle(admin);
    await rec.end();
  },
};

test.describe('BPM 与办公一体化演示视频录屏 (真实逐步操作)', () => {
  test.setTimeout(3600000);

  test('流程建模发布 / 请假逐级审批 / 报销审批 / OA / HRM / CRM / 报表 (录屏 + 时间轴)', async ({ browser }) => {
    // DEMO_CHAPTERS="10" 只重录指定章: 不清空整个 raw (其它章 webm 合成仍需), 仅删被重录章的 webm.
    const only = process.env.DEMO_CHAPTERS ? process.env.DEMO_CHAPTERS.split(',').map(s => s.trim()).filter(Boolean) : null;
    const RESUME_FROM = (process.env.DEMO_RESUME_FROM || '').trim();
    const wanted = only || (RESUME_FROM ? S.chapters.map(c => c.no).filter(n => n >= RESUME_FROM) : null);
    fs.mkdirSync(RAW, { recursive: true });
    if (wanted) {
      for (const f of fs.readdirSync(RAW)) {
        if (wanted.some(c => f.startsWith(`ch-${c}-`) || f.startsWith(`ch-${c.slice(1)}-`))) fs.rmSync(path.join(RAW, f), { force: true });
      }
    } else {
      fs.rmSync(RAW, { recursive: true, force: true });
      fs.mkdirSync(RAW, { recursive: true });
    }
    // 光标与时间码条注入页面主世界 (context.addInitScript 只对之后新建的 document 生效, 恢复录屏上下文时还要用).
    const applyOverlays = p => Promise.all([installCursor.toString(), installClock.toString()].map(
      fn => p.evaluate(`(${fn})()`).catch(() => {})));
    const installOverlays = async (context) => {
      await context.addInitScript(installCursor);
      // 时间码条固定在视口底部; 若上层元素新建层叠上下文, 全屏接管的层会把它整段盖住 (曾导致整章解不出时间码).
      await context.addInitScript(installClock);
      await context.addInitScript(() => {
        const put = () => {
          const c = document.getElementById('__demo_clock');
          if (c) c.style.setProperty('z-index', '2147483647', 'important');
        };
        const id = setInterval(put, 200);
        setTimeout(() => clearInterval(id), 15000);
      });
    };
    const recorded = async () => {
      const context = await browser.newContext({ baseURL: BASE_URL, viewport: VIEWPORT, recordVideo: { dir: RAW, size: VIEWPORT } });
      await installOverlays(context);
      const page = await context.newPage();
      // 时间码 t0 取"首个页面开始加载"的时刻: Playwright 的 webm 第一帧正是那一刻,
      // 而上下文创建到第一次导航之间还有空白期. 用创建时刻当 t0 会让 identity 对齐整体偏晚 (画面领先字幕).
      const loaded = page.waitForEvent('load').catch(() => {});
      const rec_ctx = { context, page, t0: null, navs: [] };
      rec_ctx.t0Promise = loaded.then(() => (rec_ctx.t0 = Date.now()));
      // 章内的整页导航 (如审批链 approveTodoTask 的 goto) 会销毁注入的光标与时间码条, 录像里留下无法解码、
      // 也没有鼠标的洞. 导航一开始就重新注入, 并把它记进 reloads.json 供 compose.py 按段解码时间码.
      // 重新注入: 两者都可直接在当前页面主世界重跑, 对已加载的页面立即生效.
      rec_ctx.navs = kit.trackNav(page, () => Date.now(), applyOverlays);
      return rec_ctx;
    };

    // 只重录部分章节 (DEMO_CHAPTERS / DEMO_RESUME_FROM) 时沿用上次的 state.json: 新后缀会让 07/08 章找不到
    // 前序章节现场产生的实例, 而前序章节的 webm 这次并不重录, 画面与台账必须对得上.
    const partial = wanted && wanted.length > 0 && wanted.length < S.chapters.length;
    const saved = !fs.existsSync(path.join(OUT, 'state.json')) ? null
      : JSON.parse(fs.readFileSync(path.join(OUT, 'state.json'), 'utf8'));
    const reuse = partial && saved && saved.empName ? saved : null;
    console.log(reuse ? `partial run: reuse state suffix=${reuse.suffix}` : 'full run: new state suffix');

    // 准备 (不录像): 只建演示账号 (员工 + hr 候选人), 业务数据全部留给录屏镜头现场操作产生.
    // 复用旧 state 时不重跑 prepare, 但仍要先登录一次 admin, 后面的各章会各自登录.
    const prepCtx = await browser.newContext({ baseURL: BASE_URL, viewport: VIEWPORT });
    const prep = await prepCtx.newPage();
    await login(prep);
    // 每次整片录制换新后缀 (staff/title 也随之换), 复用旧后缀会命中上一次留下的账号与台账行.
    const st = reuse || await prepare(prep, Date.now().toString(36).slice(-4) + Math.floor(Math.random() * 4096).toString(36));
    await prepCtx.close();

    const creds = { admin: ['admin', 'admin123'], employee: [st.empName, PASSWORD], hr: [st.hrName, PASSWORD] };
    const clips = [];
    for (const chapter of S.chapters) {
      if (only && !only.includes(chapter.no)) continue;
      // DEMO_RESUME_FROM=<chapter>: 从指定章录到末章 (前序章节的 webm 已被 DEMO_CHAPTERS 一并跳过, 不会重新录制).
      if (RESUME_FROM && chapter.no < RESUME_FROM) continue;
      const whos = [...new Set(S.shots.filter(s => s.chapter === chapter.no).map(s => s.who))];
      const ctx = {};
      const errors = [];
      for (const who of whos) {
        ctx[who] = await recorded();
        ctx[who].page.on('pageerror', error => errors.push(`${who}: ${error.message}`));
        // 先导航到登录页, 避免录像开头一段空白 (webm 起点的页面时刻)
        await ctx[who].page.goto('/').catch(() => {});
        // 导航本身会重建 document: addInitScript 的新文档钩子在页面已加载时才补跑, 先显式装一次再等稳定.
        await applyOverlays(ctx[who].page);
        await settle(ctx[who].page);
        await ctx[who].page.getByPlaceholder('用户名').fill(creds[who][0]);
        await ctx[who].page.getByPlaceholder('密码').fill(creds[who][1]);
        await ctx[who].page.getByRole('button', { name: /登\s*录/ }).click();
        await expect.poll(() => ctx[who].page.evaluate(() => localStorage.getItem('ruoyi_token'))).toBeTruthy();
      }
      // recorder 用 now(who) = (Date.now() - pages[who].t0)/1000 记时刻: 传进去的必须带 t0 (ctx 里的 t0 是 Promise).
      const rec = kit.recorder(S, Object.fromEntries(Object.entries(ctx).map(([who, c]) => [who, { page: c.page, t0: c.t0 }])));
      const pages = Object.fromEntries(Object.entries(ctx).map(([k, v]) => [k, v.page]));
      try {
        await CHAPTERS[chapter.no]({ pages, rec, st });
        expect(errors, `第 ${chapter.no} 章页面错误`).toEqual([]);
      } finally {
        await wait(2500);
        for (const [who, c] of Object.entries(ctx)) {
          await c.context.close();
          const rel = `raw/ch-${chapter.no}-${who}.webm`;
          await c.page.video().saveAs(path.join(OUT, rel));
          await c.page.video().delete();
          c.rel = rel;
          // 导航时刻是台账时钟 (Date.now()); compose.py 需要的是"秒进录像": 以首个 load 为 0 点换算.
          fs.writeFileSync(path.join(OUT, rel.replace(/\.webm$/, '.reloads.json')),
            JSON.stringify(c.navs.map(n => ({ t: (n.T - c.t0) / 1000, clock: n.clock, url: n.url })), null, 2));
        }
      }
      expect([...new Set(rec.timeline.clips.map(c => c.shot))], `第 ${chapter.no} 章镜头须与分镜一致`)
        .toEqual(S.shots.filter(s => s.chapter === chapter.no).map(s => s.id));
      const t0s = await Promise.all(Object.values(ctx).map(c => c.t0Promise));
      const t0Of = Object.fromEntries(Object.keys(ctx).map((who, i) => [who, t0s[i]]));
      clips.push(...rec.timeline.clips.map(c => ({ ...c, video: ctx[c.who].rel, t0: t0Of[c.who] })));
    }
    const expectedShots = wanted ? S.shots.filter(s => wanted.includes(s.chapter)).map(s => s.id) : S.shots.map(s => s.id);
    expect([...new Set(clips.map(c => c.shot))]).toEqual(expectedShots);
    const outName = wanted ? 'timeline.partial.json' : 'timeline.json';
    fs.writeFileSync(path.join(OUT, outName),
      JSON.stringify({ viewport: VIEWPORT, recorded_at: new Date().toISOString(), clips }, null, 2));
    fs.writeFileSync(path.join(OUT, 'state.json'), JSON.stringify(st, null, 2));
  });
});
