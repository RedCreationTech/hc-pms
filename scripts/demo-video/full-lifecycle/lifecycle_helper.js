/**
 * HC-PMS 全生命周期六角色视频后台编排助手 (100% 调用真实业务 API 与角色令牌).
 * 在镜头切换之间推进门控所需的真实证据/单据/审批, 保证每一次页面展示都是真实库内状态.
 */
const BASE = process.env.BASE_URL || 'http://106.12.6.24:34269';
const DEMO_PWD = 'Pms!2026';

const PROJECT_NO = 'HC-2026-LF01';
const PROJECT_NAME = '尚水智能干法电极高速成膜整线交付项目';
const CONTRACT_NO = 'HT-2026-LF01';
const CUSTOMER = '尚水智能装备（客户示范基地）';
const TEMPLATE_ID = '05b628fe-c222-4cda-b4ec-6566be378e82'; // TPL-SHANGSHUI-LINE

const pad = (n) => String(n).padStart(2, '0');
const fmt = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const shift = (n) => { const d = new Date(); d.setDate(d.getDate() + n); return fmt(d); };
const daysAgo = (n) => shift(-n);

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

class LifecycleHelper {
  constructor() {
    this.T = {};
    this.U = {};
    this.D = {};
    this.pid = null;
  }

  get(path, token = this.T.admin) { return api('GET', path, undefined, token); }
  post(path, body, token = this.T.admin) { return api('POST', path, body, token); }

  async cmd(pid, suffix, body, token = this.T.pm_zhang) {
    const p = await this.get(`/api/pms/projects/${pid}`, token);
    return this.post(`/api/pms/projects/${pid}${suffix}`, { ...body, version: p.version }, token);
  }

  async init() {
    this.T.admin = (await api('POST', '/api/auth/login', { username: 'admin', password: process.env.ADMIN_PWD || 'admin123' })).token;
    const users = ['presales_wu', 'pm_zhang', 'eng_wang', 'qa_li', 'fin_chen', 'boss_zhao'];
    for (const u of users) {
      this.T[u] = (await api('POST', '/api/auth/login', { username: u, password: DEMO_PWD })).token;
    }
    const opts = await this.get('/api/pms/options', this.T.admin);
    for (const u of opts.users || []) this.U[u.user_name] = u.user_id;
    const depts = await this.get('/api/system/dept', this.T.admin);
    for (const d of depts || []) this.D[d.dept_name] = d.dept_id;
  }

  async findOrCreateProject() {
    const list = await this.get('/api/pms/projects?page=1&size=100', this.T.admin);
    let row = (list.rows || []).find((r) => r.project_no === PROJECT_NO);
    if (!row) {
      row = await this.post('/api/pms/projects', {
        project_no: PROJECT_NO,
        name: PROJECT_NAME,
        customer: CUSTOMER,
        contract_no: CONTRACT_NO,
        sales_order_no: 'SO-2026-LF01',
        delivery_terms: '现场安装调试并完成 FAT/SAT 联合验收',
        customer_delivery_date: shift(95),
        procurement_cycle_days: 45,
        project_type: 'line',
        dept_id: this.D['项目管理部'] || 1,
        manager_id: this.U.pm_zhang,
        start_date: daysAgo(15),
        end_date: shift(85),
      }, this.T.pm_zhang);
    }
    this.pid = row.project_id;
    return row;
  }

  async ensureMembers() {
    const members = await this.get(`/api/pms/projects/${this.pid}/members`, this.T.admin);
    const have = new Set((members.rows || []).map((m) => m.user_id));
    for (const [uname, role] of [
      ['presales_wu', 'editor'],
      ['eng_wang', 'editor'],
      ['fin_chen', 'editor'],
      ['qa_li', 'viewer'],
      ['boss_zhao', 'viewer'],
    ]) {
      const uid = this.U[uname];
      if (uid && !have.has(uid)) {
        await this.post(`/api/pms/projects/${this.pid}/members`, { user_id: uid, role }, this.T.pm_zhang);
      }
    }
  }

  async ensureTemplateApplied() {
    const p = await this.get(`/api/pms/projects/${this.pid}`, this.T.pm_zhang);
    if (!p.template) {
      await this.cmd(this.pid, '/governance/template-instances', {
        template_id: TEMPLATE_ID,
        reason: '套用尚水智能新能源装备整线 5 级标准计划模板初始化项目结构与关口',
      }, this.T.pm_zhang);
    }
  }

  async transitionTo(target, reason, token = this.T.pm_zhang) {
    const rank = { draft: 0, initiated: 1, planning: 2, execution: 3, closing: 4, closed: 5 };
    const p = await this.get(`/api/pms/projects/${this.pid}`, token);
    if (rank[p.status] >= rank[target]) return p;
    await this.cmd(this.pid, '/transition', { status: target, reason }, token);
    return this.get(`/api/pms/projects/${this.pid}`, token);
  }

