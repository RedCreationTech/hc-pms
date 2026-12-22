const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-full-walkthrough');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));

const LINE_MAP = Object.fromEntries(STORYBOARD.lines.map((l) => [l.id, l.text]));
const CHAPTER_MAP = Object.fromEntries(STORYBOARD.chapters.map((c) => [c.n, c]));

const OVERLAY_CSS = `
  #fg-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #fg-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 14px; border-radius: 999px;
    background: rgba(15, 23, 42, 0.85); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.25); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.28); opacity: 0; transition: opacity .25s ease; }
  #fg-hud.on { opacity: 1; }
  #fg-hud .pill { padding: 2px 8px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(59, 130, 246, 0.3); color: #93c5fd; }
  #fg-caption { position: absolute; left: 50%; bottom: 20px; transform: translateX(-50%);
    max-width: 82%; padding: 11px 22px 11px 18px; border-radius: 14px;
    display: flex; align-items: center; gap: 12px;
    background: rgba(10, 15, 28, 0.88); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.24);
    box-shadow: 0 16px 40px rgba(0, 0, 0, 0.42);
    color: #f8fafc; font-size: 17px; font-weight: 500; line-height: 1.5;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #fg-caption.on { opacity: 1; visibility: visible; }
  #fg-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #fg-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(59, 130, 246, 0.20), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.18), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #fg-card.on { opacity: 1; visibility: visible; }
  #fg-card .shell { width: min(820px, 86vw); padding: 40px 46px 34px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.80); border: 1px solid rgba(148, 163, 184, 0.22);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.58); }
  #fg-card .badges { display: flex; align-items: center; justify-content: space-between; margin-bottom: 18px; }
  #fg-card .tag { padding: 5px 13px; border-radius: 999px; font-size: 12.5px; font-weight: 700;
    background: rgba(59, 130, 246, 0.26); border: 1px solid rgba(96, 165, 250, 0.38); color: #93c5fd; }
  #fg-card .badge { padding: 5px 12px; border-radius: 999px; font-size: 12px; font-weight: 600;
    background: rgba(16, 185, 129, 0.18); border: 1px solid rgba(52, 211, 153, 0.32); color: #6ee7b7; }
  #fg-card .ttl { font-size: 34px; font-weight: 700; line-height: 1.25; margin-bottom: 10px; }
  #fg-card .sub { font-size: 16px; color: #94a3b8; margin-bottom: 24px; }
  #fg-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 12px; }
  #fg-card li { display: flex; align-items: flex-start; gap: 10px; font-size: 16px; color: #e2e8f0; line-height: 1.5; }
  #fg-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 8px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

async function ensureOverlay(page) {
  await page.evaluate((css) => {
    if (document.getElementById('fg-root')) return;
    const style = document.createElement('style');
    style.textContent = css;
    document.head.appendChild(style);
    const root = document.createElement('div');
    root.id = 'fg-root';
    root.innerHTML = `
      <div id="fg-hud"><span class="pill" id="fg-hud-pill"></span><span id="fg-hud-txt"></span></div>
      <div id="fg-caption"><div class="bar"></div><div id="fg-cap-txt"></div></div>
      <div id="fg-card"><div class="shell">
        <div class="badges"><span class="tag" id="fg-card-tag"></span><span class="badge">HC-PMS · COMPLETE GUIDE</span></div>
        <div class="ttl" id="fg-card-ttl"></div>
        <div class="sub" id="fg-card-sub"></div>
        <ul id="fg-card-pts"></ul>
      </div></div>`;
    document.body.appendChild(root);
  }, OVERLAY_CSS);
}

async function run() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const rawDir = path.join(OUT_DIR, 'raw');
  fs.mkdirSync(rawDir, { recursive: true });

  const launchOpts = { headless: true };
  const headlessShell = '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';
  if (fs.existsSync(headlessShell)) {
    launchOpts.executablePath = headlessShell;
  } else if (fs.existsSync('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome')) {
    launchOpts.channel = 'chrome';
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

  const showCaption = async (id, extraMs = 450) => {
    await ensureOverlay(page);
    const text = LINE_MAP[id];
    const dur = DURATIONS[id];
    const startMs = nowMs();
    await page.evaluate((txt) => {
      document.getElementById('fg-cap-txt').textContent = txt;
      document.getElementById('fg-caption').classList.add('on');
    }, text);
    timeline.cues.push({ id, text, start_ms: startMs, audio_ms: dur, end_ms: startMs + dur + extraMs });
    await page.waitForTimeout(dur + extraMs);
    await page.evaluate(() => document.getElementById('fg-caption')?.classList.remove('on'));
  };

  const showChapter = async (n, holdMs = 2400) => {
    await ensureOverlay(page);
    const ch = CHAPTER_MAP[n];
    timeline.chapters.push({ n, title: ch.title, start_ms: nowMs() });
    await page.evaluate((c) => {
      document.getElementById('fg-caption')?.classList.remove('on');
      document.getElementById('fg-card-tag').textContent = `CHAPTER 0${c.n} / 07`;
      document.getElementById('fg-card-ttl').textContent = c.title;
      document.getElementById('fg-card-sub').textContent = c.subtitle;
      const ul = document.getElementById('fg-card-pts');
      ul.innerHTML = c.points.map((p) => `<li>${p}</li>`).join('');
      document.getElementById('fg-hud-pill').textContent = `0${c.n}/07`;
      document.getElementById('fg-hud-txt').textContent = c.title;
      document.getElementById('fg-card').classList.add('on');
    }, ch);
    await page.waitForTimeout(holdMs);
    await page.evaluate(() => {
      document.getElementById('fg-card')?.classList.remove('on');
      document.getElementById('fg-hud')?.classList.add('on');
    });
    await page.waitForTimeout(300);
  };

  const gotoMenu = async (...items) => {
    for (let i = 0; i < items.length - 1; i++) {
      const grp = page.locator('.ant-menu-submenu-title', { hasText: items[i] }).first();
      const isOpen = await grp.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
      if (!isOpen) await grp.click();
      await page.waitForTimeout(250);
    }
    await page.locator('.ant-menu-item', { hasText: items[items.length - 1] }).first().click();
    await page.waitForTimeout(500);
  };

  // Pre-login
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(500);

  // Ch 1: 系统定位与工作台首页
  await showChapter(1);
  await showCaption('g01-open');
  await showCaption('g01-home');

  // Ch 2: 售前交接、模板中心与组合/经营看板
  await showChapter(2);
  const c2p = showCaption('g02-presales');
  await gotoMenu('项目管理', '售前资料交接');
  await page.waitForTimeout(4500);
  await gotoMenu('项目管理', '模板与规则');
  await c2p;

  const c2po = showCaption('g02-portfolio');
  await gotoMenu('项目管理', '项目组合看板');
  await page.waitForTimeout(5000);
  await gotoMenu('项目管理', '经营目标看板');
  await c2po;

  // Ch 3: 计划排程、CPM 关键路径与基线挣值
  await showChapter(3);
  const c3 = showCaption('g03-plan');
  await gotoMenu('项目管理', '项目台账');
  const pRow = page.locator('table tbody tr', { hasText: 'DEMO-SEED-04' }).first();
  await pRow.waitFor({ state: 'visible', timeout: 15000 });
  await pRow.getByRole('button', { name: '详情' }).first().click();
  await page.getByRole('tab', { name: '计划与执行' }).first().waitFor({ state: 'visible', timeout: 10000 });
  await page.getByRole('tab', { name: '计划与执行' }).first().click();
  await c3;

  // Ch 4: 项目治理、URS 追踪与 Gate 门禁
  await showChapter(4);
  const c4 = showCaption('g04-gov');
  await page.getByRole('tab', { name: '需求与治理' }).first().click();
  await page.waitForTimeout(3500);
  await page.getByRole('tab', { name: 'Gate评审' }).first().click().catch(() => {});
  await page.waitForTimeout(3500);
  await page.getByRole('tab', { name: '风险与问题' }).first().click().catch(() => {});
  await c4;

  // Ch 5: 离散装备交付、工时四算与收尾
  await showChapter(5);
  const c5 = showCaption('g05-delivery');
  await page.getByRole('tab', { name: '工程交付' }).first().click();
  await page.waitForTimeout(4500);
  await page.getByRole('tab', { name: '项目费用' }).first().click();
  await page.waitForTimeout(4500);
  await page.getByRole('tab', { name: '结项与移交' }).first().click();
  await c5;
  await page.locator('.ant-drawer-close:visible').first().click().catch(() => {});
  await page.waitForTimeout(400);

  // Ch 6: AI 工作台与 MCP 开放能力
  await showChapter(6);
  const c6a = showCaption('g06-ai');
  await gotoMenu('AI 能力', 'AI 工作台');
  await page.locator('textarea').first().fill('查看项目驾驶舱概览');
  await page.getByRole('button', { name: '发送' }).click();
  await page.locator('.ai-markdown-body table').first().waitFor({ state: 'visible', timeout: 15000 }).catch(() => {});
  await c6a;

  const c6m = showCaption('g06-mcp');
  await gotoMenu('AI 能力', 'MCP 与模型');
  await page.waitForTimeout(4500);
  await page.getByRole('tab', { name: '调用审计日志' }).click().catch(() => {});
  await c6m;

  // Ch 7: Flowable 办公流程、系统管理与运维监控
  await showChapter(7);
  const c7b = showCaption('g07-bpm');
  await gotoMenu('办公', '流程管理', '流程模型');
  await page.waitForTimeout(4500);
  await gotoMenu('办公', '请假申请');
  await c7b;

  const c7s = showCaption('g07-sys');
  await gotoMenu('系统管理', '角色管理');
  await page.waitForTimeout(4500);
  await gotoMenu('系统监控', 'Integrant 依赖');
  await c7s;

  timeline.total_ms = nowMs();
  const videoPath = await page.video().path();
  await context.close();
  await browser.close();

  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify({ ...timeline, raw_video: videoPath }, null, 2));
  console.log(`Recorded full guide video: ${videoPath} (${(timeline.total_ms / 1000).toFixed(1)}s)`);
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
