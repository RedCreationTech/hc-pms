const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://localhost:3035';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-ppt-benchmark');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));

const LINE_MAP = Object.fromEntries(STORYBOARD.lines.map((l) => [l.id, l.text]));
const CHAPTER_MAP = Object.fromEntries(STORYBOARD.chapters.map((c) => [c.n, c]));

const OVERLAY_CSS = `
  #bm-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #bm-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 16px; border-radius: 999px;
    white-space: nowrap; max-width: 92vw;
    background: rgba(15, 23, 42, 0.92); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.32); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32); opacity: 0; transition: opacity .25s ease; }
  #bm-hud.on { opacity: 1; }
  #bm-hud .pill { padding: 2px 10px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(37, 99, 235, 0.36); color: #93c5fd; border: 1px solid rgba(96, 165, 250, 0.40); }
  #bm-hud .role { padding: 2px 10px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.38); }
  #bm-caption { position: absolute; left: 50%; bottom: 16px; transform: translateX(-50%);
    max-width: 90%; padding: 9px 20px 9px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.92); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.28);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.44);
    color: #f8fafc; font-size: 15px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #bm-caption.on { opacity: 1; visibility: visible; }
  #bm-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #bm-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.24), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.22), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #bm-card.on { opacity: 1; visibility: visible; }
  #bm-card .shell { width: min(880px, 88vw); padding: 40px 46px 36px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.86); border: 1px solid rgba(148, 163, 184, 0.26);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.60); }
  #bm-card .badges { display: flex; align-items: center; justify-content: space-between; margin-bottom: 18px; gap: 12px; }
  #bm-card .tag { padding: 5px 14px; border-radius: 999px; font-size: 12.5px; font-weight: 700;
    background: rgba(59, 130, 246, 0.28); border: 1px solid rgba(96, 165, 250, 0.42); color: #93c5fd; }
  #bm-card .badge { padding: 5px 14px; border-radius: 999px; font-size: 12.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.22); border: 1px solid rgba(52, 211, 153, 0.38); color: #6ee7b7; }
  #bm-card .ttl { font-size: 30px; font-weight: 700; line-height: 1.3; margin-bottom: 10px; }
  #bm-card .sub { font-size: 15.5px; color: #94a3b8; margin-bottom: 24px; }
  #bm-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 13px; }
  #bm-card li { display: flex; align-items: flex-start; gap: 10px; font-size: 16px; color: #e2e8f0; line-height: 1.5; }
  #bm-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

let currentHud = null;

async function ensureOverlay(page) {
  await page.evaluate(({ css, hud }) => {
    if (!document.getElementById('bm-root')) {
      const style = document.createElement('style');
      style.textContent = css;
      document.head.appendChild(style);
      const root = document.createElement('div');
      root.id = 'bm-root';
      root.innerHTML = `
        <div id="bm-hud">
          <span class="pill" id="bm-hud-pill"></span>
          <span class="role" id="bm-hud-role"></span>
          <span id="bm-hud-txt"></span>
        </div>
        <div id="bm-caption"><div class="bar"></div><div id="bm-cap-txt"></div></div>
        <div id="bm-card"><div class="shell">
          <div class="badges"><span class="tag" id="bm-card-tag"></span><span class="badge" id="bm-card-role"></span></div>
          <div class="ttl" id="bm-card-ttl"></div>
          <div class="sub" id="bm-card-sub"></div>
          <ul id="bm-card-pts"></ul>
        </div></div>`;
      document.body.appendChild(root);
    }
    if (hud) {
      document.getElementById('bm-hud-pill').textContent = hud.pill;
      document.getElementById('bm-hud-role').textContent = hud.role;
      document.getElementById('bm-hud-txt').textContent = hud.title;
      document.getElementById('bm-hud').classList.toggle('on', !!hud.showHud);
    }
  }, { css: OVERLAY_CSS, hud: currentHud });
}

async function openMenu(page, ...items) {
  for (let i = 0; i < items.length - 1; i++) {
    const title = page.locator('.ant-menu-submenu-title', { hasText: items[i] }).first();
    const isOpen = await title.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
    if (!isOpen) {
      await title.click();
      await page.waitForTimeout(260);
    }
  }
  await page.locator('.ant-menu-item', { hasText: items[items.length - 1] }).first().click();
  await page.waitForTimeout(900);
  await ensureOverlay(page);
}

async function openProject(page, namePart = '华能新能源二期') {
  const drawer = page.locator('.ant-drawer').first();
  if (await drawer.isVisible().catch(() => false)) {
    return drawer;
  }
  await openMenu(page, '项目管理', '项目台账');
  await page.getByRole('button', { name: new RegExp(namePart) }).first().click();
  await drawer.waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(900);
  await ensureOverlay(page);
  return drawer;
}

async function closeDrawer(page) {
  const drawer = page.locator('.ant-drawer').first();
  if (await drawer.isVisible().catch(() => false)) {
    await drawer.getByRole('button', { name: '返回项目台账' }).click();
    await drawer.waitFor({ state: 'hidden', timeout: 8000 }).catch(() => {});
    await page.waitForTimeout(350);
  }
}

function drawerOrPage(page, text) {
  return page.getByText(text).first();
}

async function scrollMain(page, y) {
  await page.evaluate((pos) => {
    const drawerBody = document.querySelector('.ant-drawer-body');
    if (drawerBody) drawerBody.scrollTo({ top: pos, behavior: 'smooth' });
    const main = document.querySelector('main');
    if (main) main.scrollTo({ top: pos, behavior: 'smooth' });
    window.scrollTo({ top: pos, behavior: 'smooth' });
  }, y);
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
    if (m.type() === 'error' && !m.text().includes('favicon.ico')) issues.push(`console.error: ${m.text()}`);
  });
  page.on('response', (res) => {
    if (res.status() >= 400 && res.url().includes('/api/')) issues.push(`HTTP ${res.status()} ${res.url()}`);
  });

  const t0 = Date.now();
  const nowMs = () => Date.now() - t0;
  const cues = [];
  const chapters = [];

  async function showChapterCard(n, holdMs = 2600) {
    const ch = CHAPTER_MAP[n];
    currentHud = { pill: `对标蓝图 ${ch.pages}`, role: ch.role, title: ch.title, showHud: true };
    chapters.push({ n, pages: ch.pages, role: ch.role, title: ch.title, start_ms: nowMs() });
    await ensureOverlay(page);
    await page.evaluate((c) => {
      document.getElementById('bm-card-tag').textContent = `第 ${String(c.n).padStart(2, '0')} 章 · 对标蓝图 ${c.pages}`;
      document.getElementById('bm-card-role').textContent = c.role;
      document.getElementById('bm-card-ttl').textContent = c.title;
      document.getElementById('bm-card-sub').textContent = c.subtitle;
      const ul = document.getElementById('bm-card-pts');
      ul.innerHTML = '';
      c.points.forEach((p) => { const li = document.createElement('li'); li.textContent = p; ul.appendChild(li); });
      document.getElementById('bm-caption').classList.remove('on');
      document.getElementById('bm-card').classList.add('on');
    }, ch);
    await page.waitForTimeout(holdMs);
    await page.evaluate(() => document.getElementById('bm-card').classList.remove('on'));
    await page.waitForTimeout(300);
  }

  async function speak(id, actionFn, tailPad = 350) {
    const text = LINE_MAP[id];
    const audioMs = DURATIONS[id] || 6000;
    const startMs = nowMs();
    cues.push({ id, text, start_ms: startMs, audio_ms: audioMs });
    await ensureOverlay(page);
    await page.evaluate((t) => {
      document.getElementById('bm-cap-txt').textContent = t;
      document.getElementById('bm-caption').classList.add('on');
    }, text);
    if (actionFn) {
      await actionFn();
    }
    const elapsed = nowMs() - startMs;
    const wait = audioMs + tailPad - elapsed;
    if (wait > 0) await page.waitForTimeout(wait);
    await ensureOverlay(page);
    await page.evaluate(() => document.getElementById('bm-caption').classList.remove('on'));
    await page.waitForTimeout(180);
  }

  // 登录 admin (全模块无阻断展示)
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(900);
  await ensureOverlay(page);

  // ── Ch01: P01–P05 蓝图全景 ──
  await showChapterCard(1, 2400);
  await speak('c01-1', async () => { await openMenu(page, '项目管理', '项目驾驶舱'); });
  await speak('c01-2', async () => { await scrollMain(page, 260); });
  await speak('c01-3', async () => { await openMenu(page, '项目管理', '项目组合看板'); });
  await speak('c01-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '过程看板' }).click();
    await page.waitForTimeout(700);
    await scrollMain(page, 0);
  });

  // ── Ch02: P10–P15 售前交接、三级 PBS 与 A06 ──
  await showChapterCard(2, 2400);
  await speak('c02-1', async () => {
    await closeDrawer(page);
    await openMenu(page, '项目管理', '售前资料交接');
  });
  await speak('c02-2', async () => { await scrollMain(page, 220); });
  await speak('c02-3', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '过程看板' }).click();
    await page.waitForTimeout(600);
    await drawer.getByText('主机单元', { exact: false }).first().click().catch(() => {});
    await page.waitForTimeout(600);
    await drawer.getByText('全部节点（整项目汇总）').click().catch(() => {});
  });
  await speak('c02-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(500);
    await drawer.getByRole('tab', { name: '订单匹配' }).click();
    await scrollMain(page, 220);
  });

  // ── Ch03: P16–P20, P25–P27 需求、计划、工勘与 G1/DQ 关口 ──
  await showChapterCard(3, 2400);
  await speak('c03-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '需求与治理' }).click();
    await page.waitForTimeout(600);
    await scrollMain(page, 0);
  });
  await speak('c03-2', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '计划与执行' }).click();
    await page.waitForTimeout(600);
    await scrollMain(page, 200);
  });
  await speak('c03-3', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '工勘与现场' }).click();
    await scrollMain(page, 220);
  });
  await speak('c03-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '过程看板' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '需求/DQ与关口' }).click();
    await scrollMain(page, 180);
  });

  // ── Ch04: P21–P24, P29–P35 预投、直发、D07采购与齐套缺件 ──
  await showChapterCard(4, 2400);
  await speak('c04-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '备料与BOM' }).click();
    await scrollMain(page, 180);
  });
  await speak('c04-2', async () => { await scrollMain(page, 520); });
  await speak('c04-3', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '直发申请' }).click();
    await page.waitForTimeout(450);
    await scrollMain(page, 240);
  });
  await speak('c04-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '采购追踪' }).click();
    await page.waitForTimeout(450);
    await scrollMain(page, 260);
  });
  await speak('c04-5', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '过程看板' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '齐套与采购' }).click();
    await scrollMain(page, 220);
  });

  // ── Ch05: P36–P40 装配与 SIT/FAT ──
  await showChapterCard(5, 2400);
  await speak('c05-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '装配交检' }).click();
    await scrollMain(page, 220);
  });
  await speak('c05-2', async () => { await scrollMain(page, 400); });
  await speak('c05-3', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '质量试验' }).click();
    await page.waitForTimeout(450);
    await scrollMain(page, 240);
  });
  await speak('c05-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '过程看板' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '装配与SIT/FAT' }).click();
    await scrollMain(page, 180);
  });

  // ── Ch06: P41–P49 发运、E06出口、G7交底与现场 ──
  await showChapterCard(6, 2400);
  await speak('c06-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '发运签收' }).click();
    await scrollMain(page, 220);
  });
  await speak('c06-2', async () => { await scrollMain(page, 380); });
  await speak('c06-3', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '国际出口' }).click();
    await page.waitForTimeout(450);
    await scrollMain(page, 240);
  });
  await speak('c06-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '过程看板' }).click();
    await page.waitForTimeout(450);
    await drawer.getByRole('tab', { name: '发运/出口与交底' }).click();
    await scrollMain(page, 220);
  });
  await speak('c06-5', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(400);
    await drawer.getByRole('tab', { name: '售后闭环' }).click();
    await scrollMain(page, 220);
  });

  // ── Ch07: P28, P50–P52 变更解冻、暂停取消与收尾 ──
  await showChapterCard(7, 2400);
  await speak('c07-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '工程交付' }).click();
    await page.waitForTimeout(400);
    await drawer.getByRole('tab', { name: '交期解冻' }).click();
    await scrollMain(page, 240);
  });
  await speak('c07-2', async () => { await scrollMain(page, 340); });
  await speak('c07-3', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '取消申请' }).click();
    await page.waitForTimeout(450);
    await scrollMain(page, 0);
  });
  await speak('c07-4', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '结项与移交' }).click();
    await page.waitForTimeout(550);
    await scrollMain(page, 180);
  });

  // ── Ch08: P53–P57 工时与四算成本 ──
  await showChapterCard(8, 2400);
  await speak('c08-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '实际工时' }).click();
    await page.waitForTimeout(550);
    await scrollMain(page, 0);
  });
  await speak('c08-2', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '项目费用' }).click();
    await page.waitForTimeout(600);
    await scrollMain(page, 0);
  });
  await speak('c08-3', async () => {
    const matrix = drawerOrPage(page, '四算全景与 10 项工业成本差异矩阵 (F08)');
    await matrix.scrollIntoViewIfNeeded().catch(() => scrollMain(page, 700));
    await page.getByRole('tab', { name: '10 项工业成本差异矩阵' }).click().catch(() => {});
  });
  await speak('c08-4', async () => {
    await page.getByRole('tab', { name: /四算全景/ }).click().catch(() => {});
    const margin = page.getByText('成本毛利看板').first();
    await margin.scrollIntoViewIfNeeded().catch(() => scrollMain(page, 1080));
  });

  // ── Ch09: P58–P60 文档、风险与 AI 工作台 ──
  await showChapterCard(9, 2400);
  await speak('c09-1', async () => {
    const drawer = await openProject(page);
    await drawer.getByRole('tab', { name: '需求与治理' }).click();
    await page.waitForTimeout(500);
    await drawer.getByRole('tab', { name: '证据版本' }).click().catch(() => {});
    await page.waitForTimeout(600);
    await scrollMain(page, 0);
  });
  await speak('c09-2', async () => {
    await closeDrawer(page);
    await openMenu(page, '项目管理', '我的待办');
  });
  await speak('c09-3', async () => {
    await openMenu(page, 'AI 能力', 'AI 工作台');
    const box = page.locator('textarea').first();
    await box.fill('查看项目驾驶舱概览');
    await page.getByRole('button', { name: '发送' }).click();
    await page.locator('.ai-markdown-body table').first().waitFor({ state: 'visible', timeout: 15000 }).catch(() => {});
    await page.waitForTimeout(800);
  });

  // ── Ch10: P06–P09, P61–P62 平台就绪与阶段二追赶计划 ──
  await showChapterCard(10, 2600);
  await speak('c10-1', async () => { await openMenu(page, '项目管理', '平台能力'); });
  await speak('c10-2', async () => { await scrollMain(page, 380); });
  await speak('c10-3', async () => { await openMenu(page, '项目管理', '外部接口配置'); });
  await speak('c10-4', async () => { await scrollMain(page, 240); });
  await speak('c10-5', async () => {
    await page.evaluate(() => {
      document.getElementById('bm-card').classList.add('on');
    });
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
