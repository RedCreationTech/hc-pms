const { test, expect } = require('@playwright/test');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const DEMO_PWD = 'Pms!2026';

async function attachWatchers(page, tag) {
  const issues = [];
  page.on('pageerror', (err) => issues.push(`[${tag}] pageerror: ${err.message}`));
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      const txt = msg.text();
      if (!txt.includes('favicon.ico')) issues.push(`[${tag}] console.error: ${txt}`);
    }
  });
  page.on('response', (res) => {
    const status = res.status();
    const url = res.url();
    if (status >= 400 && url.includes('/api/')) {
      issues.push(`[${tag}] HTTP ${status} ${url}`);
    }
  });
  return issues;
}

async function loginAs(page, username, password = DEMO_PWD) {
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill(username);
  await page.locator('input[type="password"]').first().fill(password);
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(500);
}

async function logout(page) {
  await page.evaluate(() => {
    localStorage.clear();
    sessionStorage.clear();
  });
  await page.context().clearCookies();
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
}

async function openMenu(page, ...items) {
  for (let i = 0; i < items.length - 1; i++) {
    const title = page.locator('.ant-menu-submenu-title', { hasText: items[i] }).first();
    const parent = title.locator('..');
    const isOpen = await parent.evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
    if (!isOpen) {
      await title.click();
      await page.waitForTimeout(250);
    }
  }
  await page.locator('.ant-menu-item', { hasText: items[items.length - 1] }).first().click();
  await page.waitForTimeout(600);
}

async function openProjectDrawer(page, namePart) {
  await openMenu(page, '项目管理', '项目台账');
  await page.getByRole('button', { name: new RegExp(namePart) }).first().click();
  const drawer = page.locator('.ant-drawer').first();
  await expect(drawer).toBeVisible({ timeout: 15000 });
  await page.waitForTimeout(500);
  return drawer;
}

async function pickFirstMultiOption(page, dialog, labelText) {
  const item = dialog.locator('.ant-form-item', { hasText: labelText }).first();
  const combo = item.locator('[role="combobox"]').first();
  await item.locator('.ant-select').first().click();
  const listId = await combo.getAttribute('aria-controls');
  const dropdown = listId
    ? page.locator('.ant-select-dropdown').filter({ has: page.locator(`[id="${listId}"]`) })
    : page.locator('.ant-select-dropdown:visible');
  await dropdown.locator('.ant-select-item-option').first().click();
  await dialog.locator('.ant-modal-title').click();
  await page.waitForTimeout(200);
}

async function pickSelectOption(page, dialog, labelText, optionText) {
  const item = dialog.locator('.ant-form-item', { hasText: labelText }).first();
  const combo = item.locator('[role="combobox"]').first();
  await item.locator('.ant-select').first().click();
  const listId = await combo.getAttribute('aria-controls');
  const dropdown = listId
    ? page.locator('.ant-select-dropdown').filter({ has: page.locator(`[id="${listId}"]`) })
    : page.locator('.ant-select-dropdown:visible');
  await dropdown.locator('.ant-select-item-option', { hasText: optionText }).first().click();
  await page.waitForTimeout(250);
}

async function fillField(dialog, labelText, value) {
  const item = dialog.locator('.ant-form-item', { hasText: labelText }).first();
  const input = item.locator('input, textarea').first();
  await input.fill(value);
}

async function fillDate(dialog, labelText, value) {
  const item = dialog.locator('.ant-form-item', { hasText: labelText }).first();
  const input = item.locator('input').first();
  await input.fill(value);
  await input.blur();
}

