const { test, expect } = require('@playwright/test');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const DEMO_PWD = 'Pms!2026';

async function attachWatchers(page, tag) {
  const issues = [];
  page.on('pageerror', (err) => issues.push(`[${tag}] pageerror: ${err.message}`));
  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      const txt = msg.text();
      if (!txt.includes('favicon.ico') && !txt.includes('biz_type=charter')) {
        issues.push(`[${tag}] console.error: ${txt}`);
      }
    }
  });
  page.on('response', (res) => {
    const status = res.status();
    const url = res.url();
    if (status >= 400 && url.includes('/api/') && !url.includes('biz_type=charter')) {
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

async function openWorkbench(page) {
  const aiSub = page.locator('.ant-menu-submenu-title', { hasText: 'AI 能力' }).first();
  if (!(await aiSub.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false))) {
    await aiSub.click();
    await page.waitForTimeout(250);
  }
  await page.locator('.ant-menu-item', { hasText: 'AI 工作台' }).first().click();
  await expect(page.getByText('AI 自然语言工作台')).toBeVisible({ timeout: 10000 });
}

test('管理层视角 AI 图表引擎、追问穿透与 RBAC 写拦截验收', async ({ page }) => {
  test.setTimeout(180000);
  const issues = await attachWatchers(page, 'boss-ai-charts');

  await loginAs(page, 'boss_zhao');
  await openWorkbench(page);

  // 1. 一键生成管理层经营全景简报
  await page.getByText('管理层经营全景简报').first().click();
  await expect(page.locator('.ai-chart-card[data-chart-type="kpi"]').first()).toBeVisible({ timeout: 15000 });
  await expect(page.locator('.ai-chart-card[data-chart-type="donut"]').first()).toBeVisible({ timeout: 10000 });
  await expect(page.locator('.ai-chart-card[data-chart-type="hbar"]').first()).toBeVisible({ timeout: 10000 });
  await expect(page.locator('.ai-chart-card[data-chart-type="grouped-bar"]').first()).toBeVisible({ timeout: 10000 });

  // 验证 SVG 真实尺寸 > 0
  const svgBox = await page.locator('.ai-chart-card[data-chart-type="donut"] svg.ai-chart-svg').first().boundingBox();
  expect(svgBox && svgBox.width > 100 && svgBox.height > 100).toBeTruthy();

  // 2. 切换 图表 <-> 数据 视图
  const donutCard = page.locator('.ai-chart-card[data-chart-type="donut"]').first();
  await donutCard.getByText('数据', { exact: true }).click();
  await expect(donutCard.locator('table')).toBeVisible();
  await donutCard.getByText('图表', { exact: true }).click();
  await expect(donutCard.locator('svg.ai-chart-svg')).toBeVisible();

  // 3. 点击追问胶囊触发季度经营目标达成率 gauge 仪表图
  await page.locator('.ai-suggestions button', { hasText: '查看季度经营目标达成' }).first().click();
  await expect(page.locator('.ai-chart-card[data-chart-type="gauge"]').first()).toBeVisible({ timeout: 15000 });

  // 4. 财务四算对比分组柱状图
  const composer = page.locator('textarea').first();
  await composer.fill('查看 HC-2026-EP08 财务四算');
  await page.getByRole('button', { name: '发送' }).click();
  await expect(page.getByText('四算费用分类横向对比（概/预/核/决）').first()).toBeVisible({ timeout: 15000 });

  // 5. 工程交付六类采购与缺件下钻
  await composer.fill('查看 HC-2026-EP08 工程交付齐套与采购');
  await page.getByRole('button', { name: '发送' }).click();
  await expect(page.getByText('采购追踪到货率（标红为已延期）').first()).toBeVisible({ timeout: 15000 });

  // 6. 严格只读 RBAC 写拦截：高管不能登记风险，不出现确认执行按钮
  await composer.fill('为 HC-2026-EP08 登记风险：高管越权写入测试');
  await page.getByRole('button', { name: '发送' }).click();
  await expect(page.getByText(/缺少执行.*权限/).first()).toBeVisible({ timeout: 15000 });
  await expect(page.getByRole('button', { name: '确认执行' })).toHaveCount(0);

  expect(issues, `检测到运行时异常:\n${issues.join('\n')}`).toEqual([]);
});
