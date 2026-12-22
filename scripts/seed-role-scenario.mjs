#!/usr/bin/env node
// HC-PMS 多角色真实业务场景种子脚本
// 用法: node scripts/seed-role-scenario.mjs [--base http://localhost:3035]
// 前置: 基于已有 walkthrough.db (含 DEMO-SEED-01..06) 的隔离数据库启动后端服务.
// 幂等: 可重复运行, 不会产生重复部门/角色/用户/配置/项目.

const args = process.argv.slice(2);
const argValue = (name, fallback) => {
  const i = args.indexOf(name);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};
const BASE = argValue('--base', process.env.PMS_BASE || 'http://localhost:3035');
const DEMO_PWD = 'Pms!2026';

const log = (...xs) => console.log(...xs);
const pad = n => String(n).padStart(2, '0');
const fmt = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const shift = n => { const d = new Date(); d.setDate(d.getDate() + n); return fmt(d); };
const daysAgo = n => shift(-n);

async function api(method, path, body, token) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(BASE + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let json;
  try { json = await res.json(); } catch { json = { code: res.status, msg: `HTTP ${res.status}` }; }
  if (json.code !== 200) {
    const err = new Error(`${method} ${path} -> ${json.code}: ${json.msg}`);
    err.status = json.code;
    err.detail = json;
    throw err;
  }
  return json.data;
}

const T = {};
const U = {};
const D = {};
const S = {};

const get = (path, token = T.admin) => api('GET', path, undefined, token);
const post = (path, body, token = T.admin) => api('POST', path, body, token);
const put = (path, body, token = T.admin) => api('PUT', path, body, token);

async function login(username, password = DEMO_PWD) {
  const data = await api('POST', '/api/auth/login', { username, password });
  return data.token;
}

async function cmd(pid, suffix, body, token = T.admin) {
  const p = await get(`/api/pms/projects/${pid}`, token);
  return post(`/api/pms/projects/${pid}${suffix}`, { ...body, version: p.version }, token);
}

// ── 1. 部门架构 ──────────────────────────────────────────────────────────

async function ensureDepts() {
  const list = await get('/api/system/dept');
  const root = list.find(d => d.dept_name === '红创科技') || list[0];
  D.root = root.dept_id;
  const specs = ['售前方案部', '项目管理部', '研发工程部', '质量保障部', '财务成本部', '总经办'];
  for (const name of specs) {
    let dept = (await get('/api/system/dept')).find(d => d.dept_name === name);
    if (!dept) {
      await post('/api/system/dept', {
        parent_id: D.root, dept_name: name, order_num: specs.indexOf(name) + 1, status: '0',
      });
      dept = (await get('/api/system/dept')).find(d => d.dept_name === name);
      log(`[dept] 创建部门: ${name} (id=${dept.dept_id})`);
    }
    D[name] = dept.dept_id;
  }
}

// ── 2. 六大真实业务角色与岗位账号 ─────────────────────────────────────────

const ROLE_SPECS = [
  {
    key: 'pms_presales', name: '售前方案工程师',
    user: 'presales_wu', nick: '吴工（售前）', dept: '售前方案部',
    menuIds: [5000, 5001, 5005, 5006, 5016, 5046, 5047, 5048, 5010, 5012],
  },
  {
    key: 'pms_pm', name: '高级项目经理',
    user: 'pm_zhang', nick: '张工（项目经理）', dept: '项目管理部',
    menuIds: [
      5000, 5001, 5002, 5004, 5005, 5006, 5016, 5046, 5047, 5048,
      5010, 5011, 5012, 5013, 5014, 5015, 5033,
      4000, 4001,
    ],
  },
  {
    key: 'pms_engineer', name: '研发与现场执行',
    user: 'eng_wang', nick: '王工（工程执行）', dept: '研发工程部',
    // 明确不包含财务查看/审批/建项/关闭/配置权限
    menuIds: [5000, 5001, 5005, 5006, 5016, 5046, 5010, 5012],
  },
  {
    key: 'pms_qa_reviewer', name: '质量与独立评审',
    user: 'qa_li', nick: '李总监（质量评审）', dept: '质量保障部',
    menuIds: [
      5000, 5001, 5002, 5004, 5005, 5006, 5016, 5046, 5047,
      5010, 5030, 5031, 5036, 5037, 5043,
    ],
  },
  {
    key: 'pms_finance', name: '财务成本负责人',
    user: 'fin_chen', nick: '陈经理（财务成本）', dept: '财务成本部',
    menuIds: [
      5000, 5001, 5002, 5004, 5005, 5007, 5008, 5016, 5046,
      5010, 5032, 5033, 5034, 5035, 5044,
    ],
  },
  {
    key: 'pms_executive', name: '总经理与PMO',
    user: 'boss_zhao', nick: '赵总（总经理）', dept: '总经办',
    // 严格只读决策 + 智能项目助手
    menuIds: [
      5000, 5001, 5002, 5004, 5006, 5007, 5008, 5016, 5046,
      5010, 5033, 5043,
      4000, 4001,
    ],
  },
];

