const { test, expect } = require('playwright/test');
const { login } = require('./auth-helper');

// 补齐路由覆盖: office/bpm 的用户分组 / 监听器 / 表达式 / 设置四个管理页此前没有任何 spec 导航.
//
// 已知产品缺口 (本 spec 记录但不掩盖): bpm_admin.cljs 只在 module = "form" 时给表格装配
// 操作列, 其余模块既没有行内 "编辑/删除" 按钮, 也没有行选择; 且 on-delete 把模块名
// 硬编码成 "form". 所以这四个模块当前只有 "新增 + 查看 + 启用/停用状态展示",
// 改删只能走接口. 这里只断言真实存在的能力.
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
      const body = await (await created).json();
      expect(body.code, `新增${m.title}`).toBe(200);

      // 界面列表出现该行 (共享库分页, 用名称过滤).
      await expect(rows(page).filter({ hasText: name }).first()).toBeVisible({ timeout: 15000 });

      // 服务端确实落库: 走同一条后台列表接口按名称找.
      const module = m.path.split('/').pop();
      const token = await page.evaluate(() => localStorage.getItem('ruoyi_token'));
      const list = await (await page.request.get(`/api/business/bpm/${module}`, { headers: { Authorization: `Bearer ${token}` } })).json();
      const listRows = (list.data && list.data.rows) || [];
      expect(listRows.some(r => r.name === name), `服务端回读 ${module}`).toBe(true);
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