  async ensureDoc(code, title, filename, content, stage, category, classification, token = this.T.pm_zhang) {
    const g = await this.get(`/api/pms/projects/${this.pid}/governance`, token);
    let doc = (g.documents || []).find((d) => d.code === code);
    if (!doc) {
      const res = await this.cmd(this.pid, '/governance/documents', {
        code, title, filename, content, stage, category, classification,
      }, token);
      doc = res.result;
    }
    return doc;
  }

  async approveDoc(doc, tokenSubmit = this.T.pm_zhang) {
    let g = await this.get(`/api/pms/projects/${this.pid}/governance`, tokenSubmit);
    let cur = (g.documents || []).find((d) => d.id === doc.id);
    if (!cur || cur.status === 'approved') return cur;
    if (['registered', 'draft', 'rejected'].includes(cur.status)) {
      await this.cmd(this.pid, `/governance/documents/${cur.id}/submit`, { reviewer_id: this.U.qa_li }, tokenSubmit);
    }
    g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.qa_li);
    cur = (g.documents || []).find((d) => d.id === doc.id);
    if (cur && cur.status === 'in_review') {
      await this.cmd(this.pid, `/governance/documents/${cur.id}/decision`, {
        decision: 'approved', reason: '受控文档版本核验无误，准予正式发布',
      }, this.T.qa_li);
    }
    return cur;
  }

  /** Step 1→2: 创建草稿项目 + 维护 6 人团队 + 应用模板 + 推进至立项 */
  async prepareStageDraftAndInitiate() {
    await this.findOrCreateProject();
    await this.ensureMembers();
    await this.ensureTemplateApplied();
    return this.get(`/api/pms/projects/${this.pid}`, this.T.pm_zhang);
  }

  /** Step 2: 售前 4 项必交资料受控文档 + 交接单 */
  async preparePresalesHandover() {
    await this.transitionTo('initiated', '项目团队与模板已就绪，确认立项');
    const docs = [];
    for (const [code, title, fname, text] of [
      ['LF-PS-01', '技术协议签字版', 'lf01-tech-agreement.txt', '干法电极高速成膜整线技术协议双方签字确认版，幅宽 650mm，速度 80m/min。'],
      ['LF-PS-02', '商务合同扫描件', 'lf01-contract.txt', '合同编号 HT-2026-LF01，合同总额 680 万元人民币，质保期 12 个月。'],
      ['LF-PS-03', '客户厂房布局图', 'lf01-layout.txt', '客户一期新能源洁净车间 A 区安装尺寸、电力与压缩空气接口图。'],
      ['LF-PS-04', '工艺参数确认表', 'lf01-process.txt', '正负极干粉粒径、压延辊温控精度 ±1.5℃ 与张力控制确认表。'],
    ]) {
      docs.push(await this.ensureDoc(code, title, fname, text, '立项与交接', '售前交接资料', 'internal', this.T.presales_wu));
    }
    const ps = await this.get(`/api/pms/projects/${this.pid}/presales`, this.T.presales_wu);
    if (!(ps.rows || []).length) {
      await this.cmd(this.pid, '/presales', {
        title: '干法电极整线售前资料交接单',
        source: 'crm',
        reference_no: CONTRACT_NO,
        owner_id: this.U.presales_wu,
        items: [
          { name: '技术协议签字版', document_ids: [docs[0].id] },
          { name: '商务合同扫描件', document_ids: [docs[1].id] },
          { name: '客户厂房布局图', document_ids: [docs[2].id] },
          { name: '工艺参数确认表', document_ids: [docs[3].id] },
        ],
      }, this.T.presales_wu);
    }
    return docs;
  }

  /** Step 3: 推进至 planning + 派生 5 级 WBS + URS + 证据追踪 + 提审章程/基线/G1/DQ */
  async preparePlanningSubmitted() {
    await this.transitionTo('planning', '售前交接完成，正式进入计划阶段');
    // 章程提审
    let g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang);
    let charter = (g.charters || [])[0];
    if (!charter) {
      charter = (await this.cmd(this.pid, '/governance/charters', {
        title: '干法电极高速成膜整线项目章程',
        objective: '按合同按质完成整线设计、装配、厂内联调与客户现场 SAT 验收',
        scope: '包含干法混料、成膜压延主机、在线测厚与整线 PLC 控制系统',
        success_criteria: 'FAT 与 SAT 一次通过，决算毛利率不低于预算口径',
        sponsor_id: this.U.boss_zhao,
      }, this.T.pm_zhang)).result;
    }
    if (['draft', 'rejected'].includes(charter.status)) {
      await this.cmd(this.pid, `/governance/charters/${charter.id}/submit`, { reviewer_id: this.U.qa_li }, this.T.pm_zhang);
    }

    // 计划派生与负责人分配
    let pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.pm_zhang);
    const leaves0 = (pl.tasks || []).filter((t) => t.task_type !== 'summary');
    if (!leaves0.length) {
      await this.cmd(this.pid, '/planning/derive', { reason: '按模板阶段层级派生主/子/单机五级计划' }, this.T.pm_zhang).catch(() => {});
      pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.pm_zhang);
    }
    const nodes = pl.nodes || [];
    const mainNode = nodes.find((n) => n.node_type === 'main') || nodes[0];
    // 确保每个叶子任务有合理工期和负责人，避免排程告警
    const allTasks = pl.tasks || [];
    if (!allTasks.some((t) => t.task_type !== 'summary')) {
      const s1 = (await this.cmd(this.pid, '/tasks', {
        wbs_code: 'LF-1', name: '方案设计与工艺冻结', task_type: 'summary', node_id: mainNode?.node_id,
      }, this.T.pm_zhang)).result;
      await this.cmd(this.pid, '/tasks', {
        wbs_code: 'LF-1.1', name: '机械与成膜模头详设', task_type: 'task', parent_id: s1.task_id,
        owner_id: this.U.eng_wang, start_date: daysAgo(12), duration_days: 10, node_id: mainNode?.node_id,
      }, this.T.pm_zhang);
      await this.cmd(this.pid, '/tasks', {
        wbs_code: 'LF-1.2', name: '电气安全联锁与PLC控制设计', task_type: 'task', parent_id: s1.task_id,
        owner_id: this.U.eng_wang, start_date: daysAgo(8), duration_days: 8, node_id: mainNode?.node_id,
      }, this.T.pm_zhang);
      await this.cmd(this.pid, '/tasks', {
        wbs_code: 'LF-M1', name: 'DQ 设计冻结里程碑', task_type: 'milestone', parent_id: s1.task_id,
        owner_id: this.U.qa_li, start_date: shift(2), duration_days: 0, node_id: mainNode?.node_id,
      }, this.T.pm_zhang);
      pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.pm_zhang);
    }

    // 多阶段设计/测试受控文档
    const evDesign = await this.ensureDoc('LF-DES-01', '整线总装与成膜模头方案图', 'lf01-design.txt', '成膜模头与压延单元总装设计冻结版说明。', '研发设计', '设计文档', 'internal', this.T.pm_zhang);
    const evTest = await this.ensureDoc('LF-TST-01', 'FAT与SAT联合验收大纲', 'lf01-test-plan.txt', '含膜厚均匀性、连续 8 小时运行与安全联锁验收条款。', '装配测试', '试验方案', 'internal', this.T.pm_zhang);
    await this.approveDoc(evDesign);
    await this.approveDoc(evTest);

    // URS 需求 + 追踪关系
    g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang);
    const reqSpecs = [
      ['URS-01', '性能', '干法电极成膜速度不低于 80 m/min，膜厚公差 ±2μm', 'required', 'test'],
      ['URS-02', '可靠', '整线连续带料稳定运行 8 小时无停机故障', 'required', 'test'],
      ['URS-03', '安全', '急停与粉尘防爆联锁符合国家工业安全规范', 'required', 'inspection'],
    ];
    for (const [code, category, text, priority, method] of reqSpecs) {
      let req = (g.requirements || []).find((r) => r.code === code);
      if (!req) {
        req = (await this.cmd(this.pid, '/governance/requirements', {
          code, category, text, priority, verification_method: method, owner_id: this.U.pm_zhang,
        }, this.T.pm_zhang)).result;
      }
      g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang);
      const traces = g.traces || [];
      if (!traces.some((t) => t.requirement_id === req.id && t.relation === 'satisfies')) {
        await this.cmd(this.pid, '/governance/traces', {
          requirement_id: req.id, target_kind: 'document', target_id: evDesign.id, relation: 'satisfies',
        }, this.T.pm_zhang).catch(() => {});
      }
      if (!traces.some((t) => t.requirement_id === req.id && t.relation === 'verifies')) {
        await this.cmd(this.pid, '/governance/traces', {
          requirement_id: req.id, target_kind: 'document', target_id: evTest.id, relation: 'verifies',
        }, this.T.pm_zhang).catch(() => {});
      }
    }

    // 计划基线提审 (若未批准)
    pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.pm_zhang);
    if (!(pl.baselines || []).some((b) => b.status === 'approved')) {
      if (!(pl.baselines || []).some((b) => b.status === 'submitted')) {
        await this.cmd(this.pid, '/planning/submit', { comment: '五级 WBS 计划基线编制完成，提请独立审核批准' }, this.T.pm_zhang);
      }
    }

    // G1 关口提审 (待李总监批准)
    await this.ensureGateSubmitted('requirement-confirm', '需求确认 Gate (G1)', evDesign.id);
    // DQ 确认 (若存在则提审或创建)
    await this.ensureDqApproved(evDesign.id);
    return { evDesign, evTest };
  }

  async ensureGateSubmitted(gateType, title, evId) {
    let g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang);
    const tpl = (g.gate_templates || []).find((x) => x.gate_type === gateType);
    if (!tpl) return null;
    let gate = (g.gates || []).find((x) => x.template_id === tpl.id);
    if (gate && ['approved', 'waived'].includes(gate.status)) return gate;
    if (!gate) {
      gate = (await this.cmd(this.pid, '/governance/gates', {
        template_id: tpl.id, title, reviewer_id: this.U.qa_li,
      }, this.T.pm_zhang)).result;
    }
    if (['draft', 'ready', 'rejected'].includes(gate.status)) {
      const fresh = (await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang)).gates.find((x) => x.id === gate.id);
      const checks = (fresh.checks || []).map((c) => ({ code: c.code, passed: true, evidence_ids: c.required ? [evId] : [] }));
      await this.cmd(this.pid, `/governance/gates/${gate.id}/checks`, { checks }, this.T.pm_zhang);
      await this.cmd(this.pid, `/governance/gates/${gate.id}/submit`, {}, this.T.pm_zhang);
    }
    return gate;
  }

  async ensureGateApproved(gateType, title, evId) {
    const gate = await this.ensureGateSubmitted(gateType, title, evId);
    if (!gate) return null;
    const g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.qa_li);
    const cur = (g.gates || []).find((x) => x.id === gate.id);
    if (cur && cur.status === 'in_review') {
      await this.cmd(this.pid, `/governance/gates/${cur.id}/decision`, {
        decision: 'approved', reason: '独立评审证据齐备，同意关口放行',
      }, this.T.qa_li);
    }
    return cur;
  }

  async ensureDqApproved(evId) {
    let g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang);
    let dq = (g.dqs || [])[0];
    if (!dq) {
      try {
        dq = (await this.cmd(this.pid, '/governance/dqs', {
          code: 'DQ-LF01', title: '整线设计确认（DQ）', owner_id: this.U.pm_zhang,
          reviewer_id: this.U.qa_li, evidence_ids: [evId], summary: '干法成膜整线方案满足 URS 全部必需条款',
        }, this.T.pm_zhang)).result;
      } catch { return null; }
    }
    if (dq && ['draft', 'rejected'].includes(dq.status)) {
      await this.cmd(this.pid, `/governance/dqs/${dq.id}/submit`, { reviewer_id: this.U.qa_li }, this.T.pm_zhang).catch(() => {});
    }
    g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.qa_li);
    dq = (g.dqs || []).find((x) => x.id === dq?.id);
    if (dq && dq.status === 'in_review') {
      await this.cmd(this.pid, `/governance/dqs/${dq.id}/decision`, {
        decision: 'approved', reason: 'DQ 设计确认复核通过',
      }, this.T.qa_li).catch(() => {});
    }
    return dq;
  }

  /** Step 4: QA 批准章程/基线/G1 → 推进至 execution + 构建交付链与四算 */
  async approvePlanningAndEnterExecution() {
    let g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.qa_li);
    const evDoc = (g.documents || []).find((d) => d.status === 'approved') || (g.documents || [])[0];
    // 1. 章程
    const ch = (g.charters || []).find((x) => x.status === 'in_review');
    if (ch) {
      await this.cmd(this.pid, `/governance/charters/${ch.id}/decision`, {
        decision: 'approved', reason: '项目目标与范围清晰，同意立项章程',
      }, this.T.qa_li);
    }
    // 2. 基线
    const pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.qa_li);
    const bl = (pl.baselines || []).find((x) => x.status === 'submitted');
    if (bl) {
      await this.cmd(this.pid, `/planning/baselines/${bl.baseline_id}/review`, {
        decision: 'approved', comment: 'WBS 排程合理，批准作为初始执行基线',
      }, this.T.qa_li);
    }
    // 3. G1
    await this.ensureGateApproved('requirement-confirm', '需求确认 Gate (G1)', evDoc.id);
    // 4. 推进至 execution
    await this.transitionTo('execution', '章程、基线与 G1 关口全部独立批准，进入执行阶段', this.T.pm_zhang);
    await this.prepareExecutionData(evDoc.id);
  }

  async prepareExecutionData(evId) {
    const pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.pm_zhang);
    const firstTask = (pl.tasks || []).find((t) => t.task_type === 'task') || (pl.tasks || []).find((t) => t.task_type !== 'summary');
    const reqIds = ((await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang)).requirements || []).map((r) => r.id);

    // 备料申请 -> BOM 冻结 -> 齐套放行 (G4)
    let del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    let mr = (del.material_requests || []).find((m) => m.code === 'MR-LF01');
    if (!mr) {
      mr = (await this.cmd(this.pid, '/delivery/material-requests', {
        code: 'MR-LF01', title: '干法电极成膜主机长周期关键件备料', request_type: 'long_lead',
        owner_id: this.U.eng_wang, needed_on: shift(15),
        items: [
          { code: 'ROLL-650', name: '高精度压延成膜辊组件', quantity: 2, unit: '套' },
          { code: 'PLC-S1500', name: '主控 PLC 与安全联锁模块', quantity: 1, unit: '套' },
        ],
        task_id: firstTask.task_id, requirement_ids: reqIds,
      }, this.T.pm_zhang)).result;
    }
    if (mr.status === 'draft') {
      await this.cmd(this.pid, `/delivery/material-requests/${mr.id}/submit`, { reviewer_id: this.U.qa_li, evidence_ids: [evId] }, this.T.pm_zhang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.qa_li);
    mr = (del.material_requests || []).find((m) => m.code === 'MR-LF01');
    if (mr && mr.status === 'in_review') {
      await this.cmd(this.pid, `/delivery/material-requests/${mr.id}/decision`, { decision: 'approved', reason: '关键件规格与技术协议一致' }, this.T.qa_li);
    }

    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    let bom = (del.boms || []).find((b) => b.code === 'BOM-LF01');
    if (!bom) {
      bom = (await this.cmd(this.pid, '/delivery/boms', {
        code: 'BOM-LF01', title: '干法电极成膜主机冻结 BOM', material_request_id: mr.id,
      }, this.T.pm_zhang)).result;
    }
    if (['draft', 'rejected'].includes(bom.status)) {
      await this.cmd(this.pid, `/delivery/boms/${bom.id}/freeze`, { reviewer_id: this.U.qa_li, evidence_ids: [evId] }, this.T.pm_zhang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.qa_li);
    bom = (del.boms || []).find((b) => b.code === 'BOM-LF01');
    if (bom && bom.status === 'in_review') {
      await this.cmd(this.pid, `/delivery/boms/${bom.id}/decision`, { decision: 'approved', reason: 'BOM 版本核对无误，同意冻结' }, this.T.qa_li);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    bom = (del.boms || []).find((b) => b.code === 'BOM-LF01');
    if (bom && ['frozen', 'partial'].includes(bom.status)) {
      await this.cmd(this.pid, `/delivery/boms/${bom.id}/kit`, {
        items: (bom.items || []).map((i) => ({ code: i.code, available_quantity: i.quantity })),
        evidence_ids: [evId],
      }, this.T.pm_zhang);
    }
    await this.ensureGateApproved('kitting', '零件齐套放行 Gate (G4)', evId);

    // 六步装配
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    let asm = (del.assemblies || []).find((a) => a.code === 'ASM-LF01');
    if (!asm) {
      asm = (await this.cmd(this.pid, '/delivery/assemblies', {
        code: 'ASM-LF01', title: '干法电极高速成膜整线装配', bom_id: bom.id, owner_id: this.U.eng_wang,
        task_id: firstTask.task_id, requirement_ids: reqIds,
      }, this.T.pm_zhang)).result;
    }
    if (['draft', 'rejected'].includes(asm.status)) {
      await this.cmd(this.pid, `/delivery/assemblies/${asm.id}/start`, { evidence_ids: [evId] }, this.T.eng_wang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.eng_wang);
    asm = (del.assemblies || []).find((a) => a.code === 'ASM-LF01');
    const doneSteps = new Set((asm.steps || []).map((s) => s.step));
    for (const [step, ago, note] of [
      ['on_island', 10, '成膜主机机架上岛精调定位'],
      ['assembling', 8, '压延辊、模头与传动伺服装配到位'],
      ['unit_inspection', 6, '空载同轴度与跳动检验合格'],
      ['wiring_inspection', 5, '安全门联锁与防爆接地检查合格'],
      ['off_island', 4, '整机下岛转入联调区'],
      ['handover', 3, '正式移交测试工程师联调'],
    ]) {
      if (!doneSteps.has(step)) {
        await this.cmd(this.pid, `/delivery/assemblies/${asm.id}/steps`, { step, actual_date: daysAgo(ago), note, evidence_ids: [evId] }, this.T.eng_wang);
      }
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    asm = (del.assemblies || []).find((a) => a.code === 'ASM-LF01');
    if (asm.status === 'in_progress') {
      await this.cmd(this.pid, `/delivery/assemblies/${asm.id}/submit`, { reviewer_id: this.U.qa_li, evidence_ids: [evId] }, this.T.pm_zhang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.qa_li);
    asm = (del.assemblies || []).find((a) => a.code === 'ASM-LF01');
    if (asm && asm.status === 'in_review') {
      await this.cmd(this.pid, `/delivery/assemblies/${asm.id}/decision`, { decision: 'approved', reason: '六步装配及证据核验通过' }, this.T.qa_li);
    }
    await this.ensureGateApproved('assembly-test-handover', '装配与测试交接 Gate (G5)', evId);

    // SIT + FAT
    await this.ensureTestApproved('SIT-LF01', 'SIT', asm.id, firstTask.task_id, reqIds, evId, [
      { code: 'C01', title: '成膜速度 ≥ 80 m/min，膜厚公差 ±2μm', required: true },
    ]);
    await this.ensureTestApproved('FAT-LF01', 'FAT', asm.id, firstTask.task_id, reqIds, evId, [
      { code: 'F01', title: '连续 8 小时带料运行无故障', required: true },
    ]);
    await this.ensureGateApproved('fat-confirm', 'FAT 确认 Gate (G6)', evId);

    // 一条已批工时 + 四算 (概/预/核 已批准，决算准备就绪)
    const fin = await this.get(`/api/pms/projects/${this.pid}/finance`, this.T.fin_chen);
    if (!(fin.time_entries || []).length) {
      const te = (await this.cmd(this.pid, '/time-entries', {
        task_id: firstTask.task_id, work_date: daysAgo(3), hours: 8,
        note: '成膜主机精密装配与急停联锁联调', reviewer_id: this.U.fin_chen,
      }, this.T.eng_wang)).result;
      await this.cmd(this.pid, `/time-entries/${te.id}/review`, { decision: 'approved', reason: '工时记录与装配日志一致' }, this.T.fin_chen);
    }
    for (const [kind, name, rev, entries] of [
      ['estimate', '项目概算 V1', '680000.00', [['material', '核心压延与模头', '320000.00'], ['labor', '设计与装配人工', '145000.00'], ['manufacturing', '精密加工费用', '65000.00']]],
      ['budget', '项目控制预算 V1', '680000.00', [['material', '核心压延与模头', '305000.00'], ['labor', '设计与装配人工', '140000.00'], ['manufacturing', '精密加工费用', '60000.00']]],
      ['actual', '核算成本 V1', '680000.00', [['material', '关键组件实际采购', '298000.00'], ['labor', '已核准研发与装配人工', '128000.00'], ['travel', '厂内及客户现场差旅', '18500.00']]],
    ]) {
      await this.ensureCostApproved(kind, name, rev, entries);
    }
    // 部分任务更新进度
    const leaves = (pl.tasks || []).filter((t) => t.task_type !== 'summary');
    if (leaves[0] && leaves[0].status !== 'done') {
      await this.cmd(this.pid, `/tasks/${leaves[0].task_id}/feedback`, {
        status: 'in_progress', percent_complete: 75, remaining_days: 3,
        comment: '装配与 SIT 联调已完成', actual_start: daysAgo(12),
      }, this.T.eng_wang).catch(() => {});
    }
  }

  async ensureTestApproved(code, type, asmId, taskId, reqIds, evId, criteria) {
    let del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    let t = (del.tests || []).find((x) => x.code === code);
    if (!t) {
      t = (await this.cmd(this.pid, '/delivery/tests', {
        code, title: `${type} 验收测试 (${code})`, assembly_id: asmId, test_type: type,
        owner_id: this.U.eng_wang, criteria, task_id: taskId, requirement_ids: reqIds,
      }, this.T.pm_zhang)).result;
    }
    if (['draft', 'rejected'].includes(t.status)) {
      await this.cmd(this.pid, `/delivery/tests/${t.id}/results`, {
        checks: criteria.map((c) => ({ code: c.code, passed: true, actual: '实测指标完全达到技术协议要求', evidence_ids: [evId] })),
        due_date: shift(10),
      }, this.T.eng_wang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    t = (del.tests || []).find((x) => x.code === code);
    if (['ready', 'rejected'].includes(t.status)) {
      await this.cmd(this.pid, `/delivery/tests/${t.id}/submit`, { reviewer_id: this.U.qa_li, evidence_ids: [evId] }, this.T.pm_zhang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.qa_li);
    t = (del.tests || []).find((x) => x.code === code);
    if (t && t.status === 'in_review') {
      await this.cmd(this.pid, `/delivery/tests/${t.id}/decision`, { decision: 'approved', reason: `${type} 实测数据复核通过` }, this.T.qa_li);
    }
    return t;
  }

  async ensureCostApproved(kind, name, rev, entries) {
    let f = await this.get(`/api/pms/projects/${this.pid}/finance`, this.T.fin_chen);
    let cv = (f.cost_versions || []).find((x) => x.kind === kind);
    if (!cv) {
      cv = (await this.cmd(this.pid, '/cost-versions', {
        kind, period: '2026-12', currency: 'CNY', name, revenue: rev, reviewer_id: this.U.fin_chen,
      }, this.T.admin)).result;
    }
    if (cv.status === 'draft') {
      if (!(cv.entries || []).length) {
        let i = 1;
        for (const [category, label, amount] of entries) {
          await this.cmd(this.pid, `/cost-versions/${cv.id}/entries`, {
            category, label, amount, source_ref: `SRC-LF01-${kind.toUpperCase()}-0${i++}`,
          }, this.T.admin);
        }
      }
      await this.cmd(this.pid, `/cost-versions/${cv.id}/submit`, {}, this.T.admin);
    }
    f = await this.get(`/api/pms/projects/${this.pid}/finance`, this.T.fin_chen);
    cv = (f.cost_versions || []).find((x) => x.id === cv.id);
    if (cv && cv.status === 'submitted') {
      await this.cmd(this.pid, `/cost-versions/${cv.id}/review`, {
        decision: 'approved', reason: '凭证齐全，成本口径核对无误',
      }, this.T.fin_chen);
    }
    return cv;
  }

  /** Step 9→10: 批准决算 + 完成发运签收与 SAT + 完成所有叶级任务 + 进入收尾并 100% 就绪 */
  async prepareClosingReady() {
    let g = await this.get(`/api/pms/projects/${this.pid}/governance`, this.T.pm_zhang);
    const evId = ((g.documents || []).find((d) => d.status === 'registered') || (g.documents || [])[0]).id;

    // 批准任何待审工时单 (保证财务关闭门控清空)
    const fin = await this.get(`/api/pms/projects/${this.pid}/finance`, this.T.fin_chen);
    for (const te of fin.time_entries || []) {
      if (te.status === 'submitted') {
        await this.cmd(this.pid, `/time-entries/${te.id}/review`, { decision: 'approved', reason: '工时审核通过' }, this.T.fin_chen);
      }
    }
    // 决算批准
    await this.ensureCostApproved('settlement', '项目决算 V1', '680000.00', [
      ['material', '核心压延与模头最终结算', '301000.00'],
      ['labor', '研发装配调试人工结算', '132000.00'],
      ['manufacturing', '精密加工结算', '56000.00'],
      ['travel', '现场安装差旅结算', '21000.00'],
    ]);

    // 发运签收 + SAT + G8
    let del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    const asm = (del.assemblies || [])[0];
    const pl = await this.get(`/api/pms/projects/${this.pid}/planning`, this.T.pm_zhang);
    const firstTask = (pl.tasks || []).find((t) => t.task_type !== 'summary');
    const reqIds = (g.requirements || []).map((r) => r.id);

    let ship = (del.shipments || []).find((s) => s.code === 'SHIP-LF01');
    if (!ship) {
      ship = (await this.cmd(this.pid, '/delivery/shipments', {
        code: 'SHIP-LF01', title: '干法电极高速成膜整线发运', assembly_ids: [asm.id],
        consignee: '尚水客户设备工程部', delivery_address: '客户示范基地 A 车间',
        planned_date: daysAgo(2), reviewer_id: this.U.qa_li, task_id: firstTask.task_id, requirement_ids: reqIds,
      }, this.T.pm_zhang)).result;
    }
    if (ship.status === 'draft') {
      await this.cmd(this.pid, `/delivery/shipments/${ship.id}/conditions`, {
        warehouse_in_confirmed: true, warehouse_note: '整线已装箱入库并复核清单', evidence_ids: [evId],
      }, this.T.pm_zhang);
      await this.cmd(this.pid, `/delivery/shipments/${ship.id}/submit`, { evidence_ids: [evId] }, this.T.pm_zhang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.qa_li);
    ship = (del.shipments || []).find((s) => s.code === 'SHIP-LF01');
    if (ship && ship.status === 'in_review') {
      await this.cmd(this.pid, `/delivery/shipments/${ship.id}/decision`, { decision: 'approved', reason: '发运条件齐备，准予放行' }, this.T.qa_li);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.pm_zhang);
    ship = (del.shipments || []).find((s) => s.code === 'SHIP-LF01');
    if (ship && ship.status === 'released') {
      await this.cmd(this.pid, `/delivery/shipments/${ship.id}/dispatch`, {
        shipped_on: daysAgo(2), tracking_no: 'SHANGSHUI-LF01', evidence_ids: [evId],
      }, this.T.pm_zhang);
    }
    del = await this.get(`/api/pms/projects/${this.pid}/delivery`, this.T.qa_li);
    ship = (del.shipments || []).find((s) => s.code === 'SHIP-LF01');
    if (ship && ship.status === 'shipped') {
      await this.cmd(this.pid, `/delivery/shipments/${ship.id}/receipt`, {
        received_on: daysAgo(1), receiver_name: '客户示范基地经理', acceptance: 'accepted', evidence_ids: [evId],
      }, this.T.qa_li);
    }

    await this.ensureTestApproved('SAT-LF01', 'SAT', asm.id, firstTask.task_id, reqIds, evId, [
      { code: 'S01', title: '客户现场连续生产 4 小时并签署验收纪要', required: true },
    ]);
    await this.ensureGateApproved('sat-confirm', 'SAT 条件确认 Gate (G8)', evId);
    await this.ensureGateApproved('handover', '项目交底 Gate (G7)', evId);

    // 所有叶级任务完工
    const leaves = (pl.tasks || []).filter((t) => t.task_type !== 'summary');
    for (const t of leaves) {
      if (t.status === 'done') continue;
      await this.cmd(this.pid, `/tasks/${t.task_id}/feedback`, {
        status: 'done', percent_complete: 100, remaining_days: 0,
        comment: '任务已完工并通过验收', actual_start: daysAgo(10), actual_end: daysAgo(1),
      }, this.T.pm_zhang);
    }

    // 进入收尾阶段
    await this.transitionTo('closing', '全部叶级任务完工，进入收尾归档阶段', this.T.pm_zhang);

    // 完成收尾检查 + 移交 + 经验教训
    let c = await this.get(`/api/pms/projects/${this.pid}/closure`, this.T.pm_zhang);
    for (const item of c.checks || []) {
      if (item.status !== 'completed') {
        await this.cmd(this.pid, `/closure/checks/${item.item_id}/complete`, {
          evidence_ref: evId, comment: `已完成核对并归档：${item.title}`,
        }, this.T.pm_zhang);
      }
    }
    if (!(c.handoffs || []).length) {
      const ho = (await this.cmd(this.pid, '/closure/handoffs', {
        title: '备品备件与运维手册正式移交售后团队', required: true, owner_id: this.U.pm_zhang, due_date: shift(7),
      }, this.T.pm_zhang)).result;
      await this.cmd(this.pid, `/closure/handoffs/${ho.item_id || ho.id}/complete`, {
        evidence_ref: evId, comment: '备件与运维培训记录已移交并签收',
      }, this.T.pm_zhang);
    } else {
      for (const ho of c.handoffs || []) {
        if (ho.status !== 'completed') {
          await this.cmd(this.pid, `/closure/handoffs/${ho.item_id || ho.id}/complete`, {
            evidence_ref: evId, comment: '移交事项已完成签收',
          }, this.T.pm_zhang);
        }
      }
    }
    c = await this.get(`/api/pms/projects/${this.pid}/closure`, this.T.pm_zhang);
    if (!(c.lessons || []).length) {
      await this.cmd(this.pid, '/closure/lessons', {
        title: '关键长周期压延辊采购前置锁定', category: '供应链',
        content: '在计划阶段即冻结压延辊技术规格并锁定交期，有效保障整线准时上岛装配。', owner_id: this.U.pm_zhang,
      }, this.T.pm_zhang);
      await this.cmd(this.pid, '/closure/lessons', {
        title: 'FAT 前置联合检查单提升一次通过率', category: '质量',
        content: '通过 URS 矩阵与联锁清单前置核查，FAT 一次通过并大幅缩短现场调试周期。', owner_id: this.U.eng_wang,
      }, this.T.pm_zhang);
    }

    // 提交关闭审批 (先验清 blockers)
    c = await this.get(`/api/pms/projects/${this.pid}/closure`, this.T.pm_zhang);
    if ((c.blockers || []).length) {
      throw new Error(`关闭阻塞未清空: ${c.blockers.join(' | ')}`);
    }
    if (!c.approval) {
      await this.cmd(this.pid, '/closure/submit', { reviewer_id: this.U.qa_li }, this.T.pm_zhang);
    }
    return this.get(`/api/pms/projects/${this.pid}/closure`, this.T.pm_zhang);
  }

  /** Step 10b: QA 独立批准关闭审批 + PM 正式关闭归档 */
  async approveAndCloseProject() {
    let c = await this.get(`/api/pms/projects/${this.pid}/closure`, this.T.qa_li);
    if (c.approval && c.approval.status === 'submitted') {
      await this.cmd(this.pid, '/closure/review', {
        decision: 'approved', reason: '五域就绪度全绿、快照核验无误，同意正式关闭归档',
      }, this.T.qa_li);
    }
    await this.transitionTo('closed', '收尾清单、决算与交付链全部闭环，正式关闭归档', this.T.pm_zhang);
    return this.get(`/api/pms/projects/${this.pid}`, this.T.pm_zhang);
  }
}

module.exports = { LifecycleHelper, PROJECT_NO, PROJECT_NAME, DEMO_PWD, BASE };