async function ensureRolesAndUsers() {
  for (const spec of ROLE_SPECS) {
    let roles = await get('/api/system/role');
    let role = roles.find(r => r.role_key === spec.key);
    if (!role) {
      await post('/api/system/role', {
        role_name: spec.name, role_key: spec.key, role_sort: 10,
        status: '0', data_scope: '1', 'menu-ids': spec.menuIds,
      });
      roles = await get('/api/system/role');
      role = roles.find(r => r.role_key === spec.key);
      log(`[role] 创建角色: ${spec.name} (${spec.key}, id=${role.role_id})`);
    } else {
      await put(`/api/system/role/${role.role_id}`, {
        role_name: spec.name, role_key: spec.key, role_sort: role.role_sort || 10,
        status: '0', data_scope: '1', 'menu-ids': spec.menuIds,
      });
    }
    const opts = await get('/api/pms/options');
    let user = (opts.users || []).find(u => u.user_name === spec.user);
    if (!user) {
      await post('/api/system/user', {
        user_name: spec.user, nick_name: spec.nick, password: DEMO_PWD,
        dept_id: D[spec.dept], roles: [role.role_id], posts: [], status: '0',
        remark: '多角色培训场景演示账号',
      });
      const again = await get('/api/pms/options');
      user = (again.users || []).find(u => u.user_name === spec.user);
      log(`[user] 创建账号: ${spec.user} / ${spec.nick} (id=${user.user_id})`);
    }
    U[spec.user] = user.user_id;
    T[spec.user] = await login(spec.user, DEMO_PWD);
  }
}

// ── 3. 平台级业务配置 (模板 / 售前清单 / 报表指标 / 季度经营目标) ────────

async function ensurePublishedConfig(kind, matchFn, body, reason = '多角色场景配置发布') {
  const rows = (await get(`/api/pms/config/${kind}`)).rows || [];
  let row = rows.find(matchFn);
  if (!row) {
    const created = await post(`/api/pms/config/${kind}`, body);
    row = created;
  }
  if (row.status === 'draft') {
    await post(`/api/pms/config/${kind}/${row.id}/publish`, { reason });
    const again = (await get(`/api/pms/config/${kind}`)).rows || [];
    row = again.find(r => r.id === row.id) || row;
    log(`[config] 发布 ${kind}: ${row.code || row.label || row.name}`);
  }
  return row;
}

async function ensureTemplatesAndConfigs() {
  const tplRows = (await get('/api/pms/config/project-template')).rows || [];
  let tpl = tplRows.find(r => r.code === 'TPL-EQUIPMENT' && r.status === 'published');
  if (!tpl) {
    await post('/api/pms/config/project-template/import', { code: 'TPL-EQUIPMENT' });
    const again = (await get('/api/pms/config/project-template')).rows || [];
    tpl = again.find(r => r.code === 'TPL-EQUIPMENT');
    if (tpl.status !== 'published') {
      await post(`/api/pms/config/project-template/${tpl.id}/publish`, { reason: '发布设备模板' });
    }
  }
  S.templateId = tpl.id;
  // 尽量也导入并发布整线模板（如存在）
  if (!tplRows.find(r => r.code === 'TPL-LINE')) {
    try {
      const imp = await post('/api/pms/config/project-template/import', { code: 'TPL-LINE' });
      await post(`/api/pms/config/project-template/${imp.id}/publish`, { reason: '发布整线工程模板' });
      S.lineTemplateId = imp.id;
      log(`[config] 发布整线模板 TPL-LINE (${imp.id})`);
    } catch {
      S.lineTemplateId = S.templateId;
    }
  } else {
    const lt = tplRows.find(r => r.code === 'TPL-LINE');
    if (lt.status === 'draft') {
      await post(`/api/pms/config/project-template/${lt.id}/publish`, { reason: '发布整线工程模板' });
    }
    S.lineTemplateId = lt.id;
  }

  // 售前应交资料清单
  const reqDocs = ['技术协议签字版', '商务合同扫描件', '客户厂房布局图', '工艺参数确认表'];
  const optDocs = ['客户现场安全须知'];
  for (const [code, name, line] of [
    ['HT-2026-EP08', '华能双行星制浆整线应交清单', '新能源整线'],
    ['HT-2026-PS09', '宁德视觉检测单元应交清单', '智能检测设备'],
    ['default', '通用装备交付售前应交清单', '通用装备'],
  ]) {
    await ensurePublishedConfig('presales-checklist', r => r.code === code, {
      code, name, product_line: line, required_docs: reqDocs, optional_docs: optDocs,
      description: '立项交接前必须核对收齐并绑定受控文档版本的标准资料清单',
    });
  }

  // 报表指标
  const metrics = [
    { object_type: 'project', aggregate: 'count', unit: 'count', label: '在管项目总数', description: '当前授权范围内全部项目数' },
    { object_type: 'project', aggregate: 'avg', field: 'overall_percent', unit: 'percent', label: '平均项目进度', description: '各项目整体加权进度均值' },
    { object_type: 'task', aggregate: 'count', unit: 'count', label: 'WBS 任务总数', description: '所有授权项目下的分解任务数量' },
    { object_type: 'cost-entry', aggregate: 'sum', field: 'amount_minor', unit: 'money', label: '已登记费用总额', description: '仅财务权限可见的成本明细累计金额' },
  ];
  for (const m of metrics) {
    await ensurePublishedConfig('report-metric', r => r.label === m.label, m);
  }

  // 季度经营目标 (2026 Q4)
  const targets = [
    { year: 2026, quarter: 4, metric: 'revenue', target_value: '180000.00', currency: 'CNY', basis: '按当季结项项目已批准决算收入口径' },
    { year: 2026, quarter: 4, metric: 'gross_margin', target_value: '35000.00', currency: 'CNY', basis: '按当季结项项目决算毛利口径' },
    { year: 2026, quarter: 4, metric: 'closed_projects', target_value: 2, basis: '当季完成正式关闭归档项目数' },
    { year: 2026, quarter: 4, metric: 'on_time_rate', target_value: 85, basis: '当季准时结项项目占比目标' },
  ];
  for (const t of targets) {
    const code = `${t.year}Q${t.quarter}-${t.metric}`;
    await ensurePublishedConfig('quarterly-target', r => r.code === code, t);
  }
}

