const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const DEMO_PWD = 'Pms!2026';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-ai-charts');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));

const LINE_MAP = Object.fromEntries(STORYBOARD.lines.map((l) => [l.id, l.text]));
const CHAPTER_MAP = Object.fromEntries(STORYBOARD.chapters.map((c) => [c.n, c]));

const OVERLAY_CSS = `
  #ac-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #ac-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 16px; border-radius: 999px;
    white-space: nowrap; max-width: 92vw;
    background: rgba(15, 23, 42, 0.92); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.32); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32); opacity: 0; transition: opacity .25s ease; }
  #ac-hud.on { opacity: 1; }
  #ac-hud .pill { padding: 2px 10px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(37, 99, 235, 0.38); color: #93c5fd; border: 1px solid rgba(96, 165, 250, 0.42); }
  #ac-hud .role { padding: 2px 10px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.38); }
  #ac-caption { position: absolute; left: 50%; bottom: 16px; transform: translateX(-50%);
    max-width: 90%; padding: 9px 20px 9px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.92); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.28);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.44);
    color: #f8fafc; font-size: 15px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #ac-caption.on { opacity: 1; visibility: visible; }
  #ac-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #ac-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.24), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.22), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #ac-card.on { opacity: 1; visibility: visible; }
  #ac-card .shell { width: min(860px, 88vw); padding: 40px 46px 36px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.86); border: 1px solid rgba(148, 163, 184, 0.26);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.60); }
  #ac-card .badges { display: flex; align-items: center; justify-content: space-between; margin-bottom: 18px; gap: 12px; }
  #ac-card .tag { padding: 5px 14px; border-radius: 999px; font-size: 12.5px; font-weight: 700;
    background: rgba(59, 130, 246, 0.28); border: 1px solid rgba(96, 165, 250, 0.42); color: #93c5fd; }
  #ac-card .badge { padding: 5px 14px; border-radius: 999px; font-size: 12.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.22); border: 1px solid rgba(52, 211, 153, 0.38); color: #6ee7b7; }
  #ac-card .ttl { font-size: 30px; font-weight: 700; line-height: 1.3; margin-bottom: 10px; }
  #ac-card .sub { font-size: 15.5px; color: #94a3b8; margin-bottom: 24px; }
  #ac-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 13px; }
  #ac-card li { display: flex; align-items: flex-start; gap: 10px; font-size: 16px; color: #e2e8f0; line-height: 1.5; }
  #ac-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

let currentHud = null;

async function ensureOverlay(page) {
  await page.evaluate(({ css, hud }) => {
    if (!document.getElementById('ac-root')) {
      const style = document.createElement('style');
      style.textContent = css;
      document.head.appendChild(style);
      const root = document.createElement('div');
      root.id = 'ac-root';
      root.innerHTML = `
        <div id="ac-hud">
          <span class="pill" id="ac-hud-pill"></span>
          <span class="role" id="ac-hud-role"></span>
          <span id="ac-hud-txt"></span>
        </div>
        <div id="ac-caption"><div class="bar"></div><div id="ac-cap-txt"></div></div>
        <div id="ac-card"><div class="shell">
          <div class="badges"><span class="tag" id="ac-card-tag"></span><span class="badge" id="ac-card-role"></span></div>
          <div class="ttl" id="ac-card-ttl"></div>
          <div class="sub" id="ac-card-sub"></div>
          <ul id="ac-card-pts"></ul>
        </div></div>`;
      document.body.appendChild(root);
    }
    if (hud) {
      document.getElementById('ac-hud-pill').textContent = hud.pill;
      document.getElementById('ac-hud-role').textContent = hud.role;
      document.getElementById('ac-hud-txt').textContent = hud.title;
      document.getElementById('ac-hud').classList.toggle('on', !!hud.showHud);
    }
  }, { css: OVERLAY_CSS, hud: currentHud });
}

async function loginAs(page, username, password = DEMO_PWD) {
  await page.evaluate(() => { localStorage.clear(); sessionStorage.clear(); }).catch(() => {});
  await page.context().clearCookies();
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill(username);
  await page.locator('input[type="password"]').first().fill(password);
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(700);
  await ensureOverlay(page);
}

async function openMenu(page, ...items) {
  for (let i = 0; i < items.length - 1; i++) {
    const title = page.locator('.ant-menu-submenu-title', { hasText: items[i] }).first();
    const isOpen = await title.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
    if (!isOpen) { await title.click(); await page.waitForTimeout(250); }
  }
  await page.locator('.ant-menu-item', { hasText: items[items.length - 1] }).first().click();
  await page.waitForTimeout(800);
  await ensureOverlay(page);
}

async function sendPrompt(page, text) {
  const box = page.locator('textarea').first();
  await box.fill(text);
  await page.getByRole('button', { name: '发送' }).click();
  await page.waitForTimeout(1000);
}

async function run() {
  const rawDir = path.join(OUT_DIR, 'raw');
  fs.mkdirSync(rawDir, { recursive: true });
  for (const f of fs.readdirSync(rawDir)) {
    if (f.endsWith('.webm')) fs.unlinkSync(path.join(rawDir, f));
  }
  const headlessShell = '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';
  const launchOpts = { headless: true };
  if (fs.existsSync(headlessShell)) launchOpts.executablePath = headlessShell;
  const browser = await chromium.launch(launchOpts);
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    recordVideo: { dir: rawDir, size: { width: 1440, height: 900 } },
    locale: 'zh-CN',
  });
  const page = await context.newPage();
  const issues = [];
  page.on('pageerror', (e) => issues.push(`pageerror: ${e.message}`));
  page.on('console', (m) => {
    if (m.type() === 'error' && !m.text().includes('favicon.ico') && !m.text().includes('biz_type=charter')) {
      issues.push(`console.error: ${m.text()}`);
    }
  });
  page.on('response', (res) => {
    if (res.status() >= 400 && res.url().includes('/api/') && !res.url().includes('biz_type=charter')) {
      issues.push(`HTTP ${res.status()} ${res.url()}`);
    }
  });

  const t0 = Date.now();
  const nowMs = () => Date.now() - t0;
  const cues = [];
  const chapters = [];

  async function showChapterCard(n, roleBadge, holdMs = 2400) {
    const ch = CHAPTER_MAP[n];
    currentHud = { pill: `AI 助手升级 · ${ch.badge}`, role: roleBadge, title: ch.title, showHud: true };
    chapters.push({ n, badge: ch.badge, title: ch.title, start_ms: nowMs() });
    await ensureOverlay(page);
    await page.evaluate((c) => {
      document.getElementById('ac-card-tag').textContent = `第 ${String(c.n).padStart(2, '0')} 章 · ${c.badge}`;
      document.getElementById('ac-card-role').textContent = 'HC-PMS 管理层图表引擎';
      document.getElementById('ac-card-ttl').textContent = c.title;
      document.getElementById('ac-card-sub').textContent = c.subtitle;
      const ul = document.getElementById('ac-card-pts');
      ul.innerHTML = '';
      c.points.forEach((p) => { const li = document.createElement('li'); li.textContent = p; ul.appendChild(li); });
      document.getElementById('ac-caption').classList.remove('on');
      document.getElementById('ac-card').classList.add('on');
    }, ch);
    await page.waitForTimeout(holdMs);
    await page.evaluate(() => document.getElementById('ac-card').classList.remove('on'));
    await page.waitForTimeout(250);
  }

  async function speak(id, actionFn, tailPad = 350) {
    const text = LINE_MAP[id];
    const audioMs = DURATIONS[id] || 6000;
    const startMs = nowMs();
    cues.push({ id, text, start_ms: startMs, audio_ms: audioMs });
    await ensureOverlay(page);
    await page.evaluate((t) => {
      document.getElementById('ac-cap-txt').textContent = t;
      document.getElementById('ac-caption').classList.add('on');
    }, text);
    if (actionFn) await actionFn();
    const wait = audioMs + tailPad - (nowMs() - startMs);
    if (wait > 0) await page.waitForTimeout(wait);
    await ensureOverlay(page);
    await page.evaluate(() => document.getElementById('ac-caption').classList.remove('on'));
    await page.waitForTimeout(180);
  }

  // ── Ch01: boss_zhao 一句话生成管理层经营全景简报 ──
  await showChapterCard(1, '赵总 · 总经理（只读）', 2400);
  await speak('a01-1', async () => { await loginAs(page, 'boss_zhao'); });
  await speak('a01-2', async () => { await openMenu(page, 'AI 能力', 'AI 工作台'); });
  await speak('a01-3', async () => {
    await page.getByText('管理层经营全景简报').first().click();
    await page.locator('.ai-chart-card[data-chart-type="kpi"]').first().waitFor({ state: 'visible', timeout: 15000 });
    await page.waitForTimeout(1200);
    await page.locator('.ai-chart-card[data-chart-type="donut"]').first().scrollIntoViewIfNeeded();
  });
  await speak('a01-4', async () => {
    const donut = page.locator('.ai-chart-card[data-chart-type="donut"]').first();
    await donut.getByText('数据', { exact: true }).click();
    await page.waitForTimeout(1800);
    await donut.getByText('图表', { exact: true }).click();
    await page.waitForTimeout(1000);
    await page.locator('.ai-chart-card[data-chart-type="grouped-bar"]').first().scrollIntoViewIfNeeded();
  });

  // ── Ch02: 追问胶囊 -> 季度经营目标 gauge ──
  await showChapterCard(2, '赵总 · 总经理（只读）', 2200);
  await speak('a02-1', async () => {
    await page.locator('.ai-suggestions').first().scrollIntoViewIfNeeded();
  });
  await speak('a02-2', async () => {
    await page.locator('.ai-suggestions button', { hasText: '查看季度经营目标达成' }).first().click();
    await page.locator('.ai-chart-card[data-chart-type="gauge"]').first().waitFor({ state: 'visible', timeout: 15000 });
    await page.locator('.ai-chart-card[data-chart-type="gauge"]').first().scrollIntoViewIfNeeded();
  });
  await speak('a02-3', async () => { await page.waitForTimeout(1200); });

  // ── Ch03: 旗舰项目四算财务分析 ──
  await showChapterCard(3, '赵总 · 总经理（只读）', 2200);
  await speak('a03-1', async () => { await sendPrompt(page, '查看 HC-2026-EP08 财务四算'); });
  await speak('a03-2', async () => {
    await page.getByText(/关键财务指标/).first().scrollIntoViewIfNeeded().catch(() => {});
  });
  await speak('a03-3', async () => {
    const gb = page.getByText('四算费用分类横向对比（概/预/核/决）').first();
    await gb.scrollIntoViewIfNeeded().catch(() => {});
  });

  // ── Ch04: 工程交付与治理风险穿透 ──
  await showChapterCard(4, '赵总 · 总经理（只读）', 2200);
  await speak('a04-1', async () => { await sendPrompt(page, '查看 HC-2026-EP08 工程交付齐套与采购'); });
  await speak('a04-2', async () => {
    await page.getByText('采购追踪到货率（标红为已延期）').first().scrollIntoViewIfNeeded().catch(() => {});
  });
  await speak('a04-3', async () => {
    await sendPrompt(page, '查看 HC-2026-EP08 治理风险与关口');
    await page.getByText('G1–G8 关口检查通过率').first().scrollIntoViewIfNeeded().catch(() => {});
  });

  // ── Ch05: 高管只读写拦截 -> 项目经理二次确认 ──
  await showChapterCard(5, '权限隔离 · 受控写入', 2200);
  await speak('a05-1', async () => { await page.waitForTimeout(400); });
  await speak('a05-2', async () => {
    await sendPrompt(page, '为 HC-2026-EP08 登记风险：高管越权写入测试');
    await page.getByText(/缺少执行.*权限/).first().scrollIntoViewIfNeeded().catch(() => {});
  });
  await speak('a05-3', async () => {
    await loginAs(page, 'pm_zhang');
    await openMenu(page, 'AI 能力', 'AI 工作台');
    await sendPrompt(page, '为 HC-2026-EP08 登记风险：视频演示关键电机交期预警，概率4，影响4，措施锁定备选货源');
    await page.getByRole('button', { name: '确认执行' }).first().waitFor({ state: 'visible', timeout: 15000 });
    await page.waitForTimeout(1600);
    await page.getByRole('button', { name: '确认执行' }).first().click();
    await page.getByText('已确认执行').first().waitFor({ state: 'visible', timeout: 10000 });
  });

  // ── Ch06: admin 21项 MCP 与审计日志 ──
  await showChapterCard(6, '红创管理员 · MCP 与审计', 2200);
  await speak('a06-1', async () => { await loginAs(page, 'admin', 'admin123'); });
  await speak('a06-2', async () => {
    await openMenu(page, 'AI 能力', 'MCP 与模型');
    await page.getByRole('tab', { name: 'MCP 能力目录与调试' }).click();
    await page.waitForTimeout(700);
    await page.getByText('pms_executive_brief').first().scrollIntoViewIfNeeded().catch(() => {});
  });
  await speak('a06-3', async () => {
    await page.getByRole('tab', { name: '调用审计日志' }).click();
    await page.waitForTimeout(800);
  });
  await speak('a06-4', async () => {
    await page.evaluate(() => { document.getElementById('ac-card').classList.add('on'); });
  }, 800);

  const videoPath = await page.video().path();
  await context.close();
  await browser.close();

  const timeline = { raw_video: videoPath, total_ms: nowMs(), chapters, cues, issues };
  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify(timeline, null, 2), 'utf8');
  console.log(`RECORDED: ${videoPath}`);
  console.log(`DURATION: ${(timeline.total_ms / 1000).toFixed(1)}s | CHAPTERS: ${chapters.length} | CUES: ${cues.length}`);
  console.log(`RECORD_WATCHED_ISSUES: ${JSON.stringify(issues)}`);
}

run().catch((e) => {
  console.error(e);
  process.exit(1);
});
