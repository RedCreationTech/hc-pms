const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const DEMO_PWD = 'Pms!2026';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-role-training');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));

const LINE_MAP = Object.fromEntries(STORYBOARD.lines.map((l) => [l.id, l.text]));
const CHAPTER_MAP = Object.fromEntries(STORYBOARD.chapters.map((c) => [c.n, c]));

const OVERLAY_CSS = `
  #rg-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #rg-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 16px; border-radius: 999px;
    white-space: nowrap; max-width: 92vw;
    background: rgba(15, 23, 42, 0.90); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.30); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.30); opacity: 0; transition: opacity .25s ease; }
  #rg-hud.on { opacity: 1; }
  #rg-hud .pill { padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(59, 130, 246, 0.32); color: #93c5fd; }
  #rg-hud .role { padding: 2px 10px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.35); }
  #rg-caption { position: absolute; left: 50%; bottom: 16px; transform: translateX(-50%);
    max-width: 90%; padding: 9px 20px 9px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.90); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.25);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.42);
    color: #f8fafc; font-size: 15.5px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #rg-caption.on { opacity: 1; visibility: visible; }
  #rg-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #rg-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(59, 130, 246, 0.22), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.20), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #rg-card.on { opacity: 1; visibility: visible; }
  #rg-card .shell { width: min(860px, 88vw); padding: 40px 46px 36px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.84); border: 1px solid rgba(148, 163, 184, 0.24);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.58); }
  #rg-card .badges { display: flex; align-items: center; justify-content: space-between; margin-bottom: 18px; }
  #rg-card .tag { padding: 5px 13px; border-radius: 999px; font-size: 12.5px; font-weight: 700;
    background: rgba(59, 130, 246, 0.26); border: 1px solid rgba(96, 165, 250, 0.38); color: #93c5fd; }
  #rg-card .badge { padding: 5px 13px; border-radius: 999px; font-size: 12.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.20); border: 1px solid rgba(52, 211, 153, 0.35); color: #6ee7b7; }
  #rg-card .ttl { font-size: 32px; font-weight: 700; line-height: 1.28; margin-bottom: 10px; }
  #rg-card .sub { font-size: 16px; color: #94a3b8; margin-bottom: 24px; }
  #rg-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 13px; }
  #rg-card li { display: flex; align-items: flex-start; gap: 10px; font-size: 16.5px; color: #e2e8f0; line-height: 1.5; }
  #rg-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

async function ensureOverlay(page, hudState) {
  await page.evaluate(({ css, hud }) => {
    if (!document.getElementById('rg-root')) {
      const style = document.createElement('style');
      style.textContent = css;
      document.head.appendChild(style);
      const root = document.createElement('div');
      root.id = 'rg-root';
      root.innerHTML = `
        <div id="rg-hud">
          <span class="pill" id="rg-hud-pill"></span>
          <span class="role" id="rg-hud-role"></span>
          <span id="rg-hud-txt"></span>
        </div>
        <div id="rg-caption"><div class="bar"></div><div id="rg-cap-txt"></div></div>
        <div id="rg-card"><div class="shell">
          <div class="badges"><span class="tag" id="rg-card-tag"></span><span class="badge" id="rg-card-role"></span></div>
          <div class="ttl" id="rg-card-ttl"></div>
          <div class="sub" id="rg-card-sub"></div>
          <ul id="rg-card-pts"></ul>
        </div></div>`;
      document.body.appendChild(root);
    }
    if (hud) {
      document.getElementById('rg-hud-pill').textContent = hud.pill;
      document.getElementById('rg-hud-role').textContent = hud.role;
      document.getElementById('rg-hud-txt').textContent = hud.title;
      if (hud.showHud) document.getElementById('rg-hud')?.classList.add('on');
    }
  }, { css: OVERLAY_CSS, hud: hudState || null });
}

async function run() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const rawDir = path.join(OUT_DIR, 'raw');
  fs.mkdirSync(rawDir, { recursive: true });
  // 清理旧的 raw webm 避免混淆
  for (const f of fs.readdirSync(rawDir)) {
    if (f.endsWith('.webm')) fs.unlinkSync(path.join(rawDir, f));
  }

  const headlessShell = '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';
  const launchOpts = { headless: true };
  if (fs.existsSync(headlessShell)) {
    launchOpts.executablePath = headlessShell;
  } else {
    throw new Error('缺少无灰边 chrome-headless-shell: ' + headlessShell);
  }

  const browser = await chromium.launch(launchOpts);
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    recordVideo: { dir: rawDir, size: { width: 1440, height: 900 } },
    locale: 'zh-CN',
  });
  const page = await context.newPage();
  const t0 = Date.now();
  const nowMs = () => Date.now() - t0;
  const timeline = { chapters: [], cues: [] };

  let currentHud = null;

  const waitNarration = async (id, extraMs = 450) => {
    await ensureOverlay(page, currentHud);
    const text = LINE_MAP[id];
    const dur = DURATIONS[id];
    const startMs = nowMs();
    await page.evaluate((txt) => {
      document.getElementById('rg-cap-txt').textContent = txt;
      document.getElementById('rg-caption').classList.add('on');
    }, text);
    timeline.cues.push({ id, text, start_ms: startMs, audio_ms: dur, end_ms: startMs + dur + extraMs });
    await page.waitForTimeout(dur + extraMs);
    await page.evaluate(() => document.getElementById('rg-caption')?.classList.remove('on'));
  };

  const showChapter = async (n, holdMs = 1400) => {
    const ch = CHAPTER_MAP[n];
    currentHud = { pill: `0${ch.n}/08`, role: ch.role, title: ch.title, showHud: false };
    await ensureOverlay(page, currentHud);
    timeline.chapters.push({ n, role: ch.role, title: ch.title, start_ms: nowMs() });
    await page.evaluate((c) => {
      document.getElementById('rg-caption')?.classList.remove('on');
      document.getElementById('rg-card-tag').textContent = `CHAPTER 0${c.n} / 08`;
      document.getElementById('rg-card-role').textContent = `当前视角：${c.role}`;
      document.getElementById('rg-card-ttl').textContent = c.title;
      document.getElementById('rg-card-sub').textContent = c.subtitle;
      document.getElementById('rg-card-pts').innerHTML = c.points.map((p) => `<li>${p}</li>`).join('');
      document.getElementById('rg-card').classList.add('on');
    }, ch);
    await page.waitForTimeout(holdMs);
  };

  const hideCard = async () => {
    if (currentHud) currentHud.showHud = true;
    await ensureOverlay(page, currentHud);
    await page.evaluate(() => {
      document.getElementById('rg-card')?.classList.remove('on');
      document.getElementById('rg-hud')?.classList.add('on');
    });
    await page.waitForTimeout(300);
  };

  const switchUser = async (username, password = DEMO_PWD) => {
    await page.evaluate(() => {
      localStorage.clear();
      sessionStorage.clear();
    });
    await page.context().clearCookies();
    await page.goto(BASE_URL, { waitUntil: 'networkidle' });
    await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill(username);
    await page.locator('input[type="password"]').first().fill(password);
    await page.getByRole('button', { name: /登\s*录/ }).click();
    await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
    await page.waitForTimeout(600);
    await ensureOverlay(page, currentHud);
  };

  const openMenu = async (...items) => {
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
    await page.waitForTimeout(700);
  };

  // ── 01 全景泳道开篇 ──
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await showChapter(1, 1000);
  await waitNarration('r01-1');
  await waitNarration('r01-2');

  // ── 02 售前方案 · 吴工 ──
  await showChapter(2, 1800);
  await switchUser('presales_wu');
  await openMenu('项目管理', '售前资料交接');
  await hideCard();
  await waitNarration('r02-1');

  await page.locator('.ant-select').first().click();
  await page.waitForTimeout(300);
  await page.locator('.ant-select-item-option', { hasText: 'HC-2026-PS09' }).first().click();
  await page.waitForTimeout(600);
  await waitNarration('r02-2');

  await page.getByRole('button', { name: '补交资料' }).first().click();
  const editModal = page.getByRole('dialog', { name: '维护交接资料' });
  await editModal.waitFor({ state: 'visible', timeout: 8000 });
  for (const nm of ['客户厂房布局图', '工艺参数确认表']) {
    const inp = editModal.locator('label.ant-checkbox-wrapper', { hasText: nm }).locator('input[type="checkbox"]').first();
    if (!(await inp.isChecked())) {
      await editModal.locator('label.ant-checkbox-wrapper', { hasText: nm }).first().click();
      await page.waitForTimeout(250);
    }
  }
  await page.waitForTimeout(350);
  await editModal.getByRole('button', { name: /保\s*存/ }).click();
  await editModal.waitFor({ state: 'hidden', timeout: 8000 });
  await page.waitForTimeout(500);
  await waitNarration('r02-3');

  await page.getByRole('button', { name: '提交评审' }).first().click();
  const subModal = page.getByRole('dialog', { name: '提交交接评审' });
  await subModal.waitFor({ state: 'visible', timeout: 8000 });
  await subModal.locator('.ant-select').first().click();
  await page.locator('.ant-select-item-option', { hasText: 'qa_li' }).first().click();
  await subModal.locator('textarea').fill('四项必交资料已补齐并绑定文档版本，提请李总监审核');
  await subModal.getByRole('button', { name: /提\s*交/ }).click();
  await subModal.waitFor({ state: 'hidden', timeout: 8000 });
  await page.waitForTimeout(500);
  await waitNarration('r02-4');

  // ── 03 项目经理 · 张工 ──
  await showChapter(3, 1800);
  await switchUser('pm_zhang');
  await openMenu('项目管理', '项目驾驶舱');
  await hideCard();
  await waitNarration('r03-1');

  await openMenu('项目管理', '项目台账');
  await page.getByRole('button', { name: '华能新能源二期全自动双行星制浆整线项目' }).first().click();
  const drawer = page.locator('.ant-drawer').first();
  await drawer.waitFor({ state: 'visible', timeout: 10000 });
  await page.waitForTimeout(600);
  await waitNarration('r03-2');

  await drawer.getByRole('tab', { name: '计划与执行' }).click();
  await page.waitForTimeout(900);
  await drawer.getByRole('tab', { name: '需求与治理' }).click();
  await page.waitForTimeout(900);
  await waitNarration('r03-3');

  await drawer.getByRole('tab', { name: '工程交付' }).click();
  await page.waitForTimeout(900);
  await waitNarration('r03-4');

  await drawer.getByRole('button', { name: '返回项目台账' }).click();
  await page.waitForTimeout(400);
  await openMenu('AI 能力', 'AI 工作台');
  await page.locator('textarea').first().fill('查看项目驾驶舱概览');
  await page.getByRole('button', { name: '发送' }).click();
  await page.locator('.ai-markdown-body table').first().waitFor({ state: 'visible', timeout: 15000 }).catch(() => {});
  await page.waitForTimeout(500);
  await waitNarration('r03-5');

  // ── 04 工程执行 · 王工 ──
  await showChapter(4, 1800);
  await switchUser('eng_wang');
  await openMenu('项目管理', '我的待办');
  await hideCard();
  await waitNarration('r04-1');

  await openMenu('项目管理', '项目台账');
  await page.getByRole('button', { name: '华能新能源二期全自动双行星制浆整线项目' }).first().click();
  const engDrawer = page.locator('.ant-drawer').first();
  await engDrawer.waitFor({ state: 'visible', timeout: 10000 });
  await engDrawer.getByRole('tab', { name: '项目费用' }).click();
  await page.waitForTimeout(600);
  await waitNarration('r04-2');

  await engDrawer.getByRole('tab', { name: '实际工时' }).click();
  await page.waitForTimeout(700);
  await waitNarration('r04-3');
  await engDrawer.getByRole('button', { name: '返回项目台账' }).click();

  // ── 05 质量评审 · 李总监 ──
  await showChapter(5, 1800);
  await switchUser('qa_li');
  await openMenu('项目管理', '我的待办');
  await hideCard();
  await waitNarration('r05-1');

  await openMenu('项目管理', '售前资料交接');
  await page.locator('.ant-select').first().click();
  await page.locator('.ant-select-item-option', { hasText: 'HC-2026-PS09' }).first().click();
  await page.waitForTimeout(700);
  await waitNarration('r05-2');

  await page.getByRole('button', { name: /批\s*准/ }).first().click();
  const appModal = page.getByRole('dialog', { name: '批准售前资料交接' });
  await appModal.waitFor({ state: 'visible', timeout: 8000 });
  await appModal.locator('textarea').fill('四项必交资料及受控文档核验通过，同意立项');
  await page.waitForTimeout(400);
  await appModal.getByRole('button', { name: '确认批准' }).click();
  await appModal.waitFor({ state: 'hidden', timeout: 8000 });
  await page.waitForTimeout(500);
  await waitNarration('r05-3');

  // ── 06 财务成本 · 陈经理 ──
  await showChapter(6, 1800);
  await switchUser('fin_chen');
  await openMenu('项目管理', '我的待办');
  await hideCard();
  await waitNarration('r06-1');

  await openMenu('项目管理', '项目台账');
  await page.getByRole('button', { name: '华能新能源二期全自动双行星制浆整线项目' }).first().click();
  const finDrawer = page.locator('.ant-drawer').first();
  await finDrawer.waitFor({ state: 'visible', timeout: 10000 });
  await finDrawer.getByRole('tab', { name: '项目费用' }).click();
  await page.waitForTimeout(800);
  await waitNarration('r06-2');

  await finDrawer.getByRole('tab', { name: '承诺与预算控制' }).click();
  await page.waitForTimeout(800);
  await waitNarration('r06-3');
  await finDrawer.getByRole('button', { name: '返回项目台账' }).click();

  await openMenu('项目管理', '经营目标看板');
  await page.waitForTimeout(900);
  await waitNarration('r06-4');

  // ── 07 企业高层 · 赵总 ──
  await showChapter(7, 1800);
  await switchUser('boss_zhao');
  await openMenu('项目管理', '项目驾驶舱');
  await hideCard();
  await waitNarration('r07-1');

  await openMenu('项目管理', '项目组合看板');
  await page.waitForTimeout(700);
  const epRow = page.locator('table tbody tr', { hasText: 'HC-2026-EP08' }).first();
  const expIcon = epRow.locator('.ant-table-row-expand-icon').first();
  if (await expIcon.count()) {
    await expIcon.click();
    await page.waitForTimeout(600);
  }
  await waitNarration('r07-2');

  await openMenu('项目管理', '全局检索');
  await page.locator('input[placeholder*="关键字"]').first().fill('华能');
  await page.getByRole('button', { name: /检\s*索/ }).first().click();
  await page.waitForTimeout(900);
  await waitNarration('r07-3');

  // ── 08 业务管理员 ──
  await showChapter(8, 1800);
  await switchUser('admin', 'admin123');
  await openMenu('项目管理', '模板与规则');
  await hideCard();
  await waitNarration('r08-1');

  await openMenu('AI 能力', 'MCP 与模型');
  await page.getByRole('tab', { name: '调用审计日志' }).click();
  await page.waitForTimeout(700);
  await waitNarration('r08-2');

  await openMenu('项目管理', '项目驾驶舱');
  await page.waitForTimeout(500);
  await waitNarration('r08-3');

  const rawVideoPath = await page.video().path();
  timeline.raw_video = rawVideoPath;
  await context.close();
  await browser.close();

  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify(timeline, null, 2), 'utf8');
  console.log(`Recorded raw video: ${rawVideoPath}`);
  console.log(`Timeline saved: ${path.join(OUT_DIR, 'timeline.json')} (${timeline.cues.length} cues)`);
}

run().catch((err) => {
  console.error('[record failed]', err);
  process.exit(1);
});