// ── 4. 通用项目辅助 ───────────────────────────────────────────────────────

async function findProject(no) {
  const list = await get('/api/pms/projects?page=1&size=100');
  return (list.rows || []).find(r => r.project_no === no) || null;
}

async function ensureMember(pid, userId, role) {
  const members = await get(`/api/pms/projects/${pid}/members`);
  if ((members.rows || []).some(m => m.user_id === userId)) return;
  await post(`/api/pms/projects/${pid}/members`, { user_id: userId, role });
}

async function ensureDoc(pid, code, title, filename, content, token = T.pm_zhang) {
  const g = await get(`/api/pms/projects/${pid}/governance`, token);
  const exist = (g.documents || []).find(d => d.code === code);
  if (exist) return exist;
  const created = await cmd(pid, '/governance/documents', { code, title, filename, content }, token);
  return created.result;
}

async function ensureGateApproved(pid, gateType, title, evId) {
  const g = await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang);
  const tpl = (g.gate_templates || []).find(x => x.gate_type === gateType);
  if (!tpl) return null;
  let gate = (g.gates || []).find(x => x.template_id === tpl.id);
  if (gate && ['approved', 'waived'].includes(gate.status)) return gate;
  if (!gate) {
    gate = (await cmd(pid, '/governance/gates', {
      template_id: tpl.id, title, reviewer_id: U.qa_li,
    }, T.pm_zhang)).result;
  }
  if (['draft', 'ready', 'rejected'].includes(gate.status)) {
    const fresh = (await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang)).gates.find(x => x.id === gate.id);
    const checks = (fresh.checks || []).map(c => ({ code: c.code, passed: true, evidence_ids: c.required ? [evId] : [] }));
    await cmd(pid, `/governance/gates/${gate.id}/checks`, { checks }, T.pm_zhang);
    await cmd(pid, `/governance/gates/${gate.id}/submit`, {}, T.pm_zhang);
  }
  const cur = (await get(`/api/pms/projects/${pid}/governance`, T.qa_li)).gates.find(x => x.id === gate.id);
  if (cur.status === 'in_review') {
    await cmd(pid, `/governance/gates/${cur.id}/decision`,
      { decision: 'approved', reason: '独立核验证据完整，同意放行' }, T.qa_li);
  }
  return cur;
}

async function transitionTo(pid, target, reason, token = T.pm_zhang) {
  const rank = { draft: 0, initiated: 1, planning: 2, execution: 3, closing: 4, closed: 5 };
  const p = await get(`/api/pms/projects/${pid}`, token);
  if (rank[p.status] >= rank[target]) return;
  await cmd(pid, '/transition', { status: target, reason }, token);
  log(`  [status] ${p.project_no}: ${p.status} -> ${target}`);
}

// ── 5. 主线项目 A: HC-2026-EP08 (执行中全流程协作场景) ─────────────────────

