#!/usr/bin/env node
// HC-PMS BPM 演示数据种子: 生成覆盖 待办/已办/已完结/已驳回 四种状态的请假与报销流程实例.
//
// 设计:
//   - 幂等: 通过 business_key 标记 (单号) 判定是否已存在, 存在则跳过, 重复执行不产生脏数据.
//   - 真实链路: 走 POST /api/business/oa/leave 与 /oa/reimburse, 同时写业务表 + biz_bpm_instance
//     + Flowable 运行时实例 (H2), 与页面看到的数据完全一致.
//   - 审批: 通过 GET /api/business/bpm/todo 找任务, POST /api/business/bpm/task/:id/approve|reject 推进.
//
// 前置: 后端已启动, admin 可登录 (口令见 .runtime/admin-password.txt 或 --password).
// 用法: node scripts/seed-bpm-demo.mjs [--base http://localhost:3100] [--password xxx]

const args = process.argv.slice(2);
const argValue = (name, fallback) => {
  const i = args.indexOf(name);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};
const BASE = argValue('--base', process.env.PMS_BASE || 'http://localhost:3100');
const ADMIN_PASSWORD = argValue('--password', process.env.PMS_ADMIN_PASSWORD || 'admin123');

const log = (...xs) => console.log(...xs);

async function api(method, path, body, token) {
  const res = await fetch(BASE + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let json;
  try { json = await res.json(); } catch { json = { code: res.status, msg: `HTTP ${res.status} 非JSON响应` }; }
  if (json.code !== 200) {
    const err = new Error(`${method} ${path} -> ${json.code}: ${json.msg}`);
    err.detail = json;
    throw err;
  }
  return json.data;
}

const T = { admin: null };
const get = (path) => api('GET', path, undefined, T.admin);
const post = (path, body) => api('POST', path, body || {}, T.admin);

async function login(username, password) {
  const data = await api('POST', '/api/auth/login', { username, password }, undefined);
  return data.token;
}

// ── 幂等判定 ──────────────────────────────────────────────────────────────

async function existingLeaveKeys() {
  const rows = await get('/api/business/oa/leave?page=1&size=200');
  return new Set((rows.rows || rows || []).map(r => r.reason));
}

async function existingReimburseKeys() {
  const rows = await get('/api/business/oa/reimburse?page=1&size=200');
  return new Set((rows.rows || rows || []).map(r => r.reason));
}

// ── 审批推进 ──────────────────────────────────────────────────────────────

// 请假 BPMN 的 HR 节点候选人硬编码为 hr, 种子必须先确保该账号存在.
const HR_PASSWORD = 'Hr@seed2026';

async function ensureHrUser() {
  const users = await get('/api/system/user?page=1&size=200');
  const rows = users.rows || users || [];
  if (rows.some(u => u.user_name === 'hr')) { log('[prep] hr 用户已存在'); return; }
  await post('/api/system/user', {
    user_name: 'hr', nick_name: 'HR专员', password: HR_PASSWORD,
    dept_id: 4, roles: [2], posts: [], status: '0', remark: 'BPM 演示数据: 请假审批 HR 确认节点候选人',
  });
  log('[prep] 已创建 hr 用户');
}

// 任务与业务单按 process-instance-id 关联, instance-name 只含用户名与天数.
async function todoTask(pid, token) {
  const todo = await api('GET', '/api/business/bpm/todo?page=1&size=200', undefined, token);
  const rows = todo.rows || todo || [];
  return rows.find(r => String(r['process-instance-id']) === String(pid)) || null;
}

// 本人待办为空时, 用其他候选人账号(hr)取任务, 覆盖候选人不是发起人的节点.
async function findTask(pid) {
  const mine = await todoTask(pid, T.admin);
  if (mine) return { task: mine, token: T.admin, who: 'admin' };
  if (!T.hr) return null;
  const theirs = await todoTask(pid, T.hr);
  return theirs ? { task: theirs, token: T.hr, who: 'hr' } : null;
}

async function approveAll(pid, label, maxSteps) {
  for (let i = 0; i < (maxSteps || 10); i++) {
    const hit = await findTask(pid);
    if (!hit) return i;
    const taskId = hit.task['task-id'];
    log(`[approve] ${label} task=${taskId} node=${hit.task.name || '?'} by=${hit.who}`);
    await api('POST', `/api/business/bpm/task/${taskId}/approve`, { comment: '演示数据自动审批' }, hit.token);
  }
  return maxSteps;
}

async function rejectFirst(pid, label) {
  const hit = await findTask(pid);
  if (!hit) { log(`[reject] ${label} 无待办, 跳过`); return; }
  const taskId = hit.task['task-id'];
  log(`[reject] ${label} task=${taskId} node=${hit.task.name || '?'} by=${hit.who}`);
  await api('POST', `/api/business/bpm/task/${taskId}/reject`, { comment: '演示数据: 资料不全予以驳回' }, hit.token);
}

// 发起接口返回的 process instance id 字段名随业务不同, 统一兜底.
const pidOf = r => r['leave-process-instance-id'] || r['reimburse-process-instance-id'] || r['process-instance-id'] || r.piid;

// 已存在业务单时回查其流程实例 id, 用于续棒审批.
async function pidOfReason(reason, listPath) {
  const rows = (await get(`${listPath}?page=1&size=200`)).rows || [];
  const row = rows.find(r => r.reason === reason);
  return row ? row.process_instance_id : null;
}

// ── 主流程 ────────────────────────────────────────────────────────────────

const LEAVES = [
  { days: 3, reason: 'DEMO-BPM-LEAVE-01 年假测试', mode: 'approve-all' },
  { days: 1, reason: 'DEMO-BPM-LEAVE-02 事假测试', mode: 'pending' },
  { days: 2, reason: 'DEMO-BPM-LEAVE-03 病假测试', mode: 'reject' },
];

const REIMBURSES = [
  { amount: 1280.5, reason: 'DEMO-BPM-REI-01 出差交通报销', mode: 'approve-all' },
  { amount: 460.0, reason: 'DEMO-BPM-REI-02 办公用品报销', mode: 'pending' },
];

async function main() {
  T.admin = await login('admin', ADMIN_PASSWORD);
  log(`[login] ok base=${BASE}`);

  await ensureHrUser();
  try { T.hr = await login('hr', HR_PASSWORD); } catch (e) {
    log(`[prep] hr 登录失败(${e.message}), HR 节点将无法自动审批`);
  }

  const haveLeave = await existingLeaveKeys();
  const haveRei = await existingReimburseKeys();
  log(`[state] 已有请假 ${haveLeave.size} 张, 报销 ${haveRei.size} 张`);

  let created = 0;

  for (const l of LEAVES) {
    const exists = Array.from(haveLeave).some(k => k && k.startsWith(l.reason));
    let pid = null;
    if (exists) {
      pid = await pidOfReason(l.reason, '/api/business/oa/leave');
      log(`[skip] 请假已存在 ${l.reason} pid=${pid}`);
    } else {
      const r = await post('/api/business/oa/leave', { days: l.days, reason: l.reason });
      pid = pidOf(r);
      log(`[create] 请假 ${l.reason} -> pid=${pid}`);
      created++;
    }
    if (l.mode === 'approve-all' && pid) await approveAll(pid, l.reason);
    else if (l.mode === 'reject' && !exists && pid) await rejectFirst(pid, l.reason);
  }

  for (const r0 of REIMBURSES) {
    const exists = Array.from(haveRei).some(k => k && k.startsWith(r0.reason));
    let pid = null;
    if (exists) {
      pid = await pidOfReason(r0.reason, '/api/business/oa/reimburse');
      log(`[skip] 报销已存在 ${r0.reason} pid=${pid}`);
    } else {
      const r = await post('/api/business/oa/reimburse', { amount: r0.amount, reason: r0.reason });
      pid = pidOf(r);
      log(`[create] 报销 ${r0.reason} -> pid=${pid}`);
      created++;
    }
    if (r0.mode === 'approve-all' && pid) await approveAll(pid, r0.reason);
  }

  log(`[done] 新建 ${created} 条流程实例`);
}

main().catch(e => {
  console.error(`[fail] ${e.message}`);
  if (e.detail) console.error(JSON.stringify(e.detail));
  process.exit(1);
});