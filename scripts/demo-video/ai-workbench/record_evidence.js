const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3025';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/ai-workbench-demo');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));

const LINE_MAP = Object.fromEntries(STORYBOARD.lines.map((l) => [l.id, l.text]));
const CHAPTER_MAP = Object.fromEntries(STORYBOARD.chapters.map((c) => [c.n, c]));

const OVERLAY_CSS = `
  #ev-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #ev-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 14px; border-radius: 999px;
    background: rgba(15, 23, 42, 0.85); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.25); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.28); opacity: 0; transition: opacity .25s ease; }
  #ev-hud.on { opacity: 1; }
  #ev-hud .pill { padding: 2px 8px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(59, 130, 246, 0.3); color: #93c5fd; }
  #ev-spot { position: absolute; border-radius: 10px; opacity: 0;
    border: 2.5px solid #38bdf8;
    box-shadow: 0 0 0 5px rgba(56, 189, 248, 0.24), 0 12px 32px rgba(15, 23, 42, 0.25);
    transition: all .25s cubic-bezier(.22, 1, .36, 1); }
  #ev-spot.on { opacity: 1; }
  #ev-caption { position: absolute; left: 50%; bottom: 20px; transform: translateX(-50%);
    max-width: 82%; padding: 11px 22px 11px 18px; border-radius: 14px;
    display: flex; align-items: center; gap: 12px;
    background: rgba(10, 15, 28, 0.88); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.24);
    box-shadow: 0 16px 40px rgba(0, 0, 0, 0.42);
    color: #f8fafc; font-size: 17px; font-weight: 500; line-height: 1.5;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #ev-caption.on { opacity: 1; visibility: visible; }
  #ev-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #ev-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(59, 130, 246, 0.20), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.18), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #ev-card.on { opacity: 1; visibility: visible; }
  #ev-card .shell { width: min(820px, 86vw); padding: 40px 46px 34px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.80); border: 1px solid rgba(148, 163, 184, 0.22);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.58); }
  #ev-card .badges { display: flex; align-items: center; justify-content: space-between; margin-bottom: 18px; }
  #ev-card .tag { padding: 5px 13px; border-radius: 999px; font-size: 12.5px; font-weight: 700;
    background: rgba(59, 130, 246, 0.26); border: 1px solid rgba(96, 165, 250, 0.38); color: #93c5fd; }
  #ev-card .badge { padding: 5px 12px; border-radius: 999px; font-size: 12px; font-weight: 600;
    background: rgba(16, 185, 129, 0.18); border: 1px solid rgba(52, 211, 153, 0.32); color: #6ee7b7; }
  #ev-card .ttl { font-size: 36px; font-weight: 700; line-height: 1.25; margin-bottom: 10px; }
  #ev-card .sub { font-size: 16px; color: #94a3b8; margin-bottom: 24px; }
  #ev-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 12px; }
  #ev-card li { display: flex; align-items: flex-start; gap: 10px; font-size: 16px; color: #e2e8f0; line-height: 1.5; }
  #ev-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 8px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

async function ensureOverlay(page) {
  await page.evaluate((css) => {
    if (document.getElementById('ev-root')) return;
    const style = document.createElement('style');
    style.textContent = css;
    document.head.appendChild(style);
    const root = document.createElement('div');
    root.id = 'ev-root';
    root.innerHTML = `
      <div id="ev-hud"><span class="pill" id="ev-hud-pill"></span><span id="ev-hud-txt"></span></div>
      <div id="ev-spot"></div>
      <div id="ev-caption"><div class="bar"></div><div id="ev-cap-txt"></div></div>
      <div id="ev-card"><div class="shell">
        <div class="badges"><span class="tag" id="ev-card-tag"></span><span class="badge">HC-PMS · AI EVIDENCE</span></div>
        <div class="ttl" id="ev-card-ttl"></div>
        <div class="sub" id="ev-card-sub"></div>
        <ul id="ev-card-pts"></ul>
      </div></div>`;
    document.body.appendChild(root);
  }, OVERLAY_CSS);
}

async function run() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const rawDir = path.join(OUT_DIR, 'raw');
  fs.mkdirSync(rawDir, { recursive: true });

  const launchOpts = { headless: true };
  if (fs.existsSync('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome')) {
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
      document.getElementById('ev-cap-txt').textContent = txt;
      document.getElementById('ev-caption').classList.add('on');
    }, text);
    timeline.cues.push({ id, text, start_ms: startMs, audio_ms: dur, end_ms: startMs + dur + extraMs });
    await page.waitForTimeout(dur + extraMs);
    await page.evaluate(() => document.getElementById('ev-caption')?.classList.remove('on'));
  };

  const showChapter = async (n, holdMs = 2800) => {
    await ensureOverlay(page);
    const ch = CHAPTER_MAP[n];
    timeline.chapters.push({ n, title: ch.title, start_ms: nowMs() });
    await page.evaluate((c) => {
      document.getElementById('ev-spot')?.classList.remove('on');
      document.getElementById('ev-caption')?.classList.remove('on');
      document.getElementById('ev-card-tag').textContent = `CHAPTER 0${c.n} / 04`;
      document.getElementById('ev-card-ttl').textContent = c.title;
      document.getElementById('ev-card-sub').textContent = c.subtitle;
      const ul = document.getElementById('ev-card-pts');
      ul.innerHTML = c.points.map((p) => `<li>${p}</li>`).join('');
      document.getElementById('ev-hud-pill').textContent = `0${c.n}/04`;
      document.getElementById('ev-hud-txt').textContent = c.title;
      document.getElementById('ev-card').classList.add('on');
    }, ch);
    await page.waitForTimeout(holdMs);
    await page.evaluate(() => {
      document.getElementById('ev-card')?.classList.remove('on');
      document.getElementById('ev-hud')?.classList.add('on');
    });
    await page.waitForTimeout(350);
  };

  const spot = async (locator) => {
    await ensureOverlay(page);
    try {
      const box = await locator.boundingBox({ timeout: 4000 });
      if (box) {
        await page.evaluate((b) => {
          const el = document.getElementById('ev-spot');
          el.style.left = `${Math.max(0, b.x - 6)}px`;
          el.style.top = `${Math.max(0, b.y - 6)}px`;
          el.style.width = `${b.width + 12}px`;
          el.style.height = `${b.height + 12}px`;
          el.classList.add('on');
        }, box);
      }
    } catch (_) {}
  };

  const clearSpot = async () => {
    await page.evaluate(() => document.getElementById('ev-spot')?.classList.remove('on'));
  };

  const gotoMenu = async (group, item) => {
    const grp = page.locator('.ant-menu-submenu-title', { hasText: group }).first();
    const isOpen = await grp.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
    if (!isOpen) await grp.click();
    await page.waitForTimeout(300);
    await page.locator('.ant-menu-item', { hasText: item }).first().click();
    await page.waitForTimeout(500);
  };

  // Pre-login cleanly before Chapter 1 card
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(500);

  // ── Chapter 01 ───────────────────────────────────────────────────────
  await showChapter(1, 2600);
  await showCaption('ch01-open');
  await gotoMenu('AI 能力', 'MCP 与模型');
  await page.getByText('MCP Streamable HTTP 外部大模型接入指南').waitFor({ state: 'visible', timeout: 10000 });
  const guideCard = page.locator('.ant-card', { hasText: 'MCP Streamable HTTP 外部大模型接入指南' }).first();
  await spot(guideCard);
  const c1Guide = showCaption('ch01-guide', 500);
  await page.waitForTimeout(1800);
  await guideCard.getByRole('button', { name: 'Cursor' }).click();
  await page.waitForTimeout(1500);
  await guideCard.getByRole('button', { name: 'Claude Desktop' }).click();
  await page.waitForTimeout(1500);
  await guideCard.getByRole('button', { name: 'OpenCode' }).click();
  await c1Guide;
  await clearSpot();

  await page.getByRole('tab', { name: '大模型配置' }).click();
  await page.getByRole('cell', { name: /内置自然语言引擎/ }).first().waitFor({ state: 'visible', timeout: 10000 });
  // Create temporary masked OpenAI provider to showcase masking (kept non-active)
  await page.getByRole('button', { name: '新增模型配置' }).click();
  const pModal = page.getByRole('dialog', { name: '新增大模型配置' });
  await pModal.waitFor({ state: 'visible' });
  await pModal.getByLabel('配置名称').fill('DeepSeek V3 (演示备用)');
  await pModal.getByLabel('API Base URL').fill('https://api.deepseek.com/v1');
  await pModal.getByLabel('API Key').fill('sk-demo1234567890abcd');
  await pModal.getByLabel('模型名称（model）').fill('deepseek-chat');
  await pModal.getByRole('button', { name: /^(确 ?定|OK)$/ }).click();
  await pModal.waitFor({ state: 'hidden', timeout: 10000 });
  await page.locator('table tbody tr', { hasText: 'sk-d****abcd' }).first().waitFor({ state: 'visible' });
  await spot(page.locator('table tbody tr', { hasText: 'DeepSeek V3' }).first());
  await page.screenshot({ path: path.join(OUT_DIR, '01-mcp-and-providers.png') });
  await showCaption('ch01-provider');
  await clearSpot();

  // ── Chapter 02 ───────────────────────────────────────────────────────
  await showChapter(2, 2400);
  await page.getByRole('tab', { name: 'MCP 能力目录与调试' }).click();
  await page.locator('table tbody tr', { hasText: 'pms_dashboard' }).first().waitFor({ state: 'visible' });
  await spot(page.locator('.ant-table-wrapper:visible').first());
  await showCaption('ch02-open');
  await clearSpot();

  const dashRow = page.locator('table tbody tr', { hasText: 'pms_dashboard' }).first();
  await dashRow.getByRole('button', { name: '试运行' }).click();
  const dbgModal = page.getByRole('dialog', { name: /试运行 MCP 工具/ });
  await dbgModal.waitFor({ state: 'visible' });
  await dbgModal.getByRole('button', { name: /执\s*行/ }).click();
  await dbgModal.locator('pre').waitFor({ state: 'visible', timeout: 10000 });
  await spot(dbgModal.locator('pre'));
  await showCaption('ch02-debug');
  await clearSpot();
  await dbgModal.getByRole('button', { name: /取 ?消|Cancel/ }).click();
  await dbgModal.waitFor({ state: 'hidden' });

  // ── Chapter 03 ───────────────────────────────────────────────────────
  await showChapter(3, 2400);
  await gotoMenu('AI 能力', 'AI 工作台');
  await page.locator('.ant-card', { hasText: 'AI 自然语言工作台' }).first().waitFor({ state: 'visible', timeout: 10000 });
  const c3Open = showCaption('ch03-open', 500);
  await page.waitForTimeout(1600);
  await page.getByRole('button', { name: /可用能力/ }).click();
  await page.locator('.ant-drawer-title', { hasText: /可用 MCP 工具能力/ }).first().waitFor({ state: 'visible' });
  await page.waitForTimeout(2600);
  await page.locator('.ant-drawer-close:visible').first().click();
  await c3Open;

  // Query 1: Dashboard
  const composer = page.locator('textarea').first();
  await composer.fill('查看项目驾驶舱概览');
  await page.getByRole('button', { name: '发送' }).click();
  await page.locator('.ai-markdown-body table').first().waitFor({ state: 'visible', timeout: 15000 });
  await page.locator('code', { hasText: 'pms_dashboard' }).first().click();
  await page.waitForTimeout(500);
  await spot(page.locator('.ai-markdown-body table').first());
  await page.screenshot({ path: path.join(OUT_DIR, '02-workbench-query-trace.png') });
  await showCaption('ch03-query');
  await clearSpot();

  // Query 2: Projects list
  await composer.fill('查询项目列表');
  await page.getByRole('button', { name: '发送' }).click();
  await page.locator('code', { hasText: 'pms_list_projects' }).first().waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(500);
  await showCaption('ch03-projects');

  // Write: Risk -> Pending confirmation card
  await composer.fill('为 DEMO-SEED-04 登记风险：进口伺服阀交期延期，概率4，影响5，措施启动备选供应商并每周例会跟进');
  await page.getByRole('button', { name: '发送' }).click();
  const confirmBtn = page.getByRole('button', { name: '确认执行' }).first();
  await confirmBtn.waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(500);
  await spot(confirmBtn);
  await page.screenshot({ path: path.join(OUT_DIR, '03-workbench-confirm-write.png') });
  await showCaption('ch03-write-card');
  await clearSpot();

  await confirmBtn.click();
  await page.getByText('已确认执行').first().waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(500);
  await showCaption('ch03-confirm');

  // ── Chapter 04 ───────────────────────────────────────────────────────
  await showChapter(4, 2400);
  await gotoMenu('项目管理', '项目台账');
  const pRow = page.locator('table tbody tr', { hasText: 'DEMO-SEED-04' }).first();
  await pRow.waitFor({ state: 'visible', timeout: 15000 });
  await showCaption('ch04-open', 350);
  await pRow.getByRole('button', { name: '详情' }).first().click();
  await page.waitForTimeout(800);
  const govTab = page.getByRole('tab', { name: '需求与治理' }).first();
  await govTab.waitFor({ state: 'visible', timeout: 10000 });
  await govTab.click();
  await page.waitForTimeout(600);
  const riskTab = page.getByRole('tab', { name: '风险与问题' }).first();
  await riskTab.waitFor({ state: 'visible', timeout: 10000 });
  await riskTab.click();
  await page.waitForTimeout(700);
  const riskRow = page.locator('table tbody tr', { hasText: '进口伺服阀交期延期' }).first();
  if (await riskRow.isVisible().catch(() => false)) {
    await riskRow.scrollIntoViewIfNeeded();
    await spot(riskRow);
  }
  await showCaption('ch04-risk-verify');
  await clearSpot();
  const drawerClose = page.locator('.ant-drawer-close:visible').first();
  if (await drawerClose.isVisible().catch(() => false)) {
    await drawerClose.click();
    await page.waitForTimeout(500);
  }

  await gotoMenu('AI 能力', 'MCP 与模型');
  await page.getByRole('tab', { name: '调用审计日志' }).click();
  await page.locator('table tbody tr', { hasText: 'pms_create_risk' }).first().waitFor({ state: 'visible', timeout: 15000 });
  await spot(page.locator('.ant-table-wrapper:visible').first());
  await page.screenshot({ path: path.join(OUT_DIR, '04-business-verify-and-audit.png') });
  await showCaption('ch04-audit');
  await clearSpot();
  await showCaption('ch04-outro', 900);

  timeline.total_ms = nowMs();
  const videoPath = await page.video().path();
  await context.close();
  await browser.close();

  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify({ ...timeline, raw_video: videoPath }, null, 2));
  console.log(`Recorded raw video: ${videoPath} (${(timeline.total_ms / 1000).toFixed(1)}s)`);
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
