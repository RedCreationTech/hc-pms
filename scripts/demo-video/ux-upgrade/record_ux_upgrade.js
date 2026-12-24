const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://106.12.6.24:34269';
const DEMO_USER = process.env.DEMO_USER || 'admin';
const DEMO_PWD = process.env.DEMO_PWD || 'admin123';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-ux-upgrade');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));
const SCENE_MAP = Object.fromEntries(STORYBOARD.scenes.map((s) => [s.id, s]));

const OVERLAY_CSS = `
  #ux-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #ux-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 16px; border-radius: 999px;
    white-space: nowrap; max-width: 92vw;
    background: rgba(15, 23, 42, 0.92); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.32); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32); opacity: 0; transition: opacity .25s ease; }
  #ux-hud.on { opacity: 1; }
  #ux-hud .pill { padding: 2px 10px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(37, 99, 235, 0.38); color: #93c5fd; border: 1px solid rgba(96, 165, 250, 0.42); }
  #ux-hud .role { padding: 2px 10px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.38); }
  #ux-caption { position: absolute; left: 50%; bottom: 14px; transform: translateX(-50%);
    max-width: 88%; padding: 8px 20px 8px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.90); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.28);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.44);
    color: #f8fafc; font-size: 15px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #ux-caption.on { opacity: 1; visibility: visible; }
  #ux-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #ux-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.26), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.24), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .3s ease, visibility .3s ease; }
  #ux-card.on { opacity: 1; visibility: visible; }
  #ux-card .shell { width: min(920px, 88vw); padding: 44px 50px 40px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.88); border: 1px solid rgba(148, 163, 184, 0.26);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.62); }
  #ux-card .kicker { display: inline-block; padding: 5px 14px; border-radius: 999px; font-size: 13px; font-weight: 700;
    background: rgba(59, 130, 246, 0.28); border: 1px solid rgba(96, 165, 250, 0.44); color: #93c5fd; margin-bottom: 18px; }
  #ux-card .ttl { font-size: 38px; font-weight: 800; line-height: 1.25; margin-bottom: 12px; letter-spacing: -0.01em; }
  #ux-card .sub { font-size: 16.5px; color: #94a3b8; margin-bottom: 26px; }
  #ux-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 14px; }
  #ux-card li { display: flex; align-items: flex-start; gap: 12px; font-size: 16.5px; color: #e2e8f0; line-height: 1.5; }
  #ux-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

let currentHud = { pill: '', role: '', title: '', showHud: false };

async function ensureOverlay(page) {
  await page.evaluate(({ css, hud }) => {
    if (!document.getElementById('ux-root')) {
      const style = document.createElement('style');
      style.textContent = css;
      document.head.appendChild(style);
      const root = document.createElement('div');
      root.id = 'ux-root';
      root.innerHTML = `
        <div id="ux-hud">
          <span class="pill" id="ux-hud-pill"></span>
          <span class="role" id="ux-hud-role"></span>
          <span id="ux-hud-txt"></span>
        </div>
        <div id="ux-caption"><div class="bar"></div><div id="ux-cap-txt"></div></div>
        <div id="ux-card"><div class="shell">
          <div class="kicker" id="ux-card-kicker"></div>
          <div class="ttl" id="ux-card-ttl"></div>
          <div class="sub" id="ux-card-sub"></div>
          <ul id="ux-card-pts"></ul>
        </div></div>`;
      document.body.appendChild(root);
    }
    document.getElementById('ux-hud-pill').textContent = hud.pill;
    document.getElementById('ux-hud-role').textContent = hud.role;
    document.getElementById('ux-hud-txt').textContent = hud.title;
    document.getElementById('ux-hud').classList.toggle('on', !!hud.showHud);
  }, { css: OVERLAY_CSS, hud: currentHud });
}

async function setHud(page, scene, showHud = true) {
  currentHud = { pill: scene.badge || '', role: scene.role || '', title: scene.title || '', showHud };
  await ensureOverlay(page);
}

async function setCaption(page, text) {
  await ensureOverlay(page);
  await page.evaluate((t) => {
    const cap = document.getElementById('ux-caption');
    if (t) {
      document.getElementById('ux-cap-txt').textContent = t;
      cap.classList.add('on');
    } else {
      cap.classList.remove('on');
    }
  }, text || '');
}

async function showCard(page, scene) {
  await ensureOverlay(page);
  await page.evaluate((s) => {
    document.getElementById('ux-card-kicker').textContent = s.kicker || '';
    document.getElementById('ux-card-ttl').textContent = s.title || '';
    document.getElementById('ux-card-sub').textContent = s.subtitle || '';
    const ul = document.getElementById('ux-card-pts');
    ul.innerHTML = '';
    (s.bullets || []).forEach((b) => {
      const li = document.createElement('li');
      li.textContent = b;
      ul.appendChild(li);
    });
    document.getElementById('ux-caption').classList.remove('on');
    document.getElementById('ux-hud').classList.remove('on');
    document.getElementById('ux-card').classList.add('on');
  }, scene);
}

async function hideCard(page) {
  await ensureOverlay(page);
  await page.evaluate(() => document.getElementById('ux-card').classList.remove('on'));
}

function splitChunks(text, maxChars = 34) {
  const sents = text.split(/(?<=[。！？；])/).map((s) => s.trim()).filter(Boolean);
  const out = [];
  for (const s of sents) {
    if (s.length <= maxChars) out.push(s);
    else {
      const clauses = s.split(/(?<=[，、—])/).map((c) => c.trim()).filter(Boolean);
      let buf = '';
      for (const c of clauses) {
        if ((buf + c).length <= maxChars) buf += c;
        else { if (buf) out.push(buf); buf = c; }
      }
      if (buf) out.push(buf);
    }
  }
  return out;
}

async function openMenu(page, ...items) {
  for (let i = 0; i < items.length - 1; i++) {
    const title = page.locator('.ant-menu-submenu-title', { hasText: items[i] }).first();
    const isOpen = await title.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
    if (!isOpen) { await title.click(); await page.waitForTimeout(260); }
  }
  await page.locator('.ant-menu-item', { hasText: items[items.length - 1] }).first().click();
  await page.waitForTimeout(900);
  await ensureOverlay(page);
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

async function openEP08(page) {
  const drawer = page.locator('.ant-drawer').first();
  if (await drawer.isVisible().catch(() => false)) return drawer;
  await openMenu(page, '项目管理', '项目台账');
  const row = page.locator('table tbody tr', { hasText: 'HC-2026-EP08' }).first();
  const detailBtn = row.getByRole('button', { name: '详情' });
  if (await detailBtn.count()) {
    await detailBtn.click();
  } else {
    await page.getByRole('button', { name: /华能新能源二期/ }).first().click();
  }
  await drawer.waitFor({ state: 'visible', timeout: 15000 });
  await page.waitForTimeout(900);
  await ensureOverlay(page);
  return drawer;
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
  const timeline = { base_url: BASE_URL, scenes: [], issues };

  async function runScene(id, actionFn, tailPad = 600) {
    const sc = SCENE_MAP[id];
    const audioMs = DURATIONS[id] || 6000;
    const startMs = nowMs();
    timeline.scenes.push({ id, title: sc.title, text: sc.text, start_ms: startMs, audio_ms: audioMs });
    if (sc.kind === 'card') {
      await showCard(page, sc);
    } else {
      await hideCard(page);
      await setHud(page, sc, true);
    }
    const chunks = splitChunks(sc.text);
    const totalLen = chunks.reduce((a, b) => a + b.length, 0) || 1;
    let offset = 0;
    const timers = [];
    for (const ch of chunks) {
      const dur = Math.round((ch.length / totalLen) * audioMs);
      timers.push(setTimeout(() => { setCaption(page, ch).catch(() => {}); }, offset));
      offset += dur;
    }
    await setCaption(page, chunks[0]);
    if (actionFn) await actionFn();
    const wait = audioMs + tailPad - (nowMs() - startMs);
    if (wait > 0) await page.waitForTimeout(wait);
    timers.forEach(clearTimeout);
    await setCaption(page, '');
    await page.waitForTimeout(220);
  }

  // Login first behind opening card
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await runScene('u01-intro', async () => {
    await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill(DEMO_USER);
    await page.locator('input[type="password"]').first().fill(DEMO_PWD);
    await page.getByRole('button', { name: /登\s*录/ }).click();
    await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 15000 });
    await page.waitForTimeout(600);
  });

  // 02 Dashboard trio charts
  await runScene('u02-dashboard', async () => {
    await openMenu(page, '项目管理', '项目驾驶舱');
    await page.waitForTimeout(2000);
    await scrollMain(page, 380);
    await page.waitForTimeout(3500);
    await scrollMain(page, 680);
  });

  // 03 Portfolio 3 tabs
  await runScene('u03-portfolio', async () => {
    await openMenu(page, '项目管理', '项目组合看板');
    await scrollMain(page, 0);
    await page.waitForTimeout(3200);
    await scrollMain(page, 360);
    await page.waitForTimeout(2500);
    await scrollMain(page, 0);
    await page.getByRole('tab', { name: '跨项目问题管理' }).click();
    await page.waitForTimeout(4200);
    await page.getByRole('tab', { name: '跨项目风险总览' }).click();
    await page.waitForTimeout(3500);
  });

  // 04 Targets KPI + 4-tab Todo
  await runScene('u04-targets-todo', async () => {
    await openMenu(page, '项目管理', '经营目标看板');
    await scrollMain(page, 0);
    await page.waitForTimeout(4800);
    await openMenu(page, '项目管理', '我的待办');
    await page.waitForTimeout(3000);
    await page.getByRole('tab', { name: /流程与审批/ }).click().catch(() => {});
    await page.waitForTimeout(2400);
    await page.getByRole('tab', { name: /升级与行动项/ }).click().catch(() => {});
    await page.waitForTimeout(2200);
    await page.getByRole('tab', { name: /全部待办/ }).click().catch(() => {});
  });

  // 05 Unified Project Header + Save-as-Template modal
  await runScene('u05-detail-header', async () => {
    const drawer = await openEP08(page);
    await scrollMain(page, 0);
    await page.waitForTimeout(4500);
    const saveTplBtn = drawer.getByRole('button', { name: /另存为模板/ });
    if (await saveTplBtn.count()) {
      await saveTplBtn.click();
      await page.waitForTimeout(3500);
      await page.keyboard.press('Escape');
      await page.waitForTimeout(600);
    }
  });

  // 06 Top-level PBS Panoramic Board + stage dots + test criteria modal
  await runScene('u06-pbs-board', async () => {
    const drawer = await openEP08(page);
    await drawer.getByRole('tab', { name: 'PBS全景看板' }).click();
    await page.waitForTimeout(3200);
    await drawer.getByRole('tab', { name: '齐套与采购' }).click();
    await page.waitForTimeout(3000);
    await drawer.getByRole('tab', { name: '装配与SIT/FAT' }).click();
    await page.waitForTimeout(2500);
    const detailBtn = drawer.getByRole('button', { name: /明细/ }).first();
    if (await detailBtn.count()) {
      await detailBtn.click();
      await page.waitForTimeout(3200);
      await page.keyboard.press('Escape');
      await page.waitForTimeout(400);
    }
  });

  // 07 WBS Tree batch checkbox toolbar
  await runScene('u07-wbs-batch', async () => {
    const drawer = await openEP08(page);
    await drawer.getByRole('tab', { name: '计划与执行' }).click();
    await page.waitForTimeout(2600);
    const boxes = drawer.locator('table tbody tr .ant-checkbox-input');
    const n = await boxes.count();
    if (n > 2) {
      await boxes.nth(1).click({ force: true }).catch(() => {});
      await page.waitForTimeout(400);
      await boxes.nth(2).click({ force: true }).catch(() => {});
      await page.waitForTimeout(3200);
      await boxes.nth(1).click({ force: true }).catch(() => {});
      await boxes.nth(2).click({ force: true }).catch(() => {});
    }
    await scrollMain(page, 260);
  });

  // 08 URS full-stage deviation matrix
  await runScene('u08-urs-matrix', async () => {
    const drawer = await openEP08(page);
    await drawer.getByRole('tab', { name: '需求与治理' }).click();
    await page.waitForTimeout(1000);
    await drawer.getByRole('tab', { name: 'URS与追踪' }).click();
    await page.waitForTimeout(900);
    await scrollMain(page, 0);
    const seg = drawer.getByText('全阶段偏差矩阵', { exact: true }).first();
    if (await seg.count()) {
      await seg.click();
      await page.waitForTimeout(4500);
    }
  });

  // 09 Split-pane Document Workbench + Risk Library Modal
  await runScene('u09-docs-risk', async () => {
    const drawer = await openEP08(page);
    await drawer.getByRole('tab', { name: '证据版本' }).click();
    await page.waitForTimeout(1500);
    await scrollMain(page, 0);
    const docHeading = drawer.getByText('交付包分栏', { exact: true }).first();
    if (await docHeading.count()) {
      await docHeading.click();
      await page.waitForTimeout(4500);
    }
    await drawer.getByRole('tab', { name: '风险与问题' }).click();
    await page.waitForTimeout(1200);
    const riskLibBtn = drawer.getByRole('button', { name: /典型风险/ }).first();
    if (await riskLibBtn.count()) {
      await riskLibBtn.click();
      await page.waitForTimeout(4500);
      await page.keyboard.press('Escape');
      await page.waitForTimeout(400);
    }
  });

  // 10 Finance 3-tab matrix
  await runScene('u10-finance-outro', async () => {
    const drawer = await openEP08(page);
    await drawer.getByRole('tab', { name: '项目费用' }).click();
    await page.waitForTimeout(1200);
    const matrix = drawer.getByText('四算全景与 10 项工业成本差异矩阵').first();
    await matrix.scrollIntoViewIfNeeded().catch(() => scrollMain(page, 700));
    await page.waitForTimeout(4000);
    await drawer.getByRole('tab', { name: '10 项工业成本差异矩阵' }).click().catch(() => {});
    await page.waitForTimeout(4000);
    await drawer.getByRole('tab', { name: '变更成本专表' }).click().catch(() => {});
    await page.waitForTimeout(3000);
  });

  const videoPath = await page.video().path();
  await context.close();
  await browser.close();

  timeline.raw_video = videoPath;
  timeline.total_ms = nowMs();
  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify(timeline, null, 2), 'utf8');
  console.log(`RECORDED: ${videoPath}`);
  console.log(`DURATION: ${(timeline.total_ms / 1000).toFixed(1)}s | SCENES: ${timeline.scenes.length}`);
  console.log(`RECORD_ISSUES: ${JSON.stringify(issues)}`);
}

run().catch((e) => {
  console.error(e);
  process.exit(1);
});
