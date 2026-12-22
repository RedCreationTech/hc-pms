const { test, expect } = require('@playwright/test');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const DEMO_PWD = 'Pms!2026';

async function attachWatchers(page, roleTag) {
  const issues = [];
  page.on('pageerror', (err) => issues.push(`[${roleTag}] pageerror: ${err.message}`));
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      const txt = msg.text();
      if (!txt.includes('favicon.ico')) issues.push(`[${roleTag}] console.error: ${txt}`);
    }
  });
  page.on('response', (res) => {
    const status = res.status();
    const url = res.url();
    if (status >= 400 && url.includes('/api/')) {
      issues.push(`[${roleTag}] HTTP ${status} ${url}`);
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
  await page.waitForTimeout(600);
}

async function logout(page) {
  // 清除会话 token 并返回登录页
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

test('全角色业务实战流程端到端验证（7 大角色）', async ({ page }) => {
  test.setTimeout(180000);
  const issues = await attachWatchers(page, 'multi-role');

  // ── 1. 售前方案工程师 presales_wu ──
  await loginAs(page, 'presales_wu');
  await openMenu(page, '项目管理', '售前资料交接');
  await expect(page.getByRole('heading', { name: '售前资料交接' })).toBeVisible();
  // 切换到 HC-2026-PS09
  const projSelect = page.locator('.ant-select').first();
  await projSelect.click();
  await page.locator('.ant-select-item-option', { hasText: 'HC-2026-PS09' }).first().click();
  await page.waitForTimeout(500);
  await expect(page.getByText('宁德四期检测单元售前资料交接单')).toBeVisible();
  await expect(page.getByText('已退回').first()).toBeVisible();
  // 补交资料并绑定剩余两份文档证据
  await page.getByRole('button', { name: '补交资料' }).first().click();
  const editModal = page.getByRole('dialog', { name: '维护交接资料' });
  await expect(editModal).toBeVisible();
  for (const docName of ['技术协议签字版', '商务合同扫描件', '客户厂房布局图', '工艺参数确认表']) {
    const input = editModal.locator('label.ant-checkbox-wrapper', { hasText: docName }).locator('input[type="checkbox"]').first();
    if (!(await input.isChecked())) {
      await editModal.locator('label.ant-checkbox-wrapper', { hasText: docName }).first().click();
    }
  }
  await editModal.getByRole('button', { name: /保\s*存/ }).click();
  await expect(editModal).toBeHidden({ timeout: 10000 });
  await page.waitForTimeout(500);
  await expect(page.getByText('齐备').first()).toBeVisible();
  // 提交独立评审给 qa_li
  await page.getByRole('button', { name: '提交评审' }).first().click();
  const subModal = page.getByRole('dialog', { name: '提交交接评审' });
  await subModal.locator('.ant-select').first().click();
  await page.locator('.ant-select-item-option', { hasText: 'qa_li' }).first().click();
  await subModal.locator('textarea').fill('四项必交资料已补齐并绑定文档版本，请审核');
  await subModal.getByRole('button', { name: /提\s*交/ }).click();
  await expect(subModal).toBeHidden({ timeout: 10000 });
  await expect(page.getByText('已提交').first()).toBeVisible();
  // 确认售前菜单隔离：看不到模板与规则、经营目标看板
  await expect(page.locator('.ant-menu-item', { hasText: '模板与规则' })).toHaveCount(0);
  await expect(page.locator('.ant-menu-item', { hasText: '经营目标看板' })).toHaveCount(0);
  await logout(page);

  // ── 2. 项目经理 pm_zhang ──
  await loginAs(page, 'pm_zhang');
  await openMenu(page, '项目管理', '项目驾驶舱');
  await expect(page.getByRole('heading', { name: '项目驾驶舱' })).toBeVisible();
  await openMenu(page, '项目管理', '项目台账');
  await page.getByRole('button', { name: '华能新能源二期全自动双行星制浆整线项目' }).first().click();
  const drawer = page.locator('.ant-drawer').first();
  await expect(drawer).toBeVisible();
  for (const tabName of ['项目概况', '计划与执行', '售前资料交接', '需求与治理', '工程交付', '过程看板', '实际工时', '项目费用', '结项与移交']) {
    await drawer.getByRole('tab', { name: tabName }).click();
    await page.waitForTimeout(350);
  }
  await drawer.getByRole('button', { name: '返回项目台账' }).click();
  // AI 工作台自然语言查驾驶舱
  await openMenu(page, 'AI 能力', 'AI 工作台');
  await expect(page.getByText('AI 自然语言工作台')).toBeVisible();
  await page.locator('textarea').first().fill('查看项目驾驶舱概览');
  await page.getByRole('button', { name: '发送' }).click();
  await expect(page.locator('.ai-markdown-body table').first()).toBeVisible({ timeout: 15000 });
  await logout(page);

  // ── 3. 工程与现场执行 eng_wang ──
  await loginAs(page, 'eng_wang');
  await expect(page.locator('.ant-menu-item', { hasText: '经营目标看板' })).toHaveCount(0);
  await expect(page.locator('.ant-menu-item', { hasText: '模板与规则' })).toHaveCount(0);
  await openMenu(page, '项目管理', '我的待办');
  await expect(page.getByText('我负责的事项 6')).toBeVisible();
  await openMenu(page, '项目管理', '项目台账');
  await page.getByRole('button', { name: '华能新能源二期全自动双行星制浆整线项目' }).first().click();
  const engDrawer = page.locator('.ant-drawer').first();
  await expect(engDrawer).toBeVisible();
  // 验证费用页签权限隔离提示且无 403 请求
  await engDrawer.getByRole('tab', { name: '项目费用' }).click();
  await expect(engDrawer.getByText('当前账号没有项目费用读取权限')).toBeVisible();
  // 验证实际工时可正常读取并看到已提工时
  await engDrawer.getByRole('tab', { name: '实际工时' }).click();
  await expect(engDrawer.getByText('完成双行星主机减速机装配与空载联调')).toBeVisible();
  await engDrawer.getByRole('button', { name: '返回项目台账' }).click();
  await logout(page);

  // ── 4. 质量与独立评审 qa_li ──
  await loginAs(page, 'qa_li');
  await openMenu(page, '项目管理', '我的待办');
  await expect(page.getByText('待我审批 1')).toBeVisible();
  await expect(page.getByText('待我确认升级 3')).toBeVisible();
  await openMenu(page, '项目管理', '售前资料交接');
  await page.locator('.ant-select').first().click();
  await page.locator('.ant-select-item-option', { hasText: 'HC-2026-PS09' }).first().click();
  await page.waitForTimeout(500);
  await expect(page.getByText('已提交 1').first()).toBeVisible();
  await page.getByRole('button', { name: /批\s*准/ }).first().click();
  const appModal = page.getByRole('dialog', { name: '批准售前资料交接' });
  await appModal.locator('textarea').fill('四项必交资料及受控文档核验通过，同意立项');
  await appModal.getByRole('button', { name: '确认批准' }).click();
  await expect(appModal).toBeHidden({ timeout: 10000 });
  await expect(page.getByText('已批准 1').first()).toBeVisible();
  await logout(page);

  // ── 5. 财务成本负责人 fin_chen ──
  await loginAs(page, 'fin_chen');
  await openMenu(page, '项目管理', '我的待办');
  await expect(page.getByText('待我审批 1')).toBeVisible();
  await openMenu(page, '项目管理', '经营目标看板');
  await expect(page.getByRole('heading', { name: '经营目标看板' })).toBeVisible();
  await expect(page.getByText('2026 Q4').first()).toBeVisible();
  await openMenu(page, '项目管理', '报表中心');
  await expect(page.getByText('已登记费用总额')).toBeVisible();
  await openMenu(page, '项目管理', '项目台账');
  await page.getByRole('button', { name: '华能新能源二期全自动双行星制浆整线项目' }).first().click();
  const finDrawer = page.locator('.ant-drawer').first();
  await finDrawer.getByRole('tab', { name: '项目费用' }).click();
  await expect(finDrawer.getByText('360000.00').first()).toBeVisible();
  await finDrawer.getByRole('tab', { name: '承诺与预算控制' }).click();
  await expect(finDrawer.getByText('PO-EP08-01')).toBeVisible();
  await finDrawer.getByRole('button', { name: '返回项目台账' }).click();
  await logout(page);

  // ── 6. 总经理/PMO boss_zhao ──
  await loginAs(page, 'boss_zhao');
  await openMenu(page, '项目管理', '项目驾驶舱');
  await expect(page.getByRole('heading', { name: '项目驾驶舱' })).toBeVisible();
  await openMenu(page, '项目管理', '项目组合看板');
  await expect(page.getByText('华能新能源二期全自动双行星制浆整线项目')).toBeVisible();
  // 展开行下钻子项目/单机
  const epRow = page.locator('table tbody tr', { hasText: 'HC-2026-EP08' }).first();
  const expandBtn = epRow.locator('.ant-table-row-expand-icon').first();
  if (await expandBtn.count()) {
    await expandBtn.click();
    await page.waitForTimeout(300);
  }
  await openMenu(page, '项目管理', '经营目标看板');
  await expect(page.getByText('2026 Q4').first()).toBeVisible();
  await openMenu(page, '项目管理', '报表中心');
  await expect(page.getByText('在管项目总数')).toBeVisible();
  await openMenu(page, '项目管理', '全局检索');
  await page.locator('input[placeholder*="关键字"]').first().fill('华能');
  await page.getByRole('button', { name: /检\s*索/ }).first().click();
  await expect(page.getByText('HC-2026-EP08').first()).toBeVisible({ timeout: 10000 });
  await logout(page);

  // ── 7. 业务管理员 admin ──
  await loginAs(page, 'admin', 'admin123');
  await openMenu(page, '项目管理', '模板与规则');
  await expect(page.getByRole('heading', { name: '模板与规则' })).toBeVisible();
  await openMenu(page, 'AI 能力', 'MCP 与模型');
  await expect(page.getByText('MCP Streamable HTTP 外部大模型接入指南')).toBeVisible();

  console.log('=== WATCHED ISSUES ===', JSON.stringify(issues, null, 2));
  expect(issues, `发现页面或接口异常:\n${issues.join('\n')}`).toEqual([]);
});
