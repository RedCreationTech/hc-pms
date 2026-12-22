const { test, expect } = require('@playwright/test');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';

const ALL_PATHS = [
  '/dashboard',
  // 项目管理 (12)
  '/pms/project',
  '/pms/dashboard',
  '/pms/config',
  '/pms/portfolio',
  '/pms/todo',
  '/pms/search',
  '/pms/targets',
  '/pms/reports',
  '/pms/external-interfaces',
  '/pms/platform',
  '/pms/notifications',
  '/pms/presales',
  // AI 能力 (2)
  '/ai/workbench',
  '/ai/mcp',
  // 办公 / BPM / OA / HRM / CRM (22)
  '/office/bpm/model',
  '/office/bpm/definition',
  '/office/bpm/instance',
  '/office/bpm/start',
  '/office/bpm/todo',
  '/office/bpm/done',
  '/office/bpm/copy',
  '/office/bpm/form',
  '/office/bpm/category',
  '/office/bpm/user-group',
  '/office/bpm/listener',
  '/office/bpm/expression',
  '/office/bpm/settings',
  '/office/bpm/instance-manager',
  '/office/bpm/task-manager',
  '/office/bpm/instance-ops',
  '/office/oa/leave',
  '/office/oa/reimburse',
  '/office/oa/calendar',
  '/office/oa/meeting',
  '/office/hrm/employee',
  '/office/crm/customer',
  '/office/report',
  // 系统管理 & 个人中心 (9)
  '/system/user',
  '/system/role',
  '/system/menu',
  '/system/dept',
  '/system/post',
  '/system/dict',
  '/system/config',
  '/system/notice',
  '/system/user/profile',
  // 系统监控 (9)
  '/monitor/operlog',
  '/monitor/logininfor',
  '/monitor/online',
  '/monitor/job',
  '/monitor/server',
  '/monitor/cache',
  '/monitor/datasource',
  '/monitor/integrant',
  '/monitor/swagger',
];

test('全系统 55+ 路由无报错、无白屏、无 500 巡检', async ({ page }) => {
  const pageErrors = [];
  const consoleErrors = [];
  const server500s = [];

  page.on('pageerror', (err) => pageErrors.push(`${page.url()}: ${err.message}`));
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      consoleErrors.push(`${page.url()}: ${msg.text()}`);
    }
  });
  page.on('response', (resp) => {
    if (resp.status() >= 500) {
      server500s.push(`${resp.status()} ${resp.url()}`);
    }
  });

  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });

  for (const p of ALL_PATHS) {
    await page.goto(`${BASE_URL}${p}`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(350);
    const bodyText = await page.locator('.ant-layout-content').innerText();
    expect(bodyText.trim().length, `Empty content on ${p}`).toBeGreaterThan(0);
    expect(bodyText, `Unmapped route on ${p}`).not.toContain('页面建设中');
    expect(bodyText, `Error boundary triggered on ${p}`).not.toContain('页面渲染出错');
  }

  expect(pageErrors, `Page errors: ${pageErrors.join('\n')}`).toEqual([]);
  expect(server500s, `HTTP 500s: ${server500s.join('\n')}`).toEqual([]);
  if (consoleErrors.length > 0) {
    console.log('Console errors observed:', consoleErrors);
  }
  expect(consoleErrors, `Console errors: ${consoleErrors.join('\n')}`).toEqual([]);
});
