#!/usr/bin/env node
// HC-PMS 62页蓝图对标全场景演示数据种子脚本 (通用工业装备命名, 不含敏感客户隐私)
// 用法: node scripts/seed-ppt-benchmark.mjs [--base http://localhost:3035]
// 幂等: 支持从干净库或已有草稿库运行, 自动将未审批记录推进至目标状态.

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
const recOf = r => (r && r.result ? r.result : r);
const idOf = r => {
  const x = recOf(r);
  return x?.id || x?.version_id || x?.config_id || null;
};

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
    const err = new Error(`${method} ${path} -> ${json.code}: ${json.msg}`);
    err.status = json.code;
    throw err;
  }
  return json.data;
}

const T = {};
const U = {};
const get = (path, token = T.admin) => api('GET', path, undefined, token);
const post = (path, body, token = T.admin) => api('POST', path, body, token);
async function login(username, password = DEMO_PWD) {
  return (await api('POST', '/api/auth/login', { username, password })).token;
}
async function cmd(pid, suffix, body, token = T.pm) {
  const p = await get(`/api/pms/projects/${pid}`, token);
  return post(`/api/pms/projects/${pid}${suffix}`, { ...body, version: p.version }, token);
}
async function safeStep(label, fn) {
  try {
    return await fn();
  } catch (e) {
    log(`  [skip/warn] ${label}: ${e.message}`);
    return null;
  }
}