async function buildFlagshipProject() {
  let row = await findProject('HC-2026-EP08');
  if (!row) {
    row = await post('/api/pms/projects', {
      project_no: 'HC-2026-EP08',
      name: '华能新能源二期全自动双行星制浆整线项目',
      customer: '华能新能源科技有限公司',
      contract_no: 'HT-2026-EP08',
      project_type: 'equipment',
      dept_id: D['项目管理部'],
      manager_id: U.pm_zhang,
      start_date: daysAgo(45),
      end_date: shift(90),
    }, T.pm_zhang);
    log(`[project] 创建旗舰项目 HC-2026-EP08 (${row.project_id})`);
  }
  const pid = row.project_id;
  for (const [uname, role] of [
    ['presales_wu', 'editor'], ['eng_wang', 'editor'], ['qa_li', 'viewer'],
    ['fin_chen', 'editor'], ['boss_zhao', 'viewer'],
  ]) {
    await ensureMember(pid, U[uname], role);
  }

  // 应用模板
  let g = await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang);
  if (!(g.template_instances || []).length) {
    await cmd(pid, '/governance/template-instances', {
      template_id: S.templateId, reason: '按标准交付模板初始化项目结构、阶段关口与收尾清单',
    }, T.pm_zhang);
  }

  // 售前受控文档 + 完整售前资料交接（已批准）
  const docTech = await ensureDoc(pid, 'PS-01', '技术协议签字版', 'tech-agreement.txt', '双行星制浆整线产能与安全指标双方签字版。', T.presales_wu);
  const docComm = await ensureDoc(pid, 'PS-02', '商务合同扫描件', 'sales-contract.txt', '合同金额与付款里程碑正式盖章版。', T.presales_wu);
  const docLayout = await ensureDoc(pid, 'PS-03', '客户厂房布局图', 'plant-layout.txt', '二期 B 车间动力电/压缩空气接口位置图。', T.presales_wu);
  const docSpec = await ensureDoc(pid, 'PS-04', '工艺参数确认表', 'process-spec.txt', '浆料粘度、搅拌转速及真空度参数表。', T.presales_wu);
  const docEv = await ensureDoc(pid, 'EV-EP08-01', '工程验证与检验报告', 'ev-ep08.txt', '装配交检、联调及现场验证受控记录。', T.pm_zhang);

  const ps = await get(`/api/pms/projects/${pid}/presales`, T.presales_wu);
  if (!(ps.rows || []).length) {
    const created = await cmd(pid, '/presales', {
      title: '华能二期合同与技术协议交接',
      source: 'local',
      reference_no: 'HT-2026-EP08',
      owner_id: U.presales_wu,
      items: [
        { name: '技术协议签字版', document_ids: [docTech.id] },
        { name: '商务合同扫描件', document_ids: [docComm.id] },
        { name: '客户厂房布局图', document_ids: [docLayout.id] },
        { name: '工艺参数确认表', document_ids: [docSpec.id] },
      ],
    }, T.presales_wu);
    await cmd(pid, `/presales/${created.result.id}/submit`, { reviewer_id: U.qa_li, reason: '四项必交资料已全部绑定受控文档，提请审核' }, T.presales_wu);
    await cmd(pid, `/presales/${created.result.id}/approve`, { reason: '必交资料齐备，同意转入立项' }, T.qa_li);
  }

  // 进入立项 + 章程批准
  await transitionTo(pid, 'initiated', '售前交接已批准，正式启动项目立项');
  g = await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang);
  if (!(g.charters || []).some(c => c.status === 'approved')) {
    let ch = (g.charters || [])[0];
    if (!ch) {
      ch = (await cmd(pid, '/governance/charters', {
        title: '华能二期双行星制浆整线项目章程',
        objective: '按期交付整线设备并一次通过出厂验收（FAT）与现场验收（SAT）',
        scope: '机械电气设计、长周期备料、厂内装配联调、出厂发运及现场安装陪产',
        success_criteria: '整线节拍达标、安全联锁合规、预算偏差控制在 ±5% 以内',
        sponsor_id: U.boss_zhao,
      }, T.pm_zhang)).result;
    }
    if (['draft', 'rejected'].includes(ch.status)) {
      await cmd(pid, `/governance/charters/${ch.id}/submit`, { reviewer_id: U.qa_li }, T.pm_zhang);
    }
    const freshCh = (await get(`/api/pms/projects/${pid}/governance`, T.qa_li)).charters.find(c => c.id === ch.id);
    if (freshCh.status === 'in_review') {
      await cmd(pid, `/governance/charters/${ch.id}/decision`, { decision: 'approved', reason: '目标、范围及成功标准符合合同约定' }, T.qa_li);
    }
  }

  // 进入计划 + 需求/干系人/沟通/会议 + 计划基线批准
  await transitionTo(pid, 'planning', '章程已批准，进入计划编制阶段');
  g = await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang);
  for (const [code, text, cat, vm] of [
    ['URS-01', '双行星搅拌工位单批混合周期不超过 45 分钟', '性能', 'test'],
    ['URS-02', '整线连续无故障运行 8 小时', '性能', 'test'],
    ['URS-03', '真空上料与安全门联锁符合行业安全规范', '安全', 'inspection'],
  ]) {
    if (!(g.requirements || []).some(r => r.code === code)) {
      await cmd(pid, '/governance/requirements', { code, text, category: cat, priority: 'required', owner_id: U.eng_wang, verification_method: vm }, T.pm_zhang);
    }
  }
  g = await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang);
  for (const req of g.requirements || []) {
    if (!(g.traces || []).some(t => t.requirement_id === req.id)) {
      await cmd(pid, '/governance/traces', { requirement_id: req.id, target_kind: 'document', target_id: docEv.id, relation: 'verifies' }, T.pm_zhang);
    }
  }
  if (!(g.stakeholders || []).length) {
    await cmd(pid, '/governance/stakeholders', { code: 'SH-01', name: '华能设备部周经理', role: '客户代表', category: 'customer', interest: 'high', influence: 'high', owner_id: U.pm_zhang }, T.pm_zhang);
    await cmd(pid, '/governance/stakeholders', { code: 'SH-02', name: '李总监', role: '质量与独立评审', category: 'internal', interest: 'high', influence: 'high', owner_id: U.qa_li }, T.pm_zhang);
  }
  if (!(g.meetings || []).length) {
    await cmd(pid, '/governance/meetings', {
      title: '华能二期整线项目启动与交底会', held_on: daysAgo(30),
      minutes: '对齐双行星主机交期、关键里程碑、周报节奏与双方接口人。',
      attendee_ids: [U.pm_zhang, U.presales_wu, U.eng_wang, U.qa_li, U.fin_chen], meeting_type: 'regular',
    }, T.pm_zhang);
  }

  let p = await get(`/api/pms/projects/${pid}/planning`, T.pm_zhang);
  let leaves = (p.tasks || []).filter(t => t.task_type !== 'summary');
  if (!leaves.length) {
    await cmd(pid, '/planning/derive', { reason: '按模板阶段与结构节点派生计划任务' }, T.pm_zhang);
    p = await get(`/api/pms/projects/${pid}/planning`, T.pm_zhang);
    leaves = (p.tasks || []).filter(t => t.task_type !== 'summary');
  }
  // 将前三项叶子任务分配给王工（其中第1项设为已逾期以触发待办提醒）
  if (leaves.length >= 2) {
    for (let i = 0; i < Math.min(3, leaves.length); i++) {
      const t = leaves[i];
      if (t.owner_id !== U.eng_wang) {
        await cmd(pid, `/tasks/${t.task_id}`, {
          name: t.name, owner_id: U.eng_wang,
          planned_start: i === 0 ? daysAgo(25) : daysAgo(15),
          planned_end: i === 0 ? daysAgo(3) : shift(14 + i * 7),
        }, T.pm_zhang).catch(() => {});
      }
    }
  }
  // 批准计划基线
  p = await get(`/api/pms/projects/${pid}/planning`, T.pm_zhang);
  if (!(p.baselines || []).some(b => b.status === 'approved')) {
    if (!(p.baselines || []).length) {
      await cmd(pid, '/planning/submit', { comment: '计划基线编制完成，提请独立审核批准' }, T.pm_zhang);
    }
    const sub = (await get(`/api/pms/projects/${pid}/planning`, T.qa_li)).baselines.find(b => b.status === 'submitted');
    if (sub) {
      await cmd(pid, `/planning/baselines/${sub.baseline_id}/review`, { decision: 'approved', comment: '工期与资源安排合理，准予冻结基线' }, T.qa_li);
    }
  }

  // 需求确认关口 & 进入执行
  await ensureGateApproved(pid, 'requirement-confirm', '需求确认 Gate', docEv.id);
  await transitionTo(pid, 'execution', '章程、计划基线与需求确认关口均已批准，正式进入执行阶段');

  // 风险与问题（含 1 项高风险升级待李总监确认！）
  g = await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang);
  if (!(g.risks || []).some(r => r.title.includes('防爆电机'))) {
    await cmd(pid, '/governance/risks', {
      title: '防爆主电机进口轴承交期紧张', probability: 4, impact: 4,
      owner_id: U.eng_wang, mitigation: '启动备选国产替代方案评估，锁定两周安全库存',
      due_date: shift(10), response_strategy: 'mitigate', risk_category: 'schedule',
    }, T.pm_zhang);
  }
  if (!(g.risks || []).some(r => r.title.includes('现场动力电'))) {
    await cmd(pid, '/governance/risks', {
      title: '客户车间动力电桥架未如期完工', probability: 2, impact: 3,
      owner_id: U.eng_wang, mitigation: '每周与华能土建团队同步接口完工节点',
      due_date: shift(21), response_strategy: 'transfer', risk_category: 'external',
    }, T.pm_zhang);
  }
  if (!(g.issues || []).some(i => i.title.includes('减速机底座'))) {
    await cmd(pid, '/governance/issues', {
      title: '行星减速机安装底座孔位需二次确认', severity: 'major', owner_id: U.eng_wang, due_date: shift(5),
    }, T.pm_zhang);
  }

  // 推进部分任务进度 + 进度快照
  p = await get(`/api/pms/projects/${pid}/planning`, T.pm_zhang);
  leaves = (p.tasks || []).filter(t => t.task_type !== 'summary');
  for (let i = 0; i < Math.min(2, leaves.length); i++) {
    const t = leaves[i];
    if (t.percent_complete === 0) {
      await cmd(pid, `/tasks/${t.task_id}/feedback`, {
        status: 'in_progress', percent_complete: i === 0 ? 75 : 40, remaining_days: i === 0 ? 2 : 6,
        comment: i === 0 ? '已完成主机装配联调前准备，等待孔位复核' : '正在推进电控柜布线与 PLC 点位核对',
        actual_start: daysAgo(14),
      }, T.eng_wang);
    }
  }
  if (!(p.progress_history || []).length) {
    await cmd(pid, '/planning/snapshot', {}, T.pm_zhang);
  }

  // 工程交付: 备料 -> BOM冻结齐套 -> 装配6步 -> SIT批准 -> FAT待李总监审批！
  let del = await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang);
  const reqIds = (await get(`/api/pms/projects/${pid}/governance`, T.pm_zhang)).requirements.map(r => r.id);
  const firstTask = leaves[0];
  let mr = (del.material_requests || []).find(x => x.code === 'MR-EP08');
  if (!mr) {
    mr = (await cmd(pid, '/delivery/material-requests', {
      code: 'MR-EP08', title: '双行星主机长周期关键件备料', request_type: 'long_lead',
      owner_id: U.eng_wang, needed_on: shift(15),
      items: [
        { code: 'MTR-37KW', name: '防爆主驱动电机', quantity: 2, unit: '台' },
        { code: 'PLC-S1500', name: '主控 PLC 与安全模块', quantity: 1, unit: '套' },
      ],
      task_id: firstTask.task_id, requirement_ids: reqIds,
    }, T.pm_zhang)).result;
  }
  if (mr.status === 'draft') {
    await cmd(pid, `/delivery/material-requests/${mr.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: [docEv.id] }, T.pm_zhang);
  }
  mr = (await get(`/api/pms/projects/${pid}/delivery`, T.qa_li)).material_requests.find(x => x.code === 'MR-EP08');
  if (mr.status === 'in_review') {
    await cmd(pid, `/delivery/material-requests/${mr.id}/decision`, { decision: 'approved', reason: '关键件规格与技术协议一致' }, T.qa_li);
  }

  del = await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang);
  let bom = (del.boms || []).find(x => x.code === 'BOM-EP08');
  if (!bom) {
    bom = (await cmd(pid, '/delivery/boms', { code: 'BOM-EP08', title: '双行星整线冻结 BOM', material_request_id: mr.id }, T.pm_zhang)).result;
  }
  if (['draft', 'rejected'].includes(bom.status)) {
    await cmd(pid, `/delivery/boms/${bom.id}/freeze`, { reviewer_id: U.qa_li, evidence_ids: [docEv.id] }, T.pm_zhang);
  }
  bom = (await get(`/api/pms/projects/${pid}/delivery`, T.qa_li)).boms.find(x => x.code === 'BOM-EP08');
  if (bom.status === 'in_review') {
    await cmd(pid, `/delivery/boms/${bom.id}/decision`, { decision: 'approved', reason: 'BOM 版本核对无误，同意冻结' }, T.qa_li);
  }
  bom = (await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang)).boms.find(x => x.code === 'BOM-EP08');
  if (['frozen', 'partial'].includes(bom.status)) {
    await cmd(pid, `/delivery/boms/${bom.id}/kit`, {
      items: (bom.items || []).map(i => ({ code: i.code, available_quantity: i.quantity })), evidence_ids: [docEv.id],
    }, T.pm_zhang);
  }
  await ensureGateApproved(pid, 'kitting', '零件齐套放行 Gate (G4)', docEv.id);

  del = await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang);
  let asm = (del.assemblies || []).find(x => x.code === 'ASM-EP08');
  if (!asm) {
    asm = (await cmd(pid, '/delivery/assemblies', {
      code: 'ASM-EP08', title: '双行星主机上岛装配与交检', bom_id: bom.id,
      owner_id: U.eng_wang, task_id: firstTask.task_id, requirement_ids: reqIds,
    }, T.pm_zhang)).result;
  }
  if (['draft', 'rejected'].includes(asm.status)) {
    await cmd(pid, `/delivery/assemblies/${asm.id}/start`, { evidence_ids: [docEv.id] }, T.eng_wang);
  }
  asm = (await get(`/api/pms/projects/${pid}/delivery`, T.eng_wang)).assemblies.find(x => x.code === 'ASM-EP08');
  const doneSteps = new Set((asm.steps || []).map(s => s.step));
  for (const [step, ago, note] of [
    ['on_island', 12, '主机框架与行星箱体上岛定位'],
    ['assembling', 10, '驱动电机、减速机与真空管路安装完成'],
    ['unit_inspection', 8, '单机空载运行与同轴度检验合格'],
    ['wiring_inspection', 7, '动力与安全门联锁接线复核合格'],
    ['off_island', 6, '装配完成下岛进入联合调试'],
    ['handover', 5, '正式移交测试组开展联调'],
  ]) {
    if (!doneSteps.has(step)) {
      await cmd(pid, `/delivery/assemblies/${asm.id}/steps`, { step, actual_date: daysAgo(ago), note, evidence_ids: [docEv.id] }, T.eng_wang);
    }
  }
  asm = (await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang)).assemblies.find(x => x.code === 'ASM-EP08');
  if (asm.status === 'in_progress') {
    await cmd(pid, `/delivery/assemblies/${asm.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: [docEv.id] }, T.pm_zhang);
  }
  asm = (await get(`/api/pms/projects/${pid}/delivery`, T.qa_li)).assemblies.find(x => x.code === 'ASM-EP08');
  if (asm.status === 'in_review') {
    await cmd(pid, `/delivery/assemblies/${asm.id}/decision`, { decision: 'approved', reason: '六步装配记录与证据完整通过' }, T.qa_li);
  }
  await ensureGateApproved(pid, 'assembly-test-handover', '装配与测试交接 Gate (G5)', docEv.id);

  // SIT 已批准 + FAT 提交待李总监审批
  del = await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang);
  let sit = (del.tests || []).find(x => x.code === 'SIT-EP08');
  if (!sit) {
    sit = (await cmd(pid, '/delivery/tests', {
      code: 'SIT-EP08', title: '整线厂内联调试验（SIT）', assembly_id: asm.id, test_type: 'SIT',
      owner_id: U.eng_wang, criteria: [{ code: 'C01', title: '单批混合周期 ≤ 45 分钟且联锁可靠', required: true }],
      task_id: firstTask.task_id, requirement_ids: reqIds,
    }, T.pm_zhang)).result;
  }
  if (['draft', 'rejected'].includes(sit.status)) {
    await cmd(pid, `/delivery/tests/${sit.id}/results`, {
      checks: [{ code: 'C01', passed: true, actual: '实测周期 41 分钟，急停与门锁联锁一次触发有效', evidence_ids: [docEv.id] }],
      due_date: shift(20),
    }, T.eng_wang);
  }
  sit = (await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang)).tests.find(x => x.code === 'SIT-EP08');
  if (['ready', 'rejected'].includes(sit.status)) {
    await cmd(pid, `/delivery/tests/${sit.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: [docEv.id] }, T.pm_zhang);
  }
  sit = (await get(`/api/pms/projects/${pid}/delivery`, T.qa_li)).tests.find(x => x.code === 'SIT-EP08');
  if (sit.status === 'in_review') {
    await cmd(pid, `/delivery/tests/${sit.id}/decision`, { decision: 'approved', reason: 'SIT 实测指标优于协议要求' }, T.qa_li);
  }

  del = await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang);
  let fat = (del.tests || []).find(x => x.code === 'FAT-EP08');
  if (!fat) {
    fat = (await cmd(pid, '/delivery/tests', {
      code: 'FAT-EP08', title: '客户见证出厂验收（FAT）', assembly_id: asm.id, test_type: 'FAT',
      owner_id: U.eng_wang, criteria: [{ code: 'F01', title: '连续 8 小时带料运行无故障', required: true }],
      task_id: firstTask.task_id, requirement_ids: reqIds,
    }, T.pm_zhang)).result;
  }
  if (['draft', 'rejected'].includes(fat.status)) {
    await cmd(pid, `/delivery/tests/${fat.id}/results`, {
      checks: [{ code: 'F01', passed: true, actual: '连续运行 8 小时温升正常、浆料细度均匀达标', evidence_ids: [docEv.id] }],
      due_date: shift(10),
    }, T.eng_wang);
  }
  fat = (await get(`/api/pms/projects/${pid}/delivery`, T.pm_zhang)).tests.find(x => x.code === 'FAT-EP08');
  if (['ready', 'rejected'].includes(fat.status)) {
    await cmd(pid, `/delivery/tests/${fat.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: [docEv.id] }, T.pm_zhang);
  }

  // 实际工时: 1条已批 + 1条待陈经理审核!
  const fin = await get(`/api/pms/projects/${pid}/finance`, T.fin_chen);
  if ((fin.time_entries || []).length === 0) {
    const t1 = (await cmd(pid, '/time-entries', {
      task_id: firstTask.task_id, work_date: daysAgo(5), hours: 8,
      note: '完成双行星主机减速机装配与空载联调', reviewer_id: U.fin_chen,
    }, T.eng_wang)).result;
    await cmd(pid, `/time-entries/${t1.id}/review`, { decision: 'approved', reason: '工时与装配日志核对一致' }, T.fin_chen);
    await cmd(pid, '/time-entries', {
      task_id: firstTask.task_id, work_date: daysAgo(1), hours: 7.5,
      note: '完成安全门联锁测试与 FAT 陪产记录整理', reviewer_id: U.fin_chen,
    }, T.eng_wang);
  }

  // 成本四算 (admin 提交，fin_chen 独立批准，满足提审分离) + 预算红线 + 采购承诺
  const fNow = await get(`/api/pms/projects/${pid}/finance`, T.fin_chen);
  for (const [kind, name, rev, entries] of [
    ['estimate', '项目概算 V1', '420000.00', [['material', '核心主机与外购电机', '220000.00'], ['labor', '设计与装配人工', '95000.00'], ['manufacturing', '机加工与表面处理', '45000.00']]],
    ['budget', '项目控制预算 V1', '420000.00', [['material', '核心主机与外购电机', '210000.00'], ['labor', '设计与装配人工', '90000.00'], ['manufacturing', '机加工与表面处理', '42000.00']]],
    ['actual', '当期核算成本 V1', '420000.00', [['material', '首批关键件采购核算', '185000.00'], ['labor', '已核准装配调试人工', '62000.00'], ['travel', '现场技术对接差旅', '8500.00']]],
  ]) {
    let cv = (fNow.cost_versions || []).find(x => x.kind === kind);
    if (!cv) {
      cv = (await cmd(pid, '/cost-versions', { kind, period: '2026-12', currency: 'CNY', name, revenue: rev, reviewer_id: U.fin_chen }, T.admin)).result;
    }
    if (cv.status === 'draft') {
      if (!(cv.entries || []).length) {
        let idx = 1;
        for (const [category, label, amount] of entries) {
          await cmd(pid, `/cost-versions/${cv.id}/entries`, {
            category, label, amount, source_ref: `SRC-EP08-${kind.toUpperCase()}-0${idx++}`,
          }, T.admin);
        }
      }
      await cmd(pid, `/cost-versions/${cv.id}/submit`, {}, T.admin);
    }
    const freshCv = (await get(`/api/pms/projects/${pid}/finance`, T.fin_chen)).cost_versions.find(x => x.id === cv.id);
    if (freshCv && freshCv.status === 'submitted') {
      await cmd(pid, `/cost-versions/${cv.id}/review`, { decision: 'approved', reason: '单据来源清晰，口径核对通过' }, T.fin_chen);
    }
  }
  const fAfter = await get(`/api/pms/projects/${pid}/finance`, T.fin_chen);
  if (!(fAfter.commitments || []).length) {
    await cmd(pid, '/commitments', {
      code: 'PO-EP08-01', period: '2026-12', kind: 'purchase',
      supplier: '西门子工业自动化（中国）有限公司', currency: 'CNY', gross: '68000.00',
      base_currency: 'CNY', exchange_rate: '1', description: 'PLC 主控柜及安全光幕采购承诺',
      reviewer_id: U.fin_chen,
    }, T.admin).catch(e => log('  [warn] commitment skip:', e.message));
  }
  if (!(fAfter.budget_rules || []).some(r => r.project_id === pid)) {
    await cmd(pid, '/budget-rules', { baseline: 'budget', threshold_pct: 80, action: 'warn', note: '预算消耗达 80% 时向财务与项目经理预警' }, T.fin_chen).catch(() => {});
    await cmd(pid, '/budget-rules', { baseline: 'budget', threshold_pct: 100, action: 'block', note: '超过控制预算 100% 时阻断新增支出审批' }, T.fin_chen).catch(() => {});
  }
  log(`[done] HC-2026-EP08 就绪 (pid=${pid})`);
}

