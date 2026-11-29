const { test, expect } = require('playwright/test');
const { login } = require('./auth-helper');

// 补齐路由覆盖: office/bpm 的用户分组 / 监听器 / 表达式 / 设置四个管理页此前没有任何 spec 导航.
//
// 原先这四页只有 "新增 + 查看", 没有行内改删 (操作列仅在 module = "form" 时装配,
// 且删除调用把模块名硬编码成 "form"). 现已改为按 cfg 的 :id 取主键, 有任一动作回调
// 就装配操作列, 下面覆盖真实的新增 -> 编辑 -> 删除闭环.
const serial = () => `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 5)}`;

const modules = [
  { path: '/office/bpm/user-group', title: '用户分组', nameLabel: '分组名称' },
  { path: '/office/bpm/listener', title: '流程监听器', nameLabel: '名称' },
  { path: '/office/bpm/expression', title: '流程表达式', nameLabel: '名称' },
  { path: '/office/bpm/settings', title: '流程设置', nameLabel: '设置名' }
];

const rows = page => page.locator('table tbody tr:not(.ant-table-measure-row)');

for (const m of modules) {
  test.describe(`${m.title}管理`, () => {
    test.beforeEach(async ({ page }) => {
      await login(page);
      await page.goto(m.path);
      await expect(page.getByRole('button', { name: /新\s*增/ }).first()).toBeVisible({ timeout: 10000 });
    });

    test(`${m.title} 列表渲染`, async ({ page }) => {
      await expect(page.getByRole('button', { name: /刷\s*新/ }).first()).toBeVisible();
      // 表头取自 admin-config 的列定义, 用于确认页面确实挂到了该模块.
      await expect(page.getByRole('columnheader', { name: 'ID', exact: true }).first()).toBeVisible();
      await expect(page.getByRole('columnheader', { name: m.nameLabel, exact: true }).first()).toBeVisible();
    });

    test(`${m.title} 新增后经接口回读一致`, async ({ page }) => {
      const tag = serial();
      const name = `E2E${m.title}${tag}`;
      await page.getByRole('button', { name: /新\s*增/ }).first().click();
      const dialog = page.getByRole('dialog').filter({ hasText: m.title }).last();
      await expect(dialog).toBeVisible();
      await dialog.getByLabel(m.nameLabel, { exact: true }).fill(name);
      const created = page.waitForResponse(r => r.url().includes('/api/business/bpm/') && r.request().method() === 'POST');
      await dialog.getByRole('button', { name: /确\s*定|OK/ }).click();
      const createdResp = await created;
      const body = await createdResp.json();
      expect(body.code, `新增${m.title}`).toBe(200);

      // 界面列表出现该行 (共享库分页, 用名称过滤).
      await expect(rows(page).filter({ hasText: name }).first()).toBeVisible({ timeout: 15000 });

      // 服务端确实落库: 走同一条后台列表接口按名称找.
      const module = m.path.split('/').pop();
      const token = await page.evaluate(() => localStorage.getItem('ruoyi_token'));
      const auth = { Authorization: `Bearer ${token}` };
      const listOnce = async () => ((await (await page.request.get(`/api/business/bpm/${module}`, { headers: auth })).json()).data || {}).rows || [];
      expect((await listOnce()).some(r => r.name === name), `服务端回读 ${module}`).toBe(true);

      // 编辑: 行内 "编辑" 打开同一弹窗并回填, 改名后列表与服务端同步.
      const renamed = `${name}-改`;
      const row = rows(page).filter({ hasText: name }).first();
      await row.getByRole('button', { name: /编\s*辑/ }).click();
      const editDialog = page.getByRole('dialog').filter({ hasText: m.title }).last();
      await expect(editDialog).toBeVisible();
      await expect(editDialog.getByLabel(m.nameLabel, { exact: true })).toHaveValue(name);
      await editDialog.getByLabel(m.nameLabel, { exact: true }).fill(renamed);
      const updated = page.waitForResponse(r => r.url().includes('/api/business/bpm/') && ['PUT', 'POST'].includes(r.request().method()) && r.url() !== createdResp.url());
      await editDialog.getByRole('button', { name: /确\s*定|OK/ }).click();
      expect((await (await updated).json()).code, `编辑${m.title}`).toBe(200);
      await expect(rows(page).filter({ hasText: renamed }).first()).toBeVisible({ timeout: 15000 });
      expect((await listOnce()).some(r => r.name === renamed), `服务端回读改名 ${module}`).toBe(true);

      // 删除: 行内 "删除" 经确认后从列表与服务端同时消失.
      await rows(page).filter({ hasText: renamed }).first().getByRole('button', { name: /删\s*除/ }).click();
      const confirmDel = page.getByRole('button', { name: /确\s*定|OK/ }).last();
      const deleted = page.waitForResponse(r => r.url().includes('/api/business/bpm/') && r.request().method() === 'DELETE');
      await confirmDel.click();
      expect((await (await deleted).status()), `删除${m.title}`).toBe(200);
      await expect(rows(page).filter({ hasText: renamed })).toHaveCount(0, { timeout: 15000 });
      expect((await listOnce()).some(r => r.name === renamed), `服务端确认删除 ${module}`).toBe(false);
    });
  });
}

test.describe('流程实例与任务管理只读页', () => {
  test('实例管理与任务管理页面可打开且渲染表格', async ({ page }) => {
    await login(page);
    for (const path of ['/office/bpm/instance-manager', '/office/bpm/task-manager']) {
      await page.goto(path);
      await expect(page.locator('table').first()).toBeVisible({ timeout: 10000 });
      await expect(page.locator('table th').first()).toBeVisible();
    }
  });
});