#!/usr/bin/env node
// 尚水智能 PMO 访谈落地示范项目灌装脚本 (幂等)
// 用法: node scripts/seed-shangshui-demo.mjs [--base http://106.12.6.24:34269]

const args = process.argv.slice(2);
const argVal = (name, fallback) => {
  const i = args.indexOf(name);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};
const BASE = argVal('--base', process.env.PMS_BASE || 'http://127.0.0.1:3000');
const ADMIN_PWD = process.env.ADMIN_PWD || 'admin123';
const DEMO_PWD = process.env.DEMO_PWD || 'Pms!2026';

const log = (...xs) => console.log('[shangshui-seed]', ...xs);

async function api(method, path, body, token) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(BASE + path, {
    method, headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let json;
  try { json = await res.json(); } catch { json = { code: res.status, msg: `HTTP ${res.status}` }; }
  if (json.code !== 200) {
    const e = new Error(`${method} ${path} -> ${json.code}: ${json.msg}`);
    e.status = json.code;
    throw e;
  }
  return json.data;
}

const get = (p, t) => api('GET', p, undefined, t);
const post = (p, b, t) => api('POST', p, b, t);
const put = (p, b, t) => api('PUT', p, b, t);
const login = async (username, password = DEMO_PWD) =>
  (await post('/api/auth/login', { username, password })).token;

async function ensureRole(adminToken, roleKey, roleName, perms) {
  const list = await get('/api/system/role?pageSize=200', adminToken);
  const rows = list.rows || list;
  const hit = rows.find(r => (r.role_key || r.roleKey) === roleKey);
  if (hit) return hit.role_id || hit.roleId;
  const menuRes = await get('/api/system/menu', adminToken);
  const allMenus = Array.isArray(menuRes) ? menuRes : (menuRes.rows || menuRes.data || []);
  const flat = [];
  const walk = arr => (arr || []).forEach(m => { flat.push(m); walk(m.children); });
  walk(allMenus);
  const menuIds = flat
    .filter(m => {
      const p = m.perms || '';
      const path = m.path || '';
      return perms.includes(p) ||
             ['pms', 'project', 'portfolio', 'dashboard', 'todo', 'search', 'notifications'].includes(path) ||
             path.startsWith('pms/');
    })
    .map(m => m.menu_id || m.menuId);
  await post('/api/system/role', {
    role_name: roleName, role_key: roleKey, role_sort: 55,
    status: '0', menu_ids: [...new Set(menuIds)], remark: '尚水示范：子计划分权隔离角色（无全项目计划编辑权）'
  }, adminToken);
  const again = await get('/api/system/role?pageSize=200', adminToken);
  const created = (again.rows || again).find(r => (r.role_key || r.roleKey) === roleKey);
  return created.role_id || created.roleId;
}

async function ensureUser(adminToken, username, nickName, roleId, deptId = 1) {
  const opts = await get('/api/pms/options', adminToken);
  const hit = (opts.users || []).find(u => (u.user_name || u.userName) === username);
  if (hit) {
    const uid = hit.user_id || hit.userId;
    await put(`/api/system/user/${uid}`, { roles: [roleId] }, adminToken).catch(() => {});
    return uid;
  }
  await post('/api/system/user', {
    user_name: username, nick_name: nickName, password: DEMO_PWD,
    dept_id: deptId, status: '0', roles: [roleId], remark: '尚水智能示范账号'
  }, adminToken);
  const again = await get('/api/pms/options', adminToken);
  const created = (again.users || []).find(u => (u.user_name || u.userName) === username);
  log(`created user ${username} (${nickName}) id=${created.user_id || created.userId}`);
  return created.user_id || created.userId;
}

async function ensureProject(adminToken, payload) {
  const list = await get('/api/pms/projects?page_size=200', adminToken);
  const rows = list.rows || list;
  const hit = rows.find(p => p.project_no === payload.project_no);
  if (hit) return hit;
  const created = await post('/api/pms/projects', payload, adminToken);
  log(`created project ${payload.project_no} id=${created.project_id}`);
  return created;
}

async function getVer(pid, token) {
  return (await get(`/api/pms/projects/${pid}`, token)).version;
}

async function ensureMember(adminToken, pid, userId, role) {
  const ms = await get(`/api/pms/projects/${pid}/members`, adminToken);
  const rows = ms.rows || ms;
  if (rows.some(m => m.user_id === userId)) return;
  await post(`/api/pms/projects/${pid}/members`, {
    user_id: userId, role
  }, adminToken);
}

async function ensureNode(token, pid, parentId, nodeType, nodeCode, name) {
  const ns = (await get(`/api/pms/projects/${pid}/nodes`, token)).rows || [];
  const hit = ns.find(n => n.node_code === nodeCode);
  if (hit) return hit;
  return await post(`/api/pms/projects/${pid}/nodes`, {
    parent_id: parentId, node_type: nodeType, node_code: nodeCode, name
  }, token);
}

async function ensureTask(token, pid, taskDef) {
  const plan = await get(`/api/pms/projects/${pid}/planning`, token);
  const hit = (plan.tasks || []).find(t => t.wbs_code === taskDef.wbs_code);
  if (hit) return hit;
  const res = await post(`/api/pms/projects/${pid}/tasks`, {
    ...taskDef, version: await getVer(pid, token)
  }, token);
  return res.result || res;
}

async function feedbackIfBelow(token, pid, task, targetPct, status, comment) {
  const plan = await get(`/api/pms/projects/${pid}/planning`, token);
  const cur = (plan.tasks || []).find(t => t.task_id === task.task_id);
  if (!cur || (cur.percent_complete || 0) >= targetPct) return;
  const remaining = status === 'done' ? 0 : Math.max(1, Math.ceil((cur.duration_days || 5) * (100 - targetPct) / 100));
  await post(`/api/pms/projects/${pid}/tasks/${task.task_id}/feedback`, {
    version: await getVer(pid, token), status, percent_complete: targetPct,
    remaining_days: remaining, comment
  }, token);
}

async function advanceToExecution(adminToken, pmToken, directorToken, pid, reviewerId) {
  const p = await get(`/api/pms/projects/${pid}`, adminToken);
  if (['execution', 'closing', 'closed'].includes(p.status)) return;
  if (p.status === 'draft') {
    await post(`/api/pms/projects/${pid}/transition`, {
      status: 'initiated', reason: '尚水示范立项启动', version: await getVer(pid, adminToken)
    }, adminToken);
  }
  const p2 = await get(`/api/pms/projects/${pid}`, adminToken);
  if (p2.status === 'initiated') {
    await post(`/api/pms/projects/${pid}/transition`, {
      status: 'planning', reason: '进入多层级计划编制', version: await getVer(pid, adminToken)
    }, adminToken);
  }
  // 简化：尝试通过正常章程+基线审批流推进；若当前已无待审章程则创建并审批
  const gov = await get(`/api/pms/projects/${pid}/governance`, adminToken);
  const charters = (gov.charters || []).filter(c => c.status === 'approved');
  if (!charters.length) {
    let ch = (gov.charters || [])[0];
    if (!ch) {
      const r = await post(`/api/pms/projects/${pid}/governance/charters`, {
        title: '项目章程与目标范围',
        objective: '按期保质交付干法电极成膜整线6台单机',
        scope: '整线设计/采购/制造/厂内FAT/现场SAT',
        success_criteria: 'FAT与SAT一次通过，齐套率100%',
        sponsor_id: reviewerId,
        version: await getVer(pid, pmToken)
      }, pmToken);
      ch = r.result || r;
    }
    if (['draft', 'rejected'].includes(ch.status)) {
      await post(`/api/pms/projects/${pid}/governance/charters/${ch.id}/submit`, {
        reviewer_id: reviewerId, version: await getVer(pid, pmToken)
      }, pmToken);
    }
    try {
      await post(`/api/pms/projects/${pid}/governance/charters/${ch.id}/decision`, {
        decision: 'approved', reason: '总监批准章程', version: await getVer(pid, directorToken)
      }, directorToken);
    } catch (e) { log(`charter decide note: ${e.message}`); }
  }
  // 计划基线
  const pl = await get(`/api/pms/projects/${pid}/planning`, adminToken);
  if (pl.plan_status === 'draft' && (pl.tasks || []).some(t => t.task_type !== 'summary')) {
    const sr = await post(`/api/pms/projects/${pid}/planning/submit`, {
      comment: '提交首版多层级主计划基线', version: await getVer(pid, pmToken)
    }, pmToken);
    const bl = sr.result || sr;
    try {
      await post(`/api/pms/projects/${pid}/planning/baselines/${bl.baseline_id}/review`, {
        decision: 'approved', comment: '批准首版基线', version: await getVer(pid, directorToken)
      }, directorToken);
    } catch (e) { log(`baseline review note: ${e.message}`); }
  }
  // 必需准入关口（execution stage gate）+ 证据文档
  const gov2 = await get(`/api/pms/projects/${pid}/governance`, adminToken);
  let doc = (gov2.documents || []).find(d => d.code === 'DOC-SS-G1');
  if (!doc) {
    const dr = await post(`/api/pms/projects/${pid}/governance/documents`, {
      code: 'DOC-SS-G1', title: '尚水整线章程与多层级主计划准入确认书',
      filename: 'shangshui-g1-approval.txt',
      content: '确认章程、L0-L3分权子计划结构与时间窗红线已评审通过，准予进入执行阶段。',
      version: await getVer(pid, pmToken)
    }, pmToken);
    doc = dr.result || dr;
  }
  let execTpl = (gov2.gate_templates || []).find(t => t.stage === 'execution' && t.required);
  if (!execTpl) {
    const tr = await post(`/api/pms/projects/${pid}/governance/gate-templates`, {
      code: 'GT-SS-EXEC', title: '执行阶段准入评审(G1)', stage: 'execution', required: true,
      checks: [{ code: 'C1', title: '章程与主计划基线已批准', required: true, require_released: false }],
      version: await getVer(pid, pmToken)
    }, pmToken);
    execTpl = tr.result || tr;
  }
  const gov3 = await get(`/api/pms/projects/${pid}/governance`, adminToken);
  let execGate = (gov3.gates || []).find(x => x.template_id === execTpl.id);
  if (!execGate) {
    const gr = await post(`/api/pms/projects/${pid}/governance/gates`, {
      template_id: execTpl.id, title: 'G1 执行准入评审', reviewer_id: reviewerId,
      version: await getVer(pid, pmToken)
    }, pmToken);
    execGate = gr.result || gr;
  }
  if (['draft', 'ready', 'rejected'].includes(execGate.status)) {
    await post(`/api/pms/projects/${pid}/governance/gates/${execGate.id}/checks`, {
      checks: [{ code: 'C1', passed: true, evidence_ids: [doc.id] }],
      version: await getVer(pid, pmToken)
    }, pmToken);
    await post(`/api/pms/projects/${pid}/governance/gates/${execGate.id}/submit`, {
      version: await getVer(pid, pmToken)
    }, pmToken);
  }
  const gov4 = await get(`/api/pms/projects/${pid}/governance`, directorToken);
  const curGate = (gov4.gates || []).find(x => x.id === execGate.id);
  if (curGate && curGate.status === 'in_review') {
    await post(`/api/pms/projects/${pid}/governance/gates/${curGate.id}/decision`, {
      decision: 'approved', reason: '总监核验准入条件达成，放行进入执行',
      version: await getVer(pid, directorToken)
    }, directorToken);
  }
  try {
    await post(`/api/pms/projects/${pid}/transition`, {
      status: 'execution', reason: '正式进入多角色分权执行阶段', version: await getVer(pid, directorToken)
    }, directorToken);
  } catch (e) {
    log(`transition->execution note: ${e.message}`);
  }
}

async function main() {
  log(`connecting to ${BASE}`);
  const adminToken = await login('admin', ADMIN_PWD);
  const subplanRoleId = await ensureRole(adminToken, 'ss_subplan_pm', '子计划负责人/工程师(分权)', [
    'pms:project:list', 'pms:project:query', 'pms:dashboard:query'
  ]);
  const roles = (await get('/api/system/role?pageSize=200', adminToken));
  const roleRows = roles.rows || roles;
  const adminRole = roleRows.find(r => (r.role_key || r.roleKey) === 'admin');
  const pmRole = roleRows.find(r => ['pms_pm', 'pms_manager', 'pms-pm', 'project_manager'].includes(r.role_key || r.roleKey)) || adminRole;

  const opts = await get('/api/pms/options', adminToken);
  const deptId = (opts.depts && opts.depts[0]?.dept_id) || 1;
  const users = opts.users || [];
  const pmZhangUser = users.find(u => u.user_name === 'pm_zhang');

  const directorId = await ensureUser(adminToken, 'director_zhou', '周总监(项目总监)', adminRole.role_id || adminRole.roleId, deptId);
  const pmZhangId = pmZhangUser ? pmZhangUser.user_id : await ensureUser(adminToken, 'pm_zhang', '张工(主PM)', pmRole.role_id || pmRole.roleId, deptId);
  const designPmId = await ensureUser(adminToken, 'design_pm_lin', '林工(设计子计划PM)', subplanRoleId, deptId);
  const mfgPmId = await ensureUser(adminToken, 'mfg_pm_wu', '吴工(制造子计划PM)', subplanRoleId, deptId);
  const engZhaoId = await ensureUser(adminToken, 'eng_zhao', '赵工(机械工程师)', subplanRoleId, deptId);

  const directorToken = await login('director_zhou');
  const pmToken = pmZhangUser ? await login('pm_zhang') : adminToken;
  const designToken = await login('design_pm_lin');
  const mfgToken = await login('mfg_pm_wu');
  const engToken = await login('eng_zhao');

  // 1. 大项目群 L0
  const pgm = await ensureProject(adminToken, {
    project_no: 'PGM-SS-2026-01',
    name: '尚水智能·干法电极整线大项目群',
    customer: '头部动力电池客户（示范）',
    contract_no: 'HT-SS-2026-GROUP',
    project_type: 'line',
    project_level: 'program',
    manager_id: directorId,
    dept_id: deptId,
    start_date: '2026-01-05',
    end_date: '2026-12-31',
    delivery_terms: '整线多订单组合交付'
  });

  // 2. 订单项目 L1: SS-2026-LINE01 (6台单机)
  const line1 = await ensureProject(adminToken, {
    project_no: 'SS-2026-LINE01',
    name: '宁德基地干法电极双线成膜整线订单（6台单机）',
    customer: '头部动力电池客户（宁德基地）',
    contract_no: 'HT-SS-2026-0101',
    sales_order_no: 'SO-ERP-2026-0101',
    customer_delivery_date: '2026-06-30',
    procurement_cycle_days: 45,
    delivery_terms: '厂内FAT+现场SAT',
    project_type: 'line',
    project_level: 'order',
    parent_project_id: pgm.project_id,
    manager_id: pmZhangId,
    dept_id: deptId,
    start_date: '2026-02-01',
    end_date: '2026-06-30'
  });

  // 3. 订单项目 L1: SS-2026-LINE02 (辅线)
  const line2 = await ensureProject(adminToken, {
    project_no: 'SS-2026-LINE02',
    name: '干法预混备料辅线配套订单',
    customer: '头部动力电池客户（宁德基地）',
    contract_no: 'HT-SS-2026-0102',
    sales_order_no: 'SO-ERP-2026-0102',
    customer_delivery_date: '2026-07-15',
    procurement_cycle_days: 35,
    delivery_terms: '厂内FAT+现场联调',
    project_type: 'equipment',
    project_level: 'order',
    parent_project_id: pgm.project_id,
    manager_id: pmZhangId,
    dept_id: deptId,
    start_date: '2026-02-10',
    end_date: '2026-07-15'
  });

  // 项目成员 (design_pm_lin/mfg_pm_wu/eng_zhao 仅授予 viewer 成员身份，真实检验子计划分权!)
  for (const [uid, role] of [[directorId, 'viewer'], [pmZhangId, 'manager'], [designPmId, 'viewer'], [mfgPmId, 'viewer'], [engZhaoId, 'viewer']]) {
    await ensureMember(adminToken, line1.project_id, uid, role);
  }
  await ensureMember(adminToken, line2.project_id, directorId, 'viewer');

  // 6 台单机 PBS 结构树
  const ns1 = (await get(`/api/pms/projects/${line1.project_id}/nodes`, adminToken)).rows || [];
  const rootNode = ns1.find(n => n.node_type === 'main');
  const subMain = await ensureNode(adminToken, line1.project_id, rootNode.node_id, 'sub', 'SS-L1-MAIN', '主机成膜单元（#1-#3）');
  const subAux = await ensureNode(adminToken, line1.project_id, rootNode.node_id, 'sub', 'SS-L1-AUX', '分切与收卷单元（#4-#6）');
  const m1 = await ensureNode(adminToken, line1.project_id, subMain.node_id, 'machine', 'SS-M1', '主机#1 干法压延成膜机');
  for (let i = 2; i <= 3; i++) await ensureNode(adminToken, line1.project_id, subMain.node_id, 'machine', `SS-M${i}`, `主机#${i} 干法压延成膜机`);
  for (let i = 4; i <= 6; i++) await ensureNode(adminToken, line1.project_id, subAux.node_id, 'machine', `SS-M${i}`, `单机#${i} 精密分切/收卷机`);

  // 主计划与独立子计划容器 (由主 PM/管理员创建)
  const m1Root = await ensureTask(adminToken, line1.project_id, {
    wbs_code: 'M1', name: '主机#1 干法压延成膜机（主计划）', task_type: 'summary',
    duration_days: 0, start_date: '2026-02-01', node_id: m1.node_id, owner_id: pmZhangId
  });
  const m1Des = await ensureTask(adminToken, line1.project_id, {
    wbs_code: 'M1-DES', name: '主机#1 设计子计划', task_type: 'summary',
    parent_id: m1Root.task_id, duration_days: 0, start_date: '2026-02-01', node_id: m1.node_id,
    subplan_flag: 1, subplan_owner_id: designPmId, window_end_date: '2026-02-28',
    data_source_mode: 'plm_release', owner_id: designPmId
  });
  const m1Kit = await ensureTask(adminToken, line1.project_id, {
    wbs_code: 'M1-KIT', name: '主机#1 ERP 齐套监控（禁报工）', task_type: 'task',
    parent_id: m1Root.task_id, duration_days: 10, start_date: '2026-02-20', node_id: m1.node_id,
    data_source_mode: 'erp_kitting', owner_id: pmZhangId
  });
  const m1Mfg = await ensureTask(adminToken, line1.project_id, {
    wbs_code: 'M1-MFG', name: '主机#1 制造子计划（ERP工单）', task_type: 'summary',
    parent_id: m1Root.task_id, duration_days: 0, start_date: '2026-03-01', node_id: m1.node_id,
    subplan_flag: 1, subplan_owner_id: mfgPmId, window_end_date: '2026-04-15',
    data_source_mode: 'erp_wo_receipt', owner_id: mfgPmId
  });

  // 由设计 PM 林工（无全项目 edit 权限）在所辖设计子计划内拆解 4 个专业设计块!
  const d1 = await ensureTask(designToken, line1.project_id, {
    wbs_code: 'M1-DES.01', name: '机架结构设计', task_type: 'task',
    parent_id: m1Des.task_id, duration_days: 5, start_date: '2026-02-02', owner_id: engZhaoId, data_source_mode: 'plm_release'
  });
  const d2 = await ensureTask(designToken, line1.project_id, {
    wbs_code: 'M1-DES.02', name: '传动辊系设计', task_type: 'task',
    parent_id: m1Des.task_id, duration_days: 5, start_date: '2026-02-06', owner_id: engZhaoId, data_source_mode: 'plm_release'
  });
  const d3 = await ensureTask(designToken, line1.project_id, {
    wbs_code: 'M1-DES.03', name: '电气与倍福控制设计', task_type: 'task',
    parent_id: m1Des.task_id, duration_days: 5, start_date: '2026-02-12', owner_id: designPmId, data_source_mode: 'manual_report'
  });
  await ensureTask(designToken, line1.project_id, {
    wbs_code: 'M1-DES.04', name: '气动与除尘管道设计（超窗预警）', task_type: 'task',
    parent_id: m1Des.task_id, duration_days: 5, start_date: '2026-02-25', owner_id: designPmId, data_source_mode: 'manual_report'
  });

  // 由制造 PM 吴工（无全项目 edit 权限）拆解 3 张 ERP 生产工单!
  await ensureTask(mfgToken, line1.project_id, {
    wbs_code: 'M1-MFG.01', name: '主机焊接与机加', task_type: 'task',
    parent_id: m1Mfg.task_id, duration_days: 10, start_date: '2026-03-02',
    data_source_mode: 'erp_wo_receipt', external_work_order: 'WO-ERP-20260301', owner_id: mfgPmId
  });
  await ensureTask(mfgToken, line1.project_id, {
    wbs_code: 'M1-MFG.02', name: '辊系装配与动平衡', task_type: 'task',
    parent_id: m1Mfg.task_id, duration_days: 10, start_date: '2026-03-16',
    data_source_mode: 'erp_wo_receipt', external_work_order: 'WO-ERP-20260302', owner_id: mfgPmId
  });
  await ensureTask(mfgToken, line1.project_id, {
    wbs_code: 'M1-MFG.03', name: '电控柜配线与点动', task_type: 'task',
    parent_id: m1Mfg.task_id, duration_days: 8, start_date: '2026-03-30',
    data_source_mode: 'erp_wo_receipt', external_work_order: 'WO-ERP-20260303', owner_id: mfgPmId
  });

  // M2-M6 五台单机骨架 + 各台启动里程碑/任务（符合空汇总禁止提审守卫）
  for (let i = 2; i <= 6; i++) {
    const mx = await ensureTask(adminToken, line1.project_id, {
      wbs_code: `M${i}`, name: `单机#${i} 协同子计划骨架`, task_type: 'summary',
      duration_days: 0, start_date: '2026-02-15', owner_id: pmZhangId,
      subplan_flag: i === 2 ? 1 : 0, subplan_owner_id: i === 2 ? designPmId : undefined,
      window_end_date: i === 2 ? '2026-03-20' : undefined
    });
    await ensureTask(adminToken, line1.project_id, {
      wbs_code: `M${i}.01`, name: `单机#${i} 方案对接与排期细化`, task_type: 'task',
      parent_id: mx.task_id, duration_days: 5, start_date: '2026-02-16',
      owner_id: i === 2 ? designPmId : pmZhangId,
      data_source_mode: i <= 3 ? 'plm_release' : 'manual_report'
    });
  }

  // 辅线项目 SS-2026-LINE02 任务
  const l2t1 = await ensureTask(adminToken, line2.project_id, {
    wbs_code: 'PRE-01', name: '干法预混机方案设计与出图', task_type: 'task',
    duration_days: 10, start_date: '2026-02-10', owner_id: pmZhangId
  });
  await ensureTask(adminToken, line2.project_id, {
    wbs_code: 'PRE-02', name: '预混机机加与总装', task_type: 'task',
    duration_days: 10, start_date: '2026-02-25', owner_id: pmZhangId,
    data_source_mode: 'erp_wo_receipt', external_work_order: 'WO-ERP-20260401'
  });

  // 推进两个项目到 execution
  await advanceToExecution(adminToken, pmToken, directorToken, line1.project_id, directorId);
  await advanceToExecution(adminToken, pmToken, directorToken, line2.project_id, directorId);

  // 工程师/设计 PM 报工 -> 精确卷积 60%!
  try {
    await feedbackIfBelow(engToken, line1.project_id, d1, 100, 'done', '机架焊接图与三维数模已定型');
    await feedbackIfBelow(engToken, line1.project_id, d2, 100, 'done', '压延主辊与传动系校核完成');
    await feedbackIfBelow(designToken, line1.project_id, d3, 40, 'in_progress', '倍福 PLC IO 清单与主柜布局进行中');
  } catch (e) { log(`line1 feedback note: ${e.message}`); }

  try {
    await feedbackIfBelow(adminToken, line2.project_id, l2t1, 80, 'in_progress', '辅线总图评审中');
  } catch (e) { log(`line2 feedback note: ${e.message}`); }

  // 初始 ERP 齐套与汇联易示例归集（幂等批次号）
  try {
    await post(`/api/pms/projects/${line1.project_id}/transition-import/erp-kitting`, {
      version: await getVer(line1.project_id, adminToken),
      batch_no: 'INIT-SS-KIT-20261226',
      reason: '尚水示范初始 ERP 齐套快照 (3/5 齐套 = 60%)',
      rows: [
        { bom_code: 'BOM-SS-M1-01', material_code: 'MAT-ROLLER-01', material_name: '精密压延主辊(陶瓷涂层)', required_qty: 2, available_qty: 2, unit: '件', task_wbs: 'M1-KIT' },
        { bom_code: 'BOM-SS-M1-01', material_code: 'MAT-FRAME-01', material_name: '整体焊接机架组件', required_qty: 1, available_qty: 1, unit: '套', task_wbs: 'M1-KIT' },
        { bom_code: 'BOM-SS-M1-01', material_code: 'MAT-SERVO-01', material_name: '高扭矩直驱伺服电机', required_qty: 4, available_qty: 4, unit: '台', task_wbs: 'M1-KIT' },
        { bom_code: 'BOM-SS-M1-01', material_code: 'MAT-VALVE-02', material_name: '防爆气动比例阀组', required_qty: 6, available_qty: 3, unit: '套', task_wbs: 'M1-KIT' },
        { bom_code: 'BOM-SS-M1-01', material_code: 'MAT-PLC-01', material_name: '倍福主控 PLC 模块', required_qty: 2, available_qty: 1, unit: '套', task_wbs: 'M1-KIT' }
      ]
    }, adminToken);
    log('imported initial ERP kitting snapshot');
  } catch (e) { log(`kitting init note: ${e.message}`); }

  // 财务四算示范数据 (SS-2026-LINE01: 合同收入 ¥6,800,000.00)
  // 1) 已批准立项概算 v1 (¥4,850,000.00, 毛利率 28.7%)
  // 2) 已批准目标预算 v1 (¥4,620,000.00, 毛利率 32.1%, 较概算压降 ¥230,000.00)
  // 3) 执行期动态核算草稿 v1 (基础 ¥2,165,000.00 + 后续导入 OA/汇联易自动合并)
  // 4) 已批准采购承诺 PO-SS-2026-01 (¥1,280,000.00, 已转实付 ¥640,000.00)
  async function ensureCostVersion(kind, period, name, revenue, entries, approve = false) {
    const fin = await get(`/api/pms/projects/${line1.project_id}/finance`, adminToken);
    const existing = (fin.cost_versions || []).find(v => v.kind === kind && v.name === name && v.status !== 'cancelled');
    if (existing) return existing;
    const cr = await post(`/api/pms/projects/${line1.project_id}/cost-versions`, {
      version: await getVer(line1.project_id, adminToken),
      kind, period, currency: 'CNY', revenue, name, reviewer_id: directorId
    }, adminToken);
    const cv = cr.result || cr;
    for (const e of entries) {
      await post(`/api/pms/projects/${line1.project_id}/cost-versions/${cv.id}/entries`, {
        version: await getVer(line1.project_id, adminToken),
        ...e
      }, adminToken);
    }
    if (approve) {
      await post(`/api/pms/projects/${line1.project_id}/cost-versions/${cv.id}/submit`, {
        version: await getVer(line1.project_id, adminToken)
      }, adminToken);
      await post(`/api/pms/projects/${line1.project_id}/cost-versions/${cv.id}/review`, {
        version: await getVer(line1.project_id, directorToken),
        decision: 'approved',
        reason: `总监独立批准${name}`
      }, directorToken);
    }
    log(`created cost version ${kind} "${name}" (approve=${approve})`);
    return cv;
  }

  try {
    await ensureCostVersion('estimate', '2026-02', '立项售前概算（整线6台）', '6800000.00', [
      { category: 'material', label: '[概算] 核心精密压延与电控主材', amount: '3100000.00', source_ref: 'EST-MAT-2026' },
      { category: 'labor', label: '[概算] 机械/电气研发与调试人工', amount: '680000.00', source_ref: 'EST-LAB-2026' },
      { category: 'manufacturing', label: '[概算] 厂内焊接装配与FAT制造', amount: '760000.00', source_ref: 'EST-MFG-2026' },
      { category: 'travel', label: '[概算] 宁德基地交底与SAT差旅', amount: '160000.00', source_ref: 'EST-TRV-2026' },
      { category: 'other', label: '[概算] 检测外协与包装运保', amount: '150000.00', source_ref: 'EST-OTH-2026' }
    ], true);

    await ensureCostVersion('budget', '2026-02', '目标控制预算（整线6台）', '6800000.00', [
      { category: 'material', label: '[预算] 核心压延辊系/伺服/PLC控制目标', amount: '2950000.00', source_ref: 'BUD-MAT-2026' },
      { category: 'labor', label: '[预算] 研发与交付工时预算池', amount: '650000.00', source_ref: 'BUD-LAB-2026' },
      { category: 'manufacturing', label: '[预算] 制造工单与FAT装配预算', amount: '740000.00', source_ref: 'BUD-MFG-2026' },
      { category: 'travel', label: '[预算] 差旅与现场驻场预算', amount: '150000.00', source_ref: 'BUD-TRV-2026' },
      { category: 'other', label: '[预算] 外协检测与其他杂费', amount: '130000.00', source_ref: 'BUD-OTH-2026' }
    ], true);

    await ensureCostVersion('actual', '2026-12', '2026年12月执行期动态核算', '6800000.00', [
      { category: 'material', label: '[ERP采购] 主机#1-#3 精密压延主辊/伺服/倍福PLC入库', amount: '1620000.00', source_ref: 'ERP-PO-2026-0801' },
      { category: 'labor', label: '[工时核算] 机械与电气研发及交付人工成本', amount: '265000.00', source_ref: 'HR-TIME-2026-12' },
      { category: 'manufacturing', label: '[ERP工单] 主机#1 机架焊接与厂内装配制造费', amount: '280000.00', source_ref: 'ERP-WO-2026-0301' }
    ], false);
  } catch (e) { log(`cost versions init note: ${e.message}`); }

  try {
    const fin = await get(`/api/pms/projects/${line1.project_id}/finance`, adminToken);
    let cm = (fin.commitments || []).find(c => c.code === 'PO-SS-2026-01');
    if (!cm) {
      const cr = await post(`/api/pms/projects/${line1.project_id}/commitments`, {
        version: await getVer(line1.project_id, adminToken),
        code: 'PO-SS-2026-01', period: '2026-12', kind: 'purchase',
        supplier: '德国精密辊系与倍福华南代理',
        currency: 'CNY', gross: '1280000.00', base_currency: 'CNY', exchange_rate: '1',
        description: '长周期压延主辊与PLC模块框架采购承诺（含50%首付款）',
        reviewer_id: directorId
      }, adminToken);
      cm = cr.result || cr;
      await post(`/api/pms/projects/${line1.project_id}/commitments/${cm.id}/submit`, {
        version: await getVer(line1.project_id, adminToken),
        baseline: 'budget', reason: '按目标预算评估长周期采购占用率'
      }, adminToken);
      await post(`/api/pms/projects/${line1.project_id}/commitments/${cm.id}/review`, {
        version: await getVer(line1.project_id, directorToken),
        decision: 'approved', reason: '预算占用可控，批准长周期采购承诺'
      }, directorToken);
      await post(`/api/pms/projects/${line1.project_id}/commitments/${cm.id}/release`, {
        version: await getVer(line1.project_id, adminToken),
        amount: '640000.00'
      }, adminToken);
      log('created and partially released commitment PO-SS-2026-01');
    }
  } catch (e) { log(`commitment init note: ${e.message}`); }

  try {
    await post(`/api/pms/projects/${line1.project_id}/transition-import/oa-expenses`, {
      version: await getVer(line1.project_id, adminToken),
      period: '2026-12',
      batch_no: 'INIT-SS-HLY-20261226',
      reason: '尚水示范初始汇联易差旅费用归集',
      rows: [
        { voucher_no: 'HLY-SS-202612-001', source_system: '汇联易', category: 'travel', label: '宁德基地前期技术交流差旅', amount: '4280.00', employee_name: '张工', expense_date: '2026-12-10' },
        { voucher_no: 'HLY-SS-202612-002', source_system: '汇联易', category: 'travel', label: '压延主辊供应商驻厂检验差旅', amount: '3150.00', employee_name: '林工', expense_date: '2026-12-16' }
      ]
    }, adminToken);
    log('imported initial OA/HLY expense batch');
  } catch (e) { log(`expense init note: ${e.message}`); }

  log('DONE!');
  log(`Program: ${pgm.project_no} (${pgm.project_id})`);
  log(`Order 1: ${line1.project_no} (${line1.project_id}) — 60% design rollup + redline conflict + ERP kitting + 3 ERP WOs`);
  log(`Order 2: ${line2.project_no} (${line2.project_id})`);
  log(`Demo users (password ${DEMO_PWD}): director_zhou, pm_zhang, design_pm_lin, mfg_pm_wu, eng_zhao`);
}

main().catch(err => { console.error(err); process.exit(1); });