// ── 6. 主线项目 B: HC-2026-PS09 (售前交接退回补交演示场景) ───────────────

async function buildPresalesProject() {
  let row = await findProject('HC-2026-PS09');
  if (!row) {
    row = await post('/api/pms/projects', {
      project_no: 'HC-2026-PS09',
      name: '宁德时代四期高速叠片视觉检测单元',
      customer: '宁德时代新能源科技股份有限公司',
      contract_no: 'HT-2026-PS09',
      project_type: 'equipment',
      dept_id: D['售前方案部'],
      manager_id: U.pm_zhang,
      start_date: daysAgo(5),
      end_date: shift(120),
    }, T.pm_zhang);
    log(`[project] 创建售前交接场景项目 HC-2026-PS09 (${row.project_id})`);
  }
  const pid = row.project_id;
  for (const [uname, role] of [['presales_wu', 'editor'], ['qa_li', 'viewer'], ['boss_zhao', 'viewer']]) {
    await ensureMember(pid, U[uname], role);
  }
  await transitionTo(pid, 'initiated', '商机确认进入立项前售前资料交接阶段');
  const d1 = await ensureDoc(pid, 'ND-01', '技术协议签字版', 'nd-tech.txt', '叠片视觉检测精度 ±0.05mm 双方签字版。', T.presales_wu);
  const d2 = await ensureDoc(pid, 'ND-02', '商务合同扫描件', 'nd-contract.txt', '合同号 HT-2026-PS09 盖章电子版。', T.presales_wu);
  await ensureDoc(pid, 'ND-03', '客户厂房布局图', 'nd-layout.txt', '四期产线检测工位安装与走线布局图。', T.presales_wu);
  await ensureDoc(pid, 'ND-04', '工艺参数确认表', 'nd-process.txt', '极片尺寸规格、节拍及光照环境参数表。', T.presales_wu);

  const ps = await get(`/api/pms/projects/${pid}/presales`, T.presales_wu);
  if (!(ps.rows || []).length) {
    const rec = await cmd(pid, '/presales', {
      title: '宁德四期检测单元售前资料交接单',
      source: 'crm',
      reference_no: 'HT-2026-PS09',
      owner_id: U.presales_wu,
      items: [
        { name: '技术协议签字版', document_ids: [d1.id] },
        { name: '商务合同扫描件', document_ids: [d2.id] },
      ],
    }, T.presales_wu);
    await cmd(pid, `/presales/${rec.result.id}/return`, {
      reason: '缺少客户厂房布局图和工艺参数确认表，请补齐并绑定文档版本后再提交评审',
    }, T.qa_li);
  }
  log(`[done] HC-2026-PS09 就绪 (pid=${pid})`);
}