test('62页蓝图偏差追平项端到端验收（A06/D07/E06/B18/PBS看板/差异矩阵）', async ({ page }) => {
  test.setTimeout(180000);
  const issues = await attachWatchers(page, 'bp-gaps');

  // ── 1. PM (pm_zhang): PBS 11阶段看板 + 差异矩阵 + A06/D07/E06/B18 发起 ──
  await loginAs(page, 'pm_zhang');
  const drawer = await openProjectDrawer(page, '华能新能源二期');

  // 过程看板：11 阶段灯带 + PBS 结构树 + 5 个专项页签
  await drawer.getByRole('tab', { name: '过程看板' }).click();
  await page.waitForTimeout(600);
  for (const stage of ['项目立项', '设计准备', '研发设计', '零件齐套', '装配管理', 'SIT管理', 'FAT管理', '发货', '现场安装调试', 'SAT', '项目收尾']) {
    await expect(drawer.getByText(stage, { exact: true }).first()).toBeVisible();
  }
  await expect(drawer.getByText('PBS 产品结构树')).toBeVisible();
  for (const subTab of ['全景总览', '需求/DQ与关口', '齐套与采购', '装配与SIT/FAT', '发运/出口与交底']) {
    await drawer.getByRole('tab', { name: subTab }).click();
    await page.waitForTimeout(250);
  }
  await drawer.getByRole('tab', { name: '需求/DQ与关口' }).click();
  await expect(drawer.getByText('DQ 文件确认清单')).toBeVisible();
  await drawer.getByRole('tab', { name: '齐套与采购' }).click();
  await expect(drawer.getByText('缺件清单下钻（Shortage List）')).toBeVisible();
  await expect(drawer.getByText('六类采购分类追踪')).toBeVisible();
  await drawer.getByRole('tab', { name: '装配与SIT/FAT' }).click();
  await expect(drawer.getByText('装配执行进度（上岛/装配/交检/下岛/交接）')).toBeVisible();
  await expect(drawer.getByText('SIT / FAT / SAT 试验执行与整改')).toBeVisible();
  await drawer.getByRole('tab', { name: '发运/出口与交底' }).click();
  await expect(drawer.getByText('外向交货发运单')).toBeVisible();
  await expect(drawer.getByText('国际项目出口申请').first()).toBeVisible();
  await expect(drawer.getByText('项目交底与 G7 关口')).toBeVisible();

  // 层级筛选按钮可点击无报错
  await drawer.getByRole('button', { name: '1级' }).click();
  await page.waitForTimeout(200);
  await drawer.getByRole('button', { name: /全\s*部/ }).click();

  // 项目费用：成本分项预核算差异矩阵
  await drawer.getByRole('tab', { name: '项目费用' }).click();
  await page.waitForTimeout(600);
  await expect(drawer.getByText('成本分项预核算差异矩阵 (F08)')).toBeVisible();

  // 工程交付：A06 订单匹配
  await drawer.getByRole('tab', { name: '工程交付' }).click();
  await page.waitForTimeout(600);
  await drawer.getByRole('tab', { name: '订单匹配' }).click();
  await expect(drawer.getByText('订单行与物料匹配 (A06)')).toBeVisible();
  await drawer.getByRole('button', { name: '登记订单行' }).click();
  const omDlg = page.getByRole('dialog', { name: '登记订单行并派生匹配任务' });
  await expect(omDlg).toBeVisible();
  await fillField(omDlg, '订单编号', 'SO-E2E-001');
  await fillField(omDlg, '所属产品线', '整线装备');
  await pickSelectOption(page, omDlg, '匹配责任人', 'pm_zhang');
  await omDlg.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(omDlg).toBeHidden({ timeout: 10000 });
  await expect(drawer.getByText('SO-E2E-001')).toBeVisible({ timeout: 10000 });

  await drawer.getByRole('button', { name: '一键确认匹配' }).first().click();
  const omConfirm = page.getByRole('dialog', { name: '确认订单行物料匹配' });
  await expect(omConfirm).toBeVisible();
  await omConfirm.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(omConfirm).toBeHidden({ timeout: 10000 });
  await page.waitForTimeout(400);

  // D07 采购追踪
  await drawer.getByRole('tab', { name: '采购追踪' }).click();
  await expect(drawer.getByText('采购分类追踪 (D07)')).toBeVisible();
  await drawer.getByRole('button', { name: '新增采购追踪' }).click();
  const procDlg = page.getByRole('dialog', { name: '新增采购分类追踪' });
  await expect(procDlg).toBeVisible();
  await fillField(procDlg, '追踪编号', 'PROC-E2E-01');
  await fillField(procDlg, '采购标题', '防爆主电机采购追踪');
  await fillField(procDlg, '供应商', 'ABB电气');
  await fillField(procDlg, '采购订单号', 'PO-E2E-8801');
  await fillDate(procDlg, '承诺交期', '2027-03-15');
  await pickSelectOption(page, procDlg, '跟单责任人', 'pm_zhang');
  await procDlg.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(procDlg).toBeHidden({ timeout: 10000 });
  await expect(drawer.getByText('PROC-E2E-01')).toBeVisible({ timeout: 10000 });

  await drawer.getByRole('button', { name: '登记到货' }).first().click();
  const fbDlg = page.getByRole('dialog', { name: '登记到货与交期反馈' });
  await expect(fbDlg).toBeVisible();
  await fillDate(fbDlg, '实际到货日期', '2026-12-22');
  await fbDlg.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(fbDlg).toBeHidden({ timeout: 10000 });
  await expect(drawer.getByText('已到齐').first()).toBeVisible({ timeout: 10000 });

  // E06 国际出口申请：新建并提交给 qa_li
  await drawer.getByRole('tab', { name: '国际出口' }).click();
  await expect(drawer.getByText('国际项目出口申请 (E06)')).toBeVisible();
  await drawer.getByRole('button', { name: '新建出口申请' }).click();
  const expDlg = page.getByRole('dialog', { name: '新建国际项目出口申请' });
  await expect(expDlg).toBeVisible();
  await fillField(expDlg, '出口申请编号', 'EXP-E2E-01');
  await fillField(expDlg, '申请标题', '德国线体整机出口');
  await fillField(expDlg, '海外客户名称', 'NordicCell GmbH');
  await fillField(expDlg, 'SAP 订单号', 'SAP-EXP-001');
  await fillDate(expDlg, '计划出厂日期', '2027-04-01');
  await fillField(expDlg, '设备明细', '双行星搅拌机1套、PLC主控柜1套');
  await pickSelectOption(page, expDlg, '负责人', 'pm_zhang');
  await expDlg.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(expDlg).toBeHidden({ timeout: 10000 });
  await expect(drawer.getByText('EXP-E2E-01')).toBeVisible({ timeout: 10000 });

  await drawer.getByRole('button', { name: '提交审批' }).first().click();
  const expSub = page.getByRole('dialog', { name: '提交出口申请审批' });
  await expect(expSub).toBeVisible();
  await pickSelectOption(page, expSub, '独立审核人', 'qa_li');
  await pickFirstMultiOption(page, expSub, '证据文档版本');
  await expSub.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(expSub).toBeHidden({ timeout: 10000 });

  // B18 交期解冻：新建并提交给 qa_li
  await drawer.getByRole('tab', { name: '交期解冻' }).click();
  await expect(drawer.getByText('交期变更与项目解冻 (B18)')).toBeVisible();
  await drawer.getByRole('button', { name: '发起解冻申请' }).click();
  const ufDlg = page.getByRole('dialog', { name: '发起交期变更与项目解冻' });
  await expect(ufDlg).toBeVisible();
  await fillField(ufDlg, '解冻申请编号', 'UF-E2E-01');
  await fillField(ufDlg, '申请标题', '客户厂房延期顺延交期');
  await fillDate(ufDlg, '新计划完工日期', '2027-06-30');
  await fillField(ufDlg, '客户交期变更说明', '客户土建延迟，书面申请顺延');
  await pickSelectOption(page, ufDlg, '经办人', 'pm_zhang');
  await ufDlg.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(ufDlg).toBeHidden({ timeout: 10000 });
  await expect(drawer.getByText('UF-E2E-01')).toBeVisible({ timeout: 10000 });

  await drawer.getByRole('button', { name: '提交审批' }).first().click();
  const ufSub = page.getByRole('dialog', { name: '提交解冻审批' });
  await expect(ufSub).toBeVisible();
  await pickSelectOption(page, ufSub, '独立审核人', 'qa_li');
  await pickFirstMultiOption(page, ufSub, '证据文档版本');
  await ufSub.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(ufSub).toBeHidden({ timeout: 10000 });

  await logout(page);

  // ── 2. QA (qa_li): 独立审批 E06 国际出口与 B18 交期解冻 ──
  await loginAs(page, 'qa_li');
  const qaDrawer = await openProjectDrawer(page, '华能新能源二期');
  await qaDrawer.getByRole('tab', { name: '工程交付' }).click();
  await page.waitForTimeout(500);

  await qaDrawer.getByRole('tab', { name: '国际出口' }).click();
  await qaDrawer.getByRole('button', { name: /批\s*准/ }).first().click();
  const expDec = page.getByRole('dialog', { name: '批准出口申请' });
  await fillField(expDec, '审批意见', '包装箱清单与出口单证齐全，批准放行');
  await expDec.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(expDec).toBeHidden({ timeout: 10000 });
  await expect(qaDrawer.getByRole('tabpanel', { name: '国际出口' }).locator('.ant-tag', { hasText: '已批准' }).first()).toBeVisible({ timeout: 10000 });

  await qaDrawer.getByRole('tab', { name: '交期解冻' }).click();
  await qaDrawer.getByRole('button', { name: /批\s*准/ }).first().click();
  const ufDec = page.getByRole('dialog', { name: '批准交期变更解冻' });
  await fillField(ufDec, '审批意见', '同意顺延项目完工日期至 2027-06-30');
  await ufDec.getByRole('button', { name: /保\s*存|确\s*定|提\s*交/ }).click();
  await expect(ufDec).toBeHidden({ timeout: 10000 });
  await expect(qaDrawer.getByRole('tabpanel', { name: '交期解冻' }).locator('.ant-tag', { hasText: '已批准' }).first()).toBeVisible({ timeout: 10000 });

  // 验证项目概况里计划完工日期已同步更新为 2027-06-30
  await qaDrawer.getByRole('tab', { name: '项目概况' }).click();
  await expect(qaDrawer.getByRole('tabpanel', { name: '项目概况' }).getByText('2027-06-30').first()).toBeVisible({ timeout: 10000 });

  expect(issues, `检测到运行时异常:\n${issues.join('\n')}`).toEqual([]);
});
