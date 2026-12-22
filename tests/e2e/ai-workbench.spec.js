const { test, expect } = require('@playwright/test');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3025';

test('AI 工作台与 MCP 管理完整闭环', async ({ page }) => {
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });

  // 1. 进入 MCP 与模型管理中心
  await page.locator('.ant-menu-submenu-title', { hasText: 'AI 能力' }).first().click();
  await page.locator('.ant-menu-item', { hasText: 'MCP 与模型' }).first().click();
  await expect(page.getByText('MCP Streamable HTTP 外部大模型接入指南')).toBeVisible();

  // 2. 切换接入模板 & 大模型配置页签
  await page.getByRole('button', { name: 'Cursor' }).click();
  await page.getByRole('tab', { name: '大模型配置' }).click();
  await expect(page.getByText('内置自然语言引擎')).toBeVisible();

  // 3. 在线试运行 MCP 工具
  await page.getByRole('tab', { name: 'MCP 能力目录与调试' }).click();
  const dashRow = page.locator('table tbody tr', { hasText: 'pms_dashboard' }).first();
  await expect(dashRow).toBeVisible();
  await dashRow.getByRole('button', { name: '试运行' }).click();
  const dbgModal = page.getByRole('dialog', { name: /试运行 MCP 工具/ });
  await dbgModal.getByRole('button', { name: /执\s*行/ }).click();
  await expect(dbgModal.locator('pre')).toBeVisible({ timeout: 10000 });
  await dbgModal.getByRole('button', { name: /取 ?消|Cancel/ }).click();

  // 4. AI 自然语言工作台查询 + 写操作二次确认
  await page.locator('.ant-menu-item', { hasText: 'AI 工作台' }).first().click();
  await expect(page.getByText('AI 自然语言工作台')).toBeVisible();
  const composer = page.locator('textarea').first();
  await composer.fill('查看项目驾驶舱概览');
  await page.getByRole('button', { name: '发送' }).click();
  await expect(page.locator('.ai-markdown-body table').first()).toBeVisible({ timeout: 15000 });

  await composer.fill('为 DEMO-SEED-04 登记风险：E2E验证轴承交期风险，概率4，影响4，措施提前锁货');
  await page.getByRole('button', { name: '发送' }).click();
  await expect(page.getByRole('button', { name: '确认执行' }).first()).toBeVisible({ timeout: 15000 });
  await page.getByRole('button', { name: '确认执行' }).first().click();
  await expect(page.getByText('已确认执行').first()).toBeVisible({ timeout: 15000 });

  // 5. 审计日志可回溯
  await page.locator('.ant-menu-item', { hasText: 'MCP 与模型' }).first().click();
  await page.getByRole('tab', { name: '调用审计日志' }).click();
  await expect(page.locator('table tbody tr', { hasText: 'pms_create_risk' }).first()).toBeVisible({ timeout: 15000 });
});