// ── 7. 将高层、财务、质量角色加入现有 DEMO-SEED 项目组合 & 执行扫描提醒 ─────

async function attachPortfolioRolesAndScan() {
  const list = await get('/api/pms/projects?page=1&size=100');
  for (const proj of list.rows || []) {
    if (!proj.project_no.startsWith('DEMO-SEED-')) continue;
    if (['closed', 'cancelled'].includes(proj.status)) continue;
    for (const [uname, role] of [['boss_zhao', 'viewer'], ['fin_chen', 'viewer'], ['qa_li', 'viewer']]) {
      await ensureMember(proj.project_id, U[uname], role).catch(() => {});
    }
  }
  // 立即扫描生成逾期提醒与本地通知
  await post('/api/pms/scan', {}).catch(e => log('[warn] scan:', e.message));
  log('[scan] 已完成当日项目扫描与本地通知生成');
}

async function main() {
  T.admin = await login('admin', 'admin123');
  await ensureDepts();
  await ensureRolesAndUsers();
  await ensureTemplatesAndConfigs();
  await buildFlagshipProject();
  await buildPresalesProject();
  await attachPortfolioRolesAndScan();
  log('\n✅ 多角色业务场景数据准备完成！');
}

main().catch(err => {
  console.error('\n[失败]', err.message);
  if (err.detail) console.error('[响应]', JSON.stringify(err.detail).slice(0, 500));
  process.exit(1);
});