async function main() {
  T.admin = await login('admin', 'admin123');
  T.pm = await login('pm_zhang');
  T.qa = await login('qa_li');
  T.fin = await login('fin_chen');
  T.eng = await login('eng_wang');

  const users = await get('/api/system/user?pageSize=200');
  const rows = users.rows || users;
  for (const name of ['admin', 'pm_zhang', 'qa_li', 'fin_chen', 'eng_wang', 'presales_wu', 'boss_zhao']) {
    const u = rows.find(x => (x.user_name || x.userName) === name);
    if (u) U[name] = u.user_id || u.userId;
  }

  const projList = await get('/api/pms/projects?pageSize=100');
  const ep = (projList.rows || projList).find(p => p.project_no === 'HC-2026-EP08');
  if (!ep) throw new Error('未找到 HC-2026-EP08 项目');
  const pid = ep.project_id;
  log(`[project] HC-2026-EP08 id=${pid} status=${ep.status}`);

  // 1. 完整 3 级 PBS 网络树 (main -> 2 sub -> 3 machine) — /nodes 接口不接受 version 字段
  let nodes = (await get(`/api/pms/projects/${pid}/nodes`)).rows || [];
  const u1 = nodes.find(n => n.node_code === 'HC-2026-EP08-U1');
  const u2 = nodes.find(n => n.node_code === 'HC-2026-EP08-U2');
  const ensureNode = async (parent_id, node_type, node_code, name) => {
    let found = nodes.find(n => n.node_code === node_code);
    if (!found) {
      await safeStep(`node ${node_code}`, () =>
        post(`/api/pms/projects/${pid}/nodes`, { parent_id, node_type, node_code, name }, T.pm));
      nodes = (await get(`/api/pms/projects/${pid}/nodes`)).rows || [];
      found = nodes.find(n => n.node_code === node_code);
      if (found) log(`[node] + ${node_code} (${name})`);
    }
    return found;
  };
  const m1 = nodes.find(n => n.node_code === 'HC-2026-EP08-M1');
  const m2 = await ensureNode(u1.node_id, 'machine', 'HC-2026-EP08-M2', '真空脱泡主机#2');
  const m3 = await ensureNode(u2.node_id, 'machine', 'HC-2026-EP08-M3', '自动上料及过滤机组#3');

  const plan = await get(`/api/pms/projects/${pid}/planning`);
  const gov = await get(`/api/pms/projects/${pid}/governance`);
  const del = await get(`/api/pms/projects/${pid}/delivery`);
  const tasks = plan.tasks || [];
  const m1Task = tasks.find(t => t.wbs_code === 'HC-2026-EP08-M1-S3') || tasks.find(t => t.node_id === m1?.node_id) || tasks[0];
  const reqIds = (gov.requirements || []).slice(0, 1).map(r => r.id);
  const evOne = (gov.documents || []).slice(0, 1).map(d => d.id);

  // 2. A06 订单行接收与物料匹配 (1 已确认 + 1 待匹配)
  const ensureOm = async (order_no, body, confirmIt) => {
    let cur = (del.order_matches || []).find(r => r.order_no === order_no);
    if (!cur) {
      cur = recOf(await safeStep(`A06 ${order_no}`, () => cmd(pid, '/delivery/order-matches', { order_no, owner_id: U.pm_zhang, ...body })));
    }
    if (confirmIt && cur?.id && cur.status !== 'approved') {
      await safeStep(`A06 confirm ${order_no}`, () => cmd(pid, `/delivery/order-matches/${cur.id}/confirm`, {
        note: '已完成全部订单行物料编码核对与来源登记',
        matches: (cur.items || body.items).map((it, idx) => ({
          line_no: it.line_no, matched_code: it.material_code, match_status: 'matched', erp_ref: `ERP-MAP-10${idx + 1}`,
        })),
      }));
      log(`[A06] confirmed ${order_no}`);
    }
  };
  await ensureOm('SO-2026-8801', {
    customer_po: 'PO-CUST-9012', product_line: '制浆整线BU', source: 'sap',
    items: [
      { line_no: '10', material_code: 'MAT-MIX-01', material_name: '双行星搅拌主机', quantity: 1, unit: '台' },
      { line_no: '20', material_code: 'MAT-PLC-02', material_name: '防爆PLC主控柜', quantity: 1, unit: '套' },
    ],
  }, true);
  await ensureOm('SO-2026-8802', {
    customer_po: 'PO-CUST-9018', product_line: '附件单元BU', source: 'crm',
    items: [
      { line_no: '10', material_code: 'MAT-VAC-03', material_name: '真空脱泡机组', quantity: 1, unit: '台' },
      { line_no: '20', material_code: 'MAT-SNS-09', material_name: '在线粘度传感器', quantity: 2, unit: '只' },
    ],
  }, false);

  // 3. D07 六类采购分类追踪 (含已到齐/部分到货/已延期)
  const procSpecs = [
    { code: 'PR-LL-01', title: '防爆行星主减速机', category: 'long_lead', supplier: '华东重工传动', po_no: 'PO-LL-202601', promised_date: shift(-5), node_id: m1?.node_id, items: [{ code: 'GEAR-01', name: '行星减速机', quantity: 2, unit: '台' }], mode: 'none' },
    { code: 'PR-KP-02', title: '伺服主驱动电机套件', category: 'key_part', supplier: '德瑞电气股份', po_no: 'PO-KP-202602', promised_date: shift(12), node_id: m2?.node_id || m1?.node_id, items: [{ code: 'MTR-02', name: '防爆伺服电机', quantity: 2, unit: '台' }], mode: 'full' },
    { code: 'PR-OS-03', title: '不锈钢搅拌釜外协精加工', category: 'outsourced', supplier: '苏南精密容器', po_no: 'PO-OS-202603', promised_date: shift(18), node_id: u1?.node_id, items: [{ code: 'TANK-03', name: '316L搅拌釜体', quantity: 1, unit: '件' }], mode: 'none' },
    { code: 'PR-IH-04', title: '自制机架焊装与表面处理', category: 'in_house', supplier: '制造一车间', po_no: 'WO-IH-202604', promised_date: shift(8), node_id: u1?.node_id, items: [{ code: 'FRM-04', name: '主支撑机架', quantity: 1, unit: '套' }], mode: 'full' },
    { code: 'PR-RM-05', title: '316L不锈钢板材预投', category: 'raw_material', supplier: '青山特钢贸易', po_no: 'PO-RM-202605', promised_date: shift(6), node_id: u2?.node_id, items: [{ code: 'SS-05', name: '316L厚板', quantity: 10, unit: '张' }], mode: 'partial' },
    { code: 'PR-ST-06', title: '气动阀门与紧固件包', category: 'standard', supplier: '海通工业标准件', po_no: 'PO-ST-202606', promised_date: shift(20), node_id: m3?.node_id || u2?.node_id, items: [{ code: 'VLV-06', name: '卫生级球阀', quantity: 12, unit: '只' }], mode: 'none' },
  ];
  for (const spec of procSpecs) {
    let cur = (del.procurements || []).find(r => r.code === spec.code);
    const { mode, ...body } = spec;
    if (!cur) {
      cur = recOf(await safeStep(`D07 ${spec.code}`, () => cmd(pid, '/delivery/procurements', { ...body, owner_id: U.pm_zhang })));
    }
    if (cur?.id && mode === 'full' && cur.status !== 'received') {
      await safeStep(`D07 full ${spec.code}`, () => cmd(pid, `/delivery/procurements/${cur.id}/feedback`, {
        promised_date: spec.promised_date, actual_arrival_date: shift(-1),
        note: '已完成来料检验并全额入库',
        received_items: spec.items.map(it => ({ code: it.code, received_quantity: it.quantity })),
      }));
      log(`[D07] received ${spec.code}`);
    } else if (cur?.id && mode === 'partial' && cur.status === 'open') {
      await safeStep(`D07 partial ${spec.code}`, () => cmd(pid, `/delivery/procurements/${cur.id}/feedback`, {
        promised_date: spec.promised_date,
        note: '首批到货 60%，余量下周补齐',
        received_items: spec.items.map(it => ({ code: it.code, received_quantity: Math.floor(it.quantity * 0.6) })),
      }));
      log(`[D07] partial ${spec.code}`);
    }
  }

  // 4. 原材预投 / 长周期 / 包材申请 + 部分齐套冻结 BOM (产生 2 条真实缺件行!)
  const ensureMatApproved = async (code, title, request_type, items, extra = {}) => {
    let cur = (del.material_requests || []).find(r => r.code === code);
    if (!cur) {
      cur = recOf(await safeStep(`mat ${code}`, () => cmd(pid, '/delivery/material-requests', {
        code, title, request_type, owner_id: U.pm_zhang, needed_on: shift(15),
        task_id: m1Task.task_id, requirement_ids: reqIds, items, ...extra,
      })));
    }
    if (cur?.id && cur.status === 'draft') {
      await safeStep(`mat submit ${code}`, () => cmd(pid, `/delivery/material-requests/${cur.id}/submit`, {
        reviewer_id: U.qa_li, evidence_ids: evOne,
      }));
      cur = { ...cur, status: 'in_review' };
    }
    if (cur?.id && cur.status === 'in_review') {
      await safeStep(`mat approve ${code}`, () => cmd(pid, `/delivery/material-requests/${cur.id}/decision`, {
        decision: 'approved', reason: '物料规格与交期满足项目要求，批准备料',
      }, T.qa));
      log(`[mat] approved ${code} (${request_type})`);
    }
    return cur;
  };
  await ensureMatApproved('MR-RM-01', '核心釜体316L原材料预投', 'raw_material', [{ code: 'RM-316L-8MM', name: '316L不锈钢板', quantity: 8, unit: '张' }]);
  await ensureMatApproved('MR-LL-01', '进口高粘度计量泵长周期备料', 'long_lead', [{ code: 'PMP-IMP-01', name: '精密计量泵', quantity: 2, unit: '台' }]);
  await ensureMatApproved('MR-PK-01', '出口防潮木箱与熏蒸包材申请', 'packaging', [{ code: 'PKG-BOX-01', name: '出口熏蒸木箱', quantity: 4, unit: '个' }],
    { packaging_spec: 'ISPM-15 熏蒸木箱，内置防潮铝箔真空袋，单箱承重 3.5T' });
  const kitMr = await ensureMatApproved('MR-KIT-02', '主机#1 关键电控与密封套件', 'standard', [
    { code: 'ELC-VFD-01', name: '防爆变频器', quantity: 2, unit: '台' },
    { code: 'SEAL-MEC-02', name: '双端面机械密封', quantity: 4, unit: '套' },
    { code: 'CAB-SHD-03', name: '耐高温屏蔽电缆', quantity: 100, unit: '米' },
  ]);

  let kitBom = (del.boms || []).find(b => b.code === 'BOM-EP08-M1-02');
  if (!kitBom && kitMr?.id) {
    kitBom = recOf(await safeStep('bom BOM-EP08-M1-02', () => cmd(pid, '/delivery/boms', {
      code: 'BOM-EP08-M1-02', title: '主机#1 电控与密封冻结BOM', material_request_id: kitMr.id,
    })));
  }
  if (kitBom?.id && kitBom.status === 'draft') {
    await safeStep('bom freeze', () => cmd(pid, `/delivery/boms/${kitBom.id}/freeze`, { reviewer_id: U.qa_li, evidence_ids: evOne }));
    kitBom = { ...kitBom, status: 'in_review' };
  }
  if (kitBom?.id && kitBom.status === 'in_review') {
    await safeStep('bom approve', () => cmd(pid, `/delivery/boms/${kitBom.id}/decision`, { decision: 'approved', reason: '冻结版本与图纸一致' }, T.qa));
    kitBom = { ...kitBom, status: 'frozen' };
  }
  if (kitBom?.id && kitBom.status === 'frozen') {
    await safeStep('bom partial kit', () => cmd(pid, `/delivery/boms/${kitBom.id}/kit`, {
      evidence_ids: evOne,
      items: [
        { code: 'ELC-VFD-01', available_quantity: 1 },
        { code: 'SEAL-MEC-02', available_quantity: 2 },
        { code: 'CAB-SHD-03', available_quantity: 100 },
      ],
    }));
    log('[bom] partial kitted BOM-EP08-M1-02 (2 real shortage rows)');
  }

  // 5. D04/D05 双路径直发申请 (层流罩 + 非层流罩; purchase_orders 为 map)
  const ensureDs = async (code, body, approveIt) => {
    let cur = (del.direct_ships || []).find(r => r.code === code);
    if (!cur) {
      cur = recOf(await safeStep(`DS ${code}`, () => cmd(pid, '/delivery/direct-ships', {
        code, task_id: m1Task.task_id, requirement_ids: reqIds, owner_id: U.pm_zhang, ...body,
      })));
    }
    if (approveIt && cur?.id && cur.status === 'draft') {
      await safeStep(`DS submit ${code}`, () => cmd(pid, `/delivery/direct-ships/${cur.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: evOne }));
      cur = { ...cur, status: 'in_review' };
    }
    if (approveIt && cur?.id && cur.status === 'in_review') {
      await safeStep(`DS approve ${code}`, () => cmd(pid, `/delivery/direct-ships/${cur.id}/decision`, { decision: 'approved', reason: '符合现场直发条件' }, T.qa));
      log(`[DS] approved ${code}`);
    }
  };
  await ensureDs('DS-LAM-01', {
    title: '洁净层流罩直发客户现场', direct_ship_type: 'laminar',
    assembly_requirement: '现场洁净区吊装就位后直接安装', ship_address: '客户二期动力车间北门',
    items: [{ code: 'LAM-01', name: 'A级百级层流罩', quantity: 1, unit: '套' }],
  }, true);
  await ensureDs('DS-NL-02', {
    title: '外购冷水机组直发', direct_ship_type: 'non_laminar',
    assembly_requirement: '按施工图预埋冷却水接口后就位', ship_address: '客户二期制冷机房',
    items: [{ code: 'CHL-02', name: '工业冷水机组', quantity: 1, unit: '台' }],
    purchase_orders: { 'CHL-02': 'PO-CHL-202609' },
  }, false);

  // 6. 工勘记录
  let sv = (del.surveys || []).find(r => r.code === 'SRV-01');
  if (!sv) {
    sv = recOf(await safeStep('SRV-01', () => cmd(pid, '/delivery/surveys', {
      code: 'SRV-01', title: '一期厂房动力与土建工勘', visit_no: 1,
      owner_id: U.eng_wang, planned_date: shift(-10), deliverable: '工勘布局确认单与吊装路线图', task_id: m1Task.task_id,
    })));
  }
  if (sv?.id && sv.status === 'open') {
    await safeStep('SRV-01 submit', () => cmd(pid, `/delivery/surveys/${sv.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: evOne, actual_date: shift(-8), summary: '厂房层高与承重满足整线吊装要求' }));
    sv = { ...sv, status: 'in_review' };
  }
  if (sv?.id && sv.status === 'in_review') {
    await safeStep('SRV-01 approve', () => cmd(pid, `/delivery/surveys/${sv.id}/decision`, { decision: 'approved', reason: '工勘结论完备' }, T.qa));
    log('[survey] approved SRV-01');
  }

  // 7. DQ 文件确认 (check_method 使用英文枚举 documentation-review)
  let dq = (gov.dqs || []).find(d => d.code === 'DQ-01');
  if (!dq) {
    dq = recOf(await safeStep('DQ-01', () => cmd(pid, '/governance/dqs', {
      code: 'DQ-01', title: '整线设计确认 (DQ) 文件评审', owner_id: U.pm_zhang, task_id: m1Task.task_id,
      deliverable_ids: evOne, check_method: 'documentation-review', responsible_role: '质量评审',
      checklist: [{ code: 'DQ-C1', title: '工艺参数与URS一致', required: true }, { code: 'DQ-C2', title: '电气安全联锁满足规范', required: true }],
    })));
  }
  if (dq?.id && dq.status === 'draft') {
    await safeStep('DQ-01 checks', () => cmd(pid, `/governance/dqs/${dq.id}/checks`, {
      results: [{ code: 'DQ-C1', passed: true, note: '核对通过' }, { code: 'DQ-C2', passed: true, note: '联锁图确认' }],
      deliverable_ids: evOne,
    }));
    dq = { ...dq, status: 'ready' };
  }
  if (dq?.id && dq.status === 'ready') {
    await safeStep('DQ-01 submit', () => cmd(pid, `/governance/dqs/${dq.id}/submit`, { reviewer_id: U.qa_li }));
    dq = { ...dq, status: 'in_review' };
  }
  if (dq?.id && dq.status === 'in_review') {
    await safeStep('DQ-01 approve', () => cmd(pid, `/governance/dqs/${dq.id}/decision`, { decision: 'approved', reason: 'DQ 文件齐全通过' }, T.qa));
    log('[DQ] approved DQ-01');
  }

  // 8. E06 国际项目出口申请 & B18 交期变更解冻 推进至已批准
  let exp = (del.export_requests || []).find(r => r.code === 'EXP-2026-01');
  if (exp?.id && exp.status === 'draft') {
    await safeStep('EXP submit', () => cmd(pid, `/delivery/export-requests/${exp.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: evOne }));
    exp = { ...exp, status: 'in_review' };
  }
  if (exp?.id && exp.status === 'in_review') {
    await safeStep('EXP approve', () => cmd(pid, `/delivery/export-requests/${exp.id}/decision`, { decision: 'approved', reason: '出口装箱单证齐全，批准放行' }, T.qa));
    log('[E06] approved EXP-2026-01');
  }
  let uf = (del.unfreezes || []).find(r => r.code === 'UF-2026-01');
  if (uf?.id && uf.status === 'draft') {
    await safeStep('UF submit', () => cmd(pid, `/delivery/unfreezes/${uf.id}/submit`, { reviewer_id: U.qa_li, evidence_ids: evOne }));
    uf = { ...uf, status: 'in_review' };
  }
  if (uf?.id && uf.status === 'in_review') {
    await safeStep('UF approve', () => cmd(pid, `/delivery/unfreezes/${uf.id}/decision`, { decision: 'approved', reason: '变更依据齐全，同意更新计划完工日期' }, T.qa));
    log('[B18] approved UF-2026-01');
  }

  // 9. 税率表 (TAX-CNY) — publish 只接受 [:reason]
  const taxList = await safeStep('list tax-rate', () => get('/api/pms/config/tax-rate', T.fin));
  const taxRows = taxList?.rows || taxList || [];
  let cnyTax = taxRows.find(r => r.base_currency === 'CNY' && r.status !== 'retired');
  if (!cnyTax) {
    cnyTax = recOf(await safeStep('create TAX-CNY', () => post('/api/pms/config/tax-rate', {
      base_currency: 'CNY', vat_rate: '0.13', net_rate: '0.05', reason: '62页蓝图对标演示税率口径',
    }, T.fin)));
  }
  if (cnyTax && cnyTax.status === 'draft') {
    const cid = idOf(cnyTax);
    await safeStep('publish TAX-CNY', () => post(`/api/pms/config/tax-rate/${cid}/publish`, {
      reason: '发布默认税率口径',
    }, T.fin));
    log('[tax-rate] published TAX-CNY (13% VAT / 5% Net)');
  }

  // 10. 决算版本 V1 (由 admin 创建提交, 项目成员 fin_chen 独立审批)
  const fin = await get(`/api/pms/projects/${pid}/finance`, T.fin);
  let stl = (fin.cost_versions || []).find(v => v.kind === 'settlement');
  if (!stl) {
    const sv1 = recOf(await safeStep('settlement create', () => cmd(pid, '/cost-versions', {
      kind: 'settlement', period: '2026-12', currency: 'CNY',
      name: '项目决算 V1（全流程汇总）', revenue: '420000.00', reviewer_id: U.fin_chen,
    }, T.admin)));
    const vid = sv1?.version_id || sv1?.id;
    if (vid) {
      const entries = [
        { category: 'material', label: '核心主机与关键件决算', amount: '198000.00', source_ref: 'STL-MAT-01' },
        { category: 'labor', label: '研发与装配调试人工决算', amount: '68000.00', source_ref: 'STL-LAB-02' },
        { category: 'manufacturing', label: '机加工与外协制造决算', amount: '36000.00', source_ref: 'STL-MFG-03' },
        { category: 'travel', label: '现场工勘与调试差旅决算', amount: '9500.00', source_ref: 'STL-TRV-04' },
        { category: 'change_loss', label: '客户规格微调变更损失', amount: '6500.00', source_ref: 'STL-CHG-05' },
      ];
      for (const e of entries) {
        await safeStep(`settlement entry ${e.category}`, () => cmd(pid, `/cost-versions/${vid}/entries`, e, T.admin));
      }
      await safeStep('settlement submit', () => cmd(pid, `/cost-versions/${vid}/submit`, {}, T.admin));
      stl = { version_id: vid, status: 'submitted' };
    }
  }
  if (stl && stl.status === 'submitted') {
    const vid = stl.version_id || stl.id;
    await safeStep('settlement approve', () => cmd(pid, `/cost-versions/${vid}/review`, {
      decision: 'approved', reason: '决算口径与核算、变更台账核对一致',
    }, T.fin));
    log('[finance] approved settlement V1');
  }

  // 11. 汇总验证
  const delAfter = await get(`/api/pms/projects/${pid}/delivery`);
  const govAfter = await get(`/api/pms/projects/${pid}/governance`);
  const finAfter = await get(`/api/pms/projects/${pid}/finance`, T.fin);
  const nodesAfter = (await get(`/api/pms/projects/${pid}/nodes`)).rows || [];
  log('=== 演示数据准备完成 (HC-2026-EP08) ===');
  log(`PBS 节点: ${nodesAfter.length} (main=${nodesAfter.filter(n=>n.node_type==='main').length}, sub=${nodesAfter.filter(n=>n.node_type==='sub').length}, machine=${nodesAfter.filter(n=>n.node_type==='machine').length})`);
  log(`A06 订单匹配: ${(delAfter.order_matches||[]).length} (approved=${(delAfter.order_matches||[]).filter(r=>r.status==='approved').length})`);
  log(`D07 采购追踪: ${(delAfter.procurements||[]).length} (received=${delAfter.procurement_summary?.received||0}, delayed=${delAfter.procurement_summary?.delayed||0})`);
  log(`BOM 齐套率: ${delAfter.kitting_rollup?.kit_percent}% | 缺件行: ${(delAfter.kitting_rollup?.shortages||[]).length}`);
  log(`直发申请: ${(delAfter.direct_ships||[]).length} | 工勘: ${(delAfter.surveys||[]).length} | E06 出口: ${(delAfter.export_requests||[]).length} (${(delAfter.export_requests||[]).map(r=>r.status).join(',')}) | B18 解冻: ${(delAfter.unfreezes||[]).length} (${(delAfter.unfreezes||[]).map(r=>r.status).join(',')})`);
  log(`DQ 确认: ${(govAfter.dqs||[]).length} | 关口实例: ${(govAfter.gates||[]).length} | 四算版本: ${(finAfter.cost_versions||[]).length} (taxable=${finAfter.cost_margin?.taxable})`);
}

main().catch(err => {
  console.error(err);
  process.exit(1);
});
