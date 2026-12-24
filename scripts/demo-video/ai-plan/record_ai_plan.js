const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE_URL = process.env.BASE_URL || 'http://106.12.6.24:34269';
const PM_USER = 'pm_zhang';
const PM_PWD = 'Pms!2026';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-ai-plan-video');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));
const SCENE_MAP = Object.fromEntries(STORYBOARD.scenes.map((s) => [s.id, s]));

const OVERLAY_CSS = `
  #ap-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #ap-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 10px; padding: 5px 16px; border-radius: 999px;
    white-space: nowrap; max-width: 92vw;
    background: rgba(15, 23, 42, 0.92); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.32); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32); opacity: 0; transition: opacity .25s ease; }
  #ap-hud.on { opacity: 1; }
  #ap-hud .pill { padding: 2px 10px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(37, 99, 235, 0.38); color: #93c5fd; border: 1px solid rgba(96, 165, 250, 0.42); }
  #ap-hud .role { padding: 2px 10px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.38); }
  #ap-caption { position: absolute; left: 50%; bottom: 14px; transform: translateX(-50%);
    max-width: 88%; padding: 8px 20px 8px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.90); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.28);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.44);
    color: #f8fafc; font-size: 15px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #ap-caption.on { opacity: 1; visibility: visible; }
  #ap-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #ap-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.26), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.24), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .3s ease, visibility .3s ease; }
  #ap-card.on { opacity: 1; visibility: visible; }
  #ap-card .shell { width: min(920px, 88vw); padding: 44px 50px 40px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.88); border: 1px solid rgba(148, 163, 184, 0.26);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.62); }
  #ap-card .kicker { display: inline-block; padding: 5px 14px; border-radius: 999px; font-size: 13px; font-weight: 700;
    background: rgba(59, 130, 246, 0.28); border: 1px solid rgba(96, 165, 250, 0.44); color: #93c5fd; margin-bottom: 18px; }
  #ap-card .ttl { font-size: 38px; font-weight: 800; line-height: 1.25; margin-bottom: 12px; letter-spacing: -0.01em; }
  #ap-card .sub { font-size: 16.5px; color: #94a3b8; margin-bottom: 26px; }
  #ap-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 14px; }
  #ap-card li { display: flex; align-items: flex-start; gap: 12px; font-size: 16.5px; color: #e2e8f0; line-height: 1.5; }
  #ap-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

let currentHud = { pill: '', role: '', title: '', showHud: false };

async function ensureOverlay(page) {
  await page.evaluate(({ css, hud }) => {
    if (!document.getElementById('ap-root')) {
      const style = document.createElement('style');
      style.textContent = css;
      document.head.appendChild(style);
      const root = document.createElement('div');
      root.id = 'ap-root';
      root.innerHTML = `
        <div id="ap-hud">
          <span class="pill" id="ap-hud-pill"></span>
          <span class="role" id="ap-hud-role"></span>
          <span id="ap-hud-txt"></span>
        </div>
        <div id="ap-caption"><div class="bar"></div><div id="ap-cap-txt"></div></div>
        <div id="ap-card"><div class="shell">
          <div class="kicker" id="ap-card-kicker"></div>
          <div class="ttl" id="ap-card-ttl"></div>
          <div class="sub" id="ap-card-sub"></div>
          <ul id="ap-card-pts"></ul>
        </div></div>`;
      document.body.appendChild(root);
    }
    document.getElementById('ap-hud-pill').textContent = hud.pill;
    document.getElementById('ap-hud-role').textContent = hud.role;
    document.getElementById('ap-hud-txt').textContent = hud.title;
    document.getElementById('ap-hud').classList.toggle('on', !!hud.showHud);
  }, { css: OVERLAY_CSS, hud: currentHud });
}

async function setHud(page, pill, role, title, showHud = true) {
  currentHud = { pill, role, title, showHud };
  await ensureOverlay(page);
}

async function setCaption(page, text) {
  await ensureOverlay(page);
  await page.evaluate((t) => {
    const cap = document.getElementById('ap-caption');
    if (t) {
      document.getElementById('ap-cap-txt').textContent = t;
      cap.classList.add('on');
    } else {
      cap.classList.remove('on');
    }
  }, text || '');
}

async function showCard(page, scene) {
  await ensureOverlay(page);
  await page.evaluate((s) => {
    document.getElementById('ap-card-kicker').textContent = s.kicker || '';
    document.getElementById('ap-card-ttl').textContent = s.title || '';
    document.getElementById('ap-card-sub').textContent = s.subtitle || '';
    const ul = document.getElementById('ap-card-pts');
    ul.innerHTML = '';
    (s.bullets || []).forEach((b) => {
      const li = document.createElement('li');
      li.textContent = b;
      ul.appendChild(li);
    });
    document.getElementById('ap-caption').classList.remove('on');
    document.getElementById('ap-hud').classList.remove('on');
    document.getElementById('ap-card').classList.add('on');
  }, scene);
}

async function hideCard(page) {
  await ensureOverlay(page);
  await page.evaluate(() => document.getElementById('ap-card').classList.remove('on'));
}

function splitChunks(text, maxChars = 34) {
  const sents = text.split(/(?<=[。！？；])/).map((s) => s.trim()).filter(Boolean);
  const out = [];
  for (const s of sents) {
    if (s.length <= maxChars) {
      out.push(s);
    } else {
      const clauses = s.split(/(?<=[，、—])/).map((c) => c.trim()).filter(Boolean);
      let buf = '';
      for (const c of clauses) {
        if ((buf + c).length <= maxChars) buf += c;
        else {
          if (buf) out.push(buf);
          buf = c;
        }
      }
      if (buf) out.push(buf);
    }
  }
  return out;
}

function startRotatingCaptions(page, text, totalMs) {
  const chunks = splitChunks(text);
  const totalLen = chunks.reduce((a, b) => a + b.length, 0) || 1;
  const timers = [];
  let offset = 0;
  for (const chunk of chunks) {
    const dur = Math.round((chunk.length / totalLen) * totalMs);
    const delay = offset;
    timers.push(setTimeout(() => { setCaption(page, chunk).catch(() => {}); }, delay));
    offset += dur;
  }
  return () => timers.forEach((t) => clearTimeout(t));
}

async function loginAs(page, username, password = PM_PWD) {
  await page.evaluate(() => { localStorage.clear(); sessionStorage.clear(); }).catch(() => {});
  await page.context().clearCookies();
  await page.goto(BASE_URL, { waitUntil: 'networkidle' });
  await page.locator('input[placeholder*="用户名"], input[type="text"]').first().fill(username);
  await page.locator('input[type="password"]').first().fill(password);
  await page.getByRole('button', { name: /登\s*录/ }).click();
  await page.locator('.ant-layout-sider').waitFor({ state: 'visible', timeout: 20000 });
  await page.waitForTimeout(800);
  await ensureOverlay(page);
}

async function closeDrawerIfOpen(page) {
  const backBtn = page.getByRole('button', { name: '返回项目台账' }).first();
  if (await backBtn.isVisible().catch(() => false)) {
    await backBtn.click();
    await page.waitForTimeout(600);
  }
  const drawerClose = page.locator('.ant-drawer-close').first();
  if (await drawerClose.isVisible().catch(() => false)) {
    await drawerClose.click().catch(() => {});
    await page.waitForTimeout(500);
  }
}

async function openMenu(page, ...items) {
  await closeDrawerIfOpen(page);
  for (let i = 0; i < items.length - 1; i++) {
    const title = page.locator('.ant-menu-submenu-title', { hasText: items[i] }).first();
    const isOpen = await title.locator('..').evaluate((el) => el.classList.contains('ant-menu-submenu-open')).catch(() => false);
    if (!isOpen) { await title.click(); await page.waitForTimeout(300); }
  }
  await page.locator('.ant-menu-item', { hasText: items[items.length - 1] }).first().click();
  await page.waitForTimeout(900);
  await ensureOverlay(page);
}

async function ensureAi10Empty(page) {
  // Verify HC-2026-AI10 still starts empty on retake? Just logged passively.
}

async function openProjectPlanning(page, projectNo) {
  await closeDrawerIfOpen(page);
  const tableAlreadyVisible = await page.locator('table tbody tr.ant-table-row').first().isVisible().catch(() => false);
  if (!tableAlreadyVisible || !(await page.locator('.ant-menu-item-selected', { hasText: '项目台账' }).first().isVisible().catch(() => false))) {
    await openMenu(page, '项目管理', '项目台账');
  }
  await page.waitForSelector('table tbody tr.ant-table-row', { timeout: 15000 });
  let row = page.locator('table tbody tr.ant-table-row', { hasText: projectNo }).first();
  if (!(await row.isVisible().catch(() => false))) {
    const search = page.locator('input[placeholder*="编号"], input[placeholder*="搜索"], input[placeholder*="名称"]').first();
    if (await search.isVisible().catch(() => false)) {
      await search.fill(projectNo);
      const qBtn = page.getByRole('button', { name: /查\s*询|搜\s*索/ }).first();
      if (await qBtn.isVisible().catch(() => false)) await qBtn.click();
      else await search.press('Enter').catch(() => {});
      await page.waitForTimeout(800);
    }
    row = page.locator('table tbody tr.ant-table-row', { hasText: projectNo }).first();
  }
  await row.waitFor({ state: 'visible', timeout: 15000 });
  // Prefer clicking 详情/打开 button if present, else project link
  const link = row.locator('a, button', { hasText: new RegExp(`${projectNo}|详情|进入`) }).first();
  if (await link.isVisible().catch(() => false)) {
    await link.click();
  } else {
    await row.locator('td').first().click();
  }
  await page.getByRole('tab', { name: '计划与执行' }).waitFor({ state: 'visible', timeout: 15000 });
  await page.getByRole('tab', { name: '计划与执行' }).click();
  await page.waitForTimeout(900);
  await ensureOverlay(page);
}

async function run() {
  const rawDir = path.join(OUT_DIR, 'raw');
  const shotDir = path.join(OUT_DIR, 'shots');
  fs.mkdirSync(rawDir, { recursive: true });
  fs.mkdirSync(shotDir, { recursive: true });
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
  let aiDraftMeta = null;
  page.on('pageerror', (e) => issues.push(`pageerror: ${e.message}`));
  page.on('console', (m) => {
    if (m.type() === 'error' && !m.text().includes('favicon.ico')) {
      issues.push(`console.error: ${m.text()}`);
    }
  });
  page.on('response', async (res) => {
    if (res.url().includes('/planning/ai-draft') && res.request().method() === 'POST') {
      try {
        const j = await res.json();
        const d = j.data || j;
        aiDraftMeta = {
          status: res.status(),
          engine: d.engine,
          engine_type: d.engine_type,
          model: d.model,
          fallback: d.fallback,
          fallback_reason: d.fallback_reason,
          total_count: (d.summary_counts || {}).total_count,
          dep_count: (d.summary_counts || {}).dependency_count,
        };
        console.log('AI_DRAFT_LIVE_RESPONSE:', JSON.stringify(aiDraftMeta));
      } catch (_) {}
    }
    if (res.status() >= 400 && res.url().includes('/api/')) {
      issues.push(`HTTP ${res.status()} ${res.url()}`);
    }
  });

  const t0 = Date.now();
  const nowMs = () => Date.now() - t0;
  const scenesLog = [];

  async function waitUntilSceneEnd(startMs, targetMs) {
    const remain = targetMs - (nowMs() - startMs);
    if (remain > 0) await page.waitForTimeout(remain);
  }

  // Warm login BEFORE video intro card? No, show intro card immediately at t=0!
  await page.goto(BASE_URL, { waitUntil: 'domcontentloaded' });
  await ensureOverlay(page);

  // ── Scene 01: Intro Title Card ──
  {
    const sc = SCENE_MAP.s01_intro;
    const dur = DURATIONS.s01_intro;
    const startMs = nowMs();
    scenesLog.push({ id: sc.id, start_ms: startMs, audio_ms: dur, text: sc.text });
    await showCard(page, sc);
    await page.waitForTimeout(800);
    await page.screenshot({ path: path.join(shotDir, 's01_intro.png') });
    await waitUntilSceneEnd(startMs, dur + 500);
  }

  // ── Scene 02: 0→5 Level WBS Tree & Dual View (HC-2026-EP08) ──
  {
    const sc = SCENE_MAP.s02_tree;
    const dur = DURATIONS.s02_tree;
    const startMs = nowMs();
    scenesLog.push({ id: sc.id, start_ms: startMs, audio_ms: dur, text: sc.text });
    const stopCap = startRotatingCaptions(page, sc.text, dur);
    await hideCard(page);
    await setHud(page, sc.badge, '张明 · 项目经理', sc.title, true);

    await loginAs(page, PM_USER, PM_PWD);
    await openProjectPlanning(page, 'HC-2026-EP08');
    await page.waitForTimeout(1800);
    await page.screenshot({ path: path.join(shotDir, 's02_tree_default.png') });

    // Switch view to 阶段×结构视图
    const viewSel = page.locator('.ant-select', { hasText: '默认树状视图' }).first();
    if (await viewSel.isVisible().catch(() => false)) {
      await viewSel.click();
      await page.waitForTimeout(400);
      await page.locator('.ant-select-item-option', { hasText: '阶段×结构视图' }).first().click();
      await page.waitForTimeout(3200);
      // Back to 默认树状视图
      const viewSel2 = page.locator('.ant-select', { hasText: '阶段×结构视图' }).first();
      await viewSel2.click();
      await page.waitForTimeout(300);
      await page.locator('.ant-select-item-option', { hasText: '默认树状视图' }).first().click();
      await page.waitForTimeout(1400);
    }

    // Collapse to level 1 then expand all
    const expSel = page.locator('.ant-select', { hasText: '全部展开' }).first();
    if (await expSel.isVisible().catch(() => false)) {
      await expSel.click();
      await page.waitForTimeout(350);
      const opt1 = page.locator('.ant-select-item-option', { hasText: /1 级|展开到 1/ }).first();
      if (await opt1.isVisible().catch(() => false)) {
        await opt1.click();
        await page.waitForTimeout(2000);
        const expSel2 = page.locator('.ant-select', { hasText: /1 级|展开到 1/ }).first();
        await expSel2.click();
        await page.waitForTimeout(350);
        await page.locator('.ant-select-item-option', { hasText: '全部展开' }).first().click();
        await page.waitForTimeout(1200);
      }
    }

    // Click "+ 子项" on a summary row to show auto-suggested WBS code
    const addChildBtn = page.getByRole('button', { name: '+ 子项' }).first();
    if (await addChildBtn.isVisible().catch(() => false)) {
      await addChildBtn.click();
      await page.waitForTimeout(3200);
      await page.locator('.ant-modal-close, button:has-text("取消")').first().click().catch(() => {});
      await page.waitForTimeout(600);
    }

    await waitUntilSceneEnd(startMs, dur + 500);
    stopCap();
    await setCaption(page, '');
  }

  // ── Scene 03: 5-Level Template & Benchmark Clone ──
  {
    const sc = SCENE_MAP.s03_template_clone;
    const dur = DURATIONS.s03_template_clone;
    const startMs = nowMs();
    scenesLog.push({ id: sc.id, start_ms: startMs, audio_ms: dur, text: sc.text });
    const stopCap = startRotatingCaptions(page, sc.text, dur);
    await setHud(page, sc.badge, '张明 · 项目经理', sc.title, true);

    // Switch briefly to admin to show Template Blueprint (TPL-SHANGSHUI-LINE)
    await loginAs(page, 'admin', 'admin123');
    await openMenu(page, '项目管理', '模板与规则');
    await page.waitForTimeout(1600);
    const tplRow = page.getByText('TPL-SHANGSHUI-LINE').first();
    if (await tplRow.isVisible().catch(() => false)) {
      await tplRow.scrollIntoViewIfNeeded().catch(() => {});
      await page.waitForTimeout(2400);
    }

    // Back to pm_zhang for template-derived & cloned projects
    await loginAs(page, PM_USER, PM_PWD);
    await openProjectPlanning(page, 'HC-2026-TP12');
    await page.waitForTimeout(4200);
    await page.screenshot({ path: path.join(shotDir, 's03_template_derived.png') });

    // Open cloned project HC-2026-CL11 and peek at "复用标杆计划" modal
    await openProjectPlanning(page, 'HC-2026-CL11');
    await page.waitForTimeout(2000);
    const cloneBtn = page.getByRole('button', { name: '复用标杆计划' }).first();
    if (await cloneBtn.isVisible().catch(() => false)) {
      await cloneBtn.click();
      await page.waitForTimeout(3800);
      await page.locator('.ant-modal button:has-text("取消"), .ant-modal-close').first().click().catch(() => {});
      await page.waitForTimeout(1000);
    }

    await waitUntilSceneEnd(startMs, dur + 500);
    stopCap();
    await setCaption(page, '');
  }

  // ── Scene 04: CORE HIGHLIGHT — AI Progressive Visible Plan Growth (HC-2026-AI10) ──
  {
    const sc = SCENE_MAP.s04_ai_progressive;
    const dur = DURATIONS.s04_ai_progressive;
    const startMs = nowMs();
    scenesLog.push({ id: sc.id, start_ms: startMs, audio_ms: dur, text: sc.text });
    const stopCap = startRotatingCaptions(page, sc.text, dur);
    await setHud(page, sc.badge, 'DeepSeek V4.1 Flash · 实时生成', sc.title, true);

    await openProjectPlanning(page, 'HC-2026-AI10');
    await page.waitForTimeout(1500);

    // Click AI 智能制定计划
    const aiBtn = page.getByRole('button', { name: /AI 智能制定计划/ }).first();
    await aiBtn.waitFor({ state: 'visible', timeout: 15000 });
    await aiBtn.click();
    await page.locator('.ant-modal', { hasText: 'AI 智能制定项目计划' }).waitFor({ state: 'visible', timeout: 10000 });
    await page.waitForTimeout(1800);

    // Click 开始 AI 生成计划
    const genBtn = page.locator('.ant-modal button', { hasText: '开始 AI 生成计划' }).first();
    await genBtn.click();

    // Wait for progressive tree growth to begin (first row appears) and capture mid-growth frame!
    await page.locator('.ant-modal tbody tr').first().waitFor({ state: 'visible', timeout: 80000 });
    await page.waitForTimeout(2100);
    await page.screenshot({ path: path.join(shotDir, 's04_mid_growth.png') });

    // Wait for growth animation to finish (commit button appears)
    const commitBtn = page.locator('.ant-modal button', { hasText: /确认写入项目计划/ }).first();
    await commitBtn.waitFor({ state: 'visible', timeout: 30000 });
    await page.waitForTimeout(2600);
    await page.screenshot({ path: path.join(shotDir, 's04_ai_ready.png') });

    // Commit to real database!
    await commitBtn.click();
    await page.locator('.ant-modal', { hasText: 'AI 智能制定项目计划' }).waitFor({ state: 'hidden', timeout: 20000 });
    await page.waitForTimeout(2400);
    await page.screenshot({ path: path.join(shotDir, 's04_committed_tree.png') });

    // Scroll gently to show full 5-level tree + CPM Gantt chart below
    await page.evaluate(() => window.scrollBy({ top: 480, behavior: 'smooth' }));
    await page.waitForTimeout(2500);
    await page.evaluate(() => window.scrollTo({ top: 0, behavior: 'smooth' }));

    await waitUntilSceneEnd(startMs, dur + 800);
    stopCap();
    await setCaption(page, '');
  }

  // ── Scene 05: AI Workbench Chat + Guardrails (MCP tool #22) ──
  {
    const sc = SCENE_MAP.s05_ai_workbench;
    const dur = DURATIONS.s05_ai_workbench;
    const startMs = nowMs();
    scenesLog.push({ id: sc.id, start_ms: startMs, audio_ms: dur, text: sc.text });
    const stopCap = startRotatingCaptions(page, sc.text, dur);
    await setHud(page, sc.badge, '张明 · AI 工作台协同', sc.title, true);

    await openMenu(page, 'AI 能力', 'AI 工作台');
    await page.waitForTimeout(1400);
    const box = page.locator('textarea').first();
    await box.waitFor({ state: 'visible', timeout: 15000 });
    await box.fill('查看 HC-2026-AI10 项目当前计划概况与里程碑');
    await page.getByRole('button', { name: '发送' }).click();
    // Wait until any spinner/loading indicator finishes (up to 16s) so reply renders cleanly
    await page.waitForTimeout(1200);
    const spinner = page.locator('.ant-spin-spinning, .ant-btn-loading').first();
    const waitDeadline = Date.now() + 16000;
    while (Date.now() < waitDeadline) {
      const busy = await spinner.isVisible().catch(() => false);
      if (!busy) break;
      await page.waitForTimeout(500);
    }
    await page.waitForTimeout(1800);
    await page.screenshot({ path: path.join(shotDir, 's05_workbench.png') });

    // Switch to admin briefly to show MCP tool #22 pms_batch_create_plan in catalog
    await loginAs(page, 'admin', 'admin123');
    await openMenu(page, 'AI 能力', 'MCP 与模型');
    const mcpTab = page.getByRole('tab', { name: 'MCP 能力目录与调试' }).first();
    if (await mcpTab.isVisible().catch(() => false)) {
      await mcpTab.click();
      await page.waitForTimeout(1200);
      const batchTool = page.getByText('pms_batch_create_plan').first();
      if (await batchTool.isVisible().catch(() => false)) {
        await batchTool.scrollIntoViewIfNeeded().catch(() => {});
        await page.waitForTimeout(2500);
      }
    }

    await waitUntilSceneEnd(startMs, dur + 500);
    stopCap();
    await setCaption(page, '');
  }

  // ── Scene 06: Outro Card ──
  {
    const sc = SCENE_MAP.s06_outro;
    const dur = DURATIONS.s06_outro;
    const startMs = nowMs();
    scenesLog.push({ id: sc.id, start_ms: startMs, audio_ms: dur, text: sc.text });
    await showCard(page, sc);
    await waitUntilSceneEnd(startMs, dur + 800);
  }

  const videoPath = await page.video().path();
  await context.close();
  await browser.close();

  const timeline = {
    raw_video: videoPath,
    total_ms: nowMs(),
    base_url: BASE_URL,
    ai_draft_meta: aiDraftMeta,
    scenes: scenesLog,
    issues,
  };
  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify(timeline, null, 2), 'utf8');
  console.log(`RECORDED: ${videoPath}`);
  console.log(`TOTAL_DURATION: ${(timeline.total_ms / 1000).toFixed(1)}s | SCENES: ${scenesLog.length}`);
  console.log(`AI_DRAFT_META: ${JSON.stringify(aiDraftMeta)}`);
  console.log(`RECORD_ISSUES: ${JSON.stringify(issues)}`);
}

run().catch((e) => {
  console.error(e);
  process.exit(1);
});
