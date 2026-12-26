#!/usr/bin/env node
/**
 * 尚水智能 PMO 访谈落地方案实操说明视频录制脚本 (Playwright 1440x900).
 * 全程真实操作痕迹：双环可视光标移动、点击波纹、目标高亮框、逐字输入、顶部 HUD 与底部同步字幕.
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE = process.env.BASE_URL || 'http://106.12.6.24:34269';
const DEMO_PWD = process.env.DEMO_PWD || 'Pms!2026';
const CHROME_PATH = process.env.CHROME_PATH ||
  '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-shangshui-pmo');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));
const SCENE_MAP = Object.fromEntries(STORYBOARD.scenes.map((s) => [s.id, s]));

const OVERLAY_CSS = `
  #ss-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #ss-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 8px; padding: 5px 15px; border-radius: 999px;
    white-space: nowrap; max-width: 94vw;
    background: rgba(15, 23, 42, 0.92); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.34); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32); opacity: 0; transition: opacity .22s ease; }
  #ss-hud.on { opacity: 1; }
  #ss-hud .pill { padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(37, 99, 235, 0.42); color: #bfdbfe; border: 1px solid rgba(96, 165, 250, 0.44); }
  #ss-hud .stage { padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 600;
    background: rgba(245, 158, 11, 0.25); color: #fde68a; border: 1px solid rgba(251, 191, 36, 0.4); }
  #ss-hud .role { padding: 2px 9px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.4); }
  #ss-caption { position: absolute; left: 50%; bottom: 16px; transform: translateX(-50%);
    max-width: 88%; padding: 9px 22px 9px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.92); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.32);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.48);
    color: #f8fafc; font-size: 15.5px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .18s ease, visibility .18s ease; }
  #ss-caption.on { opacity: 1; visibility: visible; }
  #ss-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #ss-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.28), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.25), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #ss-card.on { opacity: 1; visibility: visible; }
  #ss-card .shell { width: min(940px, 88vw); padding: 44px 50px 40px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.90); border: 1px solid rgba(148, 163, 184, 0.26);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.62); }
  #ss-card .kicker { display: inline-block; padding: 5px 14px; border-radius: 999px; font-size: 13px; font-weight: 700;
    background: rgba(59, 130, 246, 0.28); border: 1px solid rgba(96, 165, 250, 0.44); color: #93c5fd; margin-bottom: 18px; }
  #ss-card .ttl { font-size: 38px; font-weight: 800; line-height: 1.25; margin-bottom: 12px; letter-spacing: -0.01em; }
  #ss-card .sub { font-size: 16.5px; color: #94a3b8; margin-bottom: 26px; }
  #ss-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 14px; }
  #ss-card li { display: flex; align-items: flex-start; gap: 12px; font-size: 16.5px; color: #e2e8f0; line-height: 1.5; }
  #ss-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
  #ss-cursor { position: fixed; top: 0; left: 0; width: 22px; height: 22px; margin: -11px 0 0 -11px;
    border-radius: 50%; background: rgba(239, 68, 68, 0.85);
    border: 2.5px solid #fff; box-shadow: 0 0 0 4px rgba(239, 68, 68, 0.30), 0 4px 12px rgba(0,0,0,0.35);
    transform: translate3d(-100px, -100px, 0);
    transition: transform .36s cubic-bezier(.22,.8,.28,1), opacity .2s ease;
    pointer-events: none; z-index: 2147483500; opacity: 0; }
  #ss-cursor.on { opacity: 1; }
  #ss-ripple { position: fixed; width: 16px; height: 16px; margin: -8px 0 0 -8px; border-radius: 50%;
    border: 3px solid #2563eb; background: rgba(59, 130, 246, 0.25);
    pointer-events: none; z-index: 2147483499; opacity: 0; transform: scale(0.4); }
  @keyframes ssRipple {
    0% { opacity: 0.95; transform: scale(0.4); }
    100% { opacity: 0; transform: scale(3.6); }
  }
  #ss-ripple.go { animation: ssRipple .55s ease-out forwards; }
  #ss-hl { position: fixed; border: 2.5px solid #2563eb; border-radius: 8px;
    box-shadow: 0 0 0 4px rgba(37, 99, 235, 0.18); background: rgba(37, 99, 235, 0.05);
    pointer-events: none; z-index: 2147483400; opacity: 0; transition: all .24s ease; }
  #ss-hl.on { opacity: 1; }
`;

let hudState = { pill: '', stage: '', role: '', title: '', showHud: false };
let captionState = '';
let cursorState = { x: 720, y: 450, on: false };

async function ensureOverlay(page) {
  try {
    await page.evaluate(({ css, hud, cap, cur }) => {
      if (!document.getElementById('ss-root')) {
        const style = document.createElement('style');
        style.textContent = css;
        document.head.appendChild(style);
        const root = document.createElement('div');
        root.id = 'ss-root';
        root.innerHTML = `
          <div id="ss-hud">
            <span class="pill" id="ss-hud-pill"></span>
            <span class="stage" id="ss-hud-stage"></span>
            <span class="role" id="ss-hud-role"></span>
            <span id="ss-hud-txt"></span>
          </div>
          <div id="ss-caption"><div class="bar"></div><div id="ss-cap-txt"></div></div>
          <div id="ss-hl"></div>
          <div id="ss-ripple"></div>
          <div id="ss-cursor"></div>
          <div id="ss-card"><div class="shell">
            <div class="kicker" id="ss-card-kicker"></div>
            <div class="ttl" id="ss-card-ttl"></div>
            <div class="sub" id="ss-card-sub"></div>
            <ul id="ss-card-pts"></ul>
          </div></div>`;
        document.body.appendChild(root);
      }
      document.getElementById('ss-hud-pill').textContent = hud.pill;
      document.getElementById('ss-hud-stage').textContent = hud.stage;
      document.getElementById('ss-hud-role').textContent = hud.role;
      document.getElementById('ss-hud-txt').textContent = hud.title;
      document.getElementById('ss-hud').classList.toggle('on', !!hud.showHud);
      const capEl = document.getElementById('ss-caption');
      if (cap) {
        document.getElementById('ss-cap-txt').textContent = cap;
        capEl.classList.add('on');
      } else {
        capEl.classList.remove('on');
      }
      const c = document.getElementById('ss-cursor');
      c.style.transform = `translate3d(${cur.x}px, ${cur.y}px, 0)`;
      c.classList.toggle('on', !!cur.on);
    }, { css: OVERLAY_CSS, hud: hudState, cap: captionState, cur: cursorState });
  } catch (_) {}
}

async function setHud(page, scene, showHud = true) {
  hudState = { pill: scene.badge || '', stage: scene.stage || '', role: scene.role || '', title: scene.title || '', showHud };
  await ensureOverlay(page);
}

async function setCaption(page, text) {
  captionState = text || '';
  await ensureOverlay(page);
}

async function showCard(page, opts) {
  cursorState.on = false;
  captionState = '';
  hudState.showHud = false;
  await ensureOverlay(page);
  await page.evaluate((s) => {
    document.getElementById('ss-card-kicker').textContent = s.kicker || '';
    document.getElementById('ss-card-ttl').textContent = s.title || '';
    document.getElementById('ss-card-sub').textContent = s.subtitle || '';
    const ul = document.getElementById('ss-card-pts');
    ul.innerHTML = '';
    (s.bullets || []).forEach((b) => {
      const li = document.createElement('li');
      li.textContent = b;
      ul.appendChild(li);
    });
    document.getElementById('ss-card').classList.add('on');
    document.getElementById('ss-hl').classList.remove('on');
  }, opts);
}

async function hideCard(page) {
  await ensureOverlay(page);
  await page.evaluate(() => document.getElementById('ss-card').classList.remove('on'));
}

async function moveCursorTo(page, x, y) {
  cursorState = { x: Math.round(x), y: Math.round(y), on: true };
  await ensureOverlay(page);
  try {
    await page.evaluate(({ x, y }) => {
      const c = document.getElementById('ss-cursor');
      if (c) { c.classList.add('on'); c.style.transform = `translate3d(${x}px, ${y}px, 0)`; }
    }, cursorState);
  } catch (_) {}
  await page.waitForTimeout(380);
}

async function highlightRect(page, box) {
  if (!box) return;
  await ensureOverlay(page);
  try {
    await page.evaluate((b) => {
      const hl = document.getElementById('ss-hl');
      if (!hl) return;
      hl.style.left = `${Math.max(2, b.x - 4)}px`;
      hl.style.top = `${Math.max(2, b.y - 4)}px`;
      hl.style.width = `${b.width + 8}px`;
      hl.style.height = `${b.height + 8}px`;
      hl.classList.add('on');
    }, box);
  } catch (_) {}
}

async function clearHighlight(page) {
  try {
    await page.evaluate(() => {
      const hl = document.getElementById('ss-hl');
      if (hl) hl.classList.remove('on');
    });
  } catch (_) {}
}

async function highlightLocator(page, locator, holdMs = 700) {
  try {
    if (!(await locator.count())) return;
    await locator.first().scrollIntoViewIfNeeded().catch(() => {});
    const box = await locator.first().boundingBox();
    if (!box) return;
    await moveCursorTo(page, box.x + box.width / 2, box.y + box.height / 2);
    await highlightRect(page, box);
    if (holdMs > 0) await page.waitForTimeout(holdMs);
  } catch (_) {}
}

async function clickWithTrace(page, locator, waitAfterMs = 600) {
  try {
    await locator.first().scrollIntoViewIfNeeded().catch(() => {});
    const box = await locator.first().boundingBox();
    if (box) {
      const cx = box.x + box.width / 2;
      const cy = box.y + box.height / 2;
      await moveCursorTo(page, cx, cy);
      await highlightRect(page, box);
      await page.evaluate(({ x, y }) => {
        const r = document.getElementById('ss-ripple');
        if (!r) return;
        r.style.left = `${x}px`;
        r.style.top = `${y}px`;
        r.classList.remove('go');
        void r.offsetWidth;
        r.classList.add('go');
      }, { x: cx, y: cy });
      await page.waitForTimeout(220);
    }
    await locator.first().click({ timeout: 8000 });
    await page.waitForTimeout(waitAfterMs);
    await clearHighlight(page);
  } catch (e) {
    console.warn('[clickWithTrace warn]', e.message);
  }
}

async function typeWithTrace(page, locator, text, delay = 45) {
  await clickWithTrace(page, locator, 120);
  await locator.first().fill('');
  await locator.first().type(text, { delay });
  await page.waitForTimeout(180);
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

function startCaptionLoop(page, text, totalMs) {
  const chunks = splitChunks(text, 34);
  const totalChars = chunks.reduce((a, c) => a + c.length, 0) || 1;
  let stopped = false;
  const promise = (async () => {
    for (const chunk of chunks) {
      if (stopped) break;
      await setCaption(page, chunk);
      const wait = Math.max(800, Math.round(totalMs * chunk.length / totalChars));
      await page.waitForTimeout(wait);
    }
  })();
  return {
    async finish() { await promise; },
    stop() { stopped = true; },
  };
}

async function loginUI(page, username, pwd = DEMO_PWD) {
  await page.goto(`${BASE}/`, { waitUntil: 'networkidle' });
  await page.evaluate(() => localStorage.clear());
  await page.goto(`${BASE}/`, { waitUntil: 'networkidle' });
  await ensureOverlay(page);
  const inputs = page.locator('input');
  await typeWithTrace(page, inputs.nth(0), username, 55);
  await typeWithTrace(page, inputs.nth(1), pwd, 40);
  await clickWithTrace(page, page.locator('button[type="submit"], button:has-text("登 录"), button:has-text("登录")').first(), 2200);
}

async function openLine1Planning(page) {
  const link = page.locator('text=宁德基地干法电极双线成膜整线订单').first();
  if (!(await link.count())) {
    await clickWithTrace(page, page.locator('text=项目台账').first(), 1500);
  }
  await clickWithTrace(page, page.locator('text=宁德基地干法电极双线成膜整线订单').first(), 1800);
  await clickWithTrace(page, page.locator('.ant-tabs-tab:has-text("计划")').first(), 1900);
}

async function runScene(page, t0, timeline, sid, fn) {
  const scene = SCENE_MAP[sid];
  const audioMs = DURATIONS[sid];
  const startMs = Date.now() - t0;
  console.log(`[scene] ${sid} start=${(startMs / 1000).toFixed(1)}s audio=${(audioMs / 1000).toFixed(1)}s`);
  const cap = scene.kind === 'live' ? startCaptionLoop(page, scene.text, audioMs) : null;
  await fn(scene, audioMs);
  if (cap) await cap.finish();
  const elapsed = Date.now() - (t0 + startMs);
  const pad = Math.max(450, audioMs + 350 - elapsed);
  await page.waitForTimeout(pad);
  await clearHighlight(page);
  timeline.push({ id: sid, start_ms: startMs, audio_ms: audioMs, text: scene.text });
}

async function smoothScroll(page, dy, steps = 10, wait = 200) {
  for (let i = 0; i < steps; i++) {
    await page.evaluate((y) => window.scrollBy(0, y), dy / steps);
    await page.waitForTimeout(wait);
  }
}

async function main() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const browser = await chromium.launch({ headless: true, executablePath: CHROME_PATH });
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    recordVideo: { dir: OUT_DIR, size: { width: 1440, height: 900 } },
  });
  const page = await context.newPage();
  const video = page.video();
  const errors = [];
  page.on('pageerror', (e) => errors.push(`pageerror: ${e.message}`));
  page.on('console', (m) => { if (m.type() === 'error') errors.push(`console: ${m.text()}`); });

  await page.goto(`${BASE}/docs/`, { waitUntil: 'networkidle' });
  await ensureOverlay(page);
  const t0 = Date.now();
  const timeline = [];
  const tsBatch = Date.now().toString().slice(-6);

  // s01: 片头卡片
  await runScene(page, t0, timeline, 's01-intro', async (scene) => {
    await showCard(page, scene);
  });

  // s02: /docs/ 共识文档站浏览
  await runScene(page, t0, timeline, 's02-docs-portal', async (scene) => {
    await hideCard(page);
    await setHud(page, scene, true);
    await page.waitForTimeout(1000);
    const doc23 = page.locator('a:has-text("单项目数据脉络与缺系统过渡方案")').first();
    if (await doc23.count()) await clickWithTrace(page, doc23, 1800);
    else await page.goto(`${BASE}/docs/posts/shangshui-e2e-transition-plan.html`, { waitUntil: 'networkidle' });
    await ensureOverlay(page);
    await smoothScroll(page, 620, 12, 220);
    await page.waitForTimeout(900);
    await smoothScroll(page, 680, 12, 220);
    await page.waitForTimeout(900);
    await page.goto(`${BASE}/docs/posts/multilevel-plan-governance.html`, { waitUntil: 'networkidle' });
    await ensureOverlay(page);
    await page.waitForTimeout(1200);
    await smoothScroll(page, 560, 12, 220);
  });

  // s03: director_zhou 登录 -> 大项目群卷积
  await runScene(page, t0, timeline, 's03-director-program', async (scene) => {
    await setHud(page, scene, true);
    await loginUI(page, 'director_zhou');
    await ensureOverlay(page);
    await clickWithTrace(page, page.locator('text=项目组合看板').first(), 2200);
    await highlightLocator(page, page.locator('text=大项目群层级卷积').first(), 900);
    await highlightLocator(page, page.locator('text=尚水智能·干法电极整线大项目群').first(), 1400);
    await highlightLocator(page, page.locator('text=SS-2026-LINE01').first(), 1200);
    await smoothScroll(page, 260, 6, 200);
  });

  // s04: ?embed=1 无边框大屏模式
  await runScene(page, t0, timeline, 's04-embed-bigscreen', async (scene) => {
    await setHud(page, scene, true);
    await page.goto(`${BASE}/pms/dashboard?embed=1`, { waitUntil: 'networkidle' });
    await page.waitForTimeout(1800);
    await ensureOverlay(page);
    await highlightLocator(page, page.locator('button:has-text("退出大屏模式")').first(), 1400);
    await highlightLocator(page, page.locator('text=项目生命周期状态分布').first(), 1200);
    await highlightLocator(page, page.locator('text=重点项目实时进度').first(), 1200);
    await smoothScroll(page, 380, 10, 200);
  });

  // s05: pm_zhang -> L1 主计划与子计划卡片
  await runScene(page, t0, timeline, 's05-pm-main-plan', async (scene) => {
    await setHud(page, scene, true);
    await loginUI(page, 'pm_zhang');
    await ensureOverlay(page);
    await openLine1Planning(page);
    await highlightLocator(page, page.locator('div[role="button"]:has-text("主机#1 设计子计划")').first(), 1500);
    await highlightLocator(page, page.locator('div[role="button"]:has-text("主机#1 制造子计划")').first(), 1100);
    await page.evaluate(() => {
      const wrap = document.querySelector('.ant-table-content');
      if (wrap) wrap.scrollLeft = 420;
    });
    await page.waitForTimeout(900);
    await highlightLocator(page, page.locator('text=PLM发布').first(), 900);
    await page.evaluate(() => {
      const wrap = document.querySelector('.ant-table-content');
      if (wrap) wrap.scrollLeft = 0;
    });
  });

  // s06: 一键下钻子计划 + 甘特图 + 返回主计划
  await runScene(page, t0, timeline, 's06-pm-drilldown-gantt', async (scene) => {
    await setHud(page, scene, true);
    await clickWithTrace(page, page.locator('button:has-text("下钻子计划")').first(), 1300);
    await highlightLocator(page, page.locator('text=整项目主计划 / 主机#1 设计子计划').first(), 1400);
    await highlightLocator(page, page.locator('text=机架结构设计').first(), 800);
    await highlightLocator(page, page.locator('text=气动与除尘管道设计').first(), 1000);
    await clickWithTrace(page, page.locator('.ant-segmented-item:has-text("甘特图")').first(), 3600);
    await page.waitForTimeout(2000);
    await clickWithTrace(page, page.locator('.ant-segmented-item:has-text("表格视图")').first(), 900);
    await clickWithTrace(page, page.locator('button:has-text("返回主计划")').first(), 1100);
  });

  // s07: design_pm_lin 分权隔离真实操作 (创建 + 删除临时任务)
  await runScene(page, t0, timeline, 's07-design-pm-rbac', async (scene) => {
    await setHud(page, scene, true);
    await loginUI(page, 'design_pm_lin');
    await ensureOverlay(page);
    await openLine1Planning(page);
    await highlightLocator(page, page.locator('text=只读').first(), 1400);
    await clickWithTrace(page, page.locator('div[role="button"]:has-text("主机#1 设计子计划")').first(), 1200);
    await highlightLocator(page, page.locator('text=子计划分权模式').first(), 1200);
    const addBtn = page.locator('button:has-text("拆解本子计划任务")').first();
    if (await addBtn.count()) {
      await clickWithTrace(page, addBtn, 1000);
      const modal = page.locator('.ant-modal').last();
      await typeWithTrace(page, modal.locator('input').nth(0), `M1-DES.99`, 50);
      await typeWithTrace(page, modal.locator('input').nth(1), `安全联锁罩详图校核`, 55);
      await clickWithTrace(page, modal.locator('button.ant-btn-primary').first(), 1800);
      // 展示新增成功后再真实删除保持基线整洁
      const tempRow = page.locator('tr:has-text("安全联锁罩详图校核")').first();
      if (await tempRow.count()) {
        await highlightLocator(page, tempRow, 1100);
        await clickWithTrace(page, tempRow.locator('button:has-text("删除")').first(), 800);
        await clickWithTrace(page, page.locator('.ant-modal').last().locator('button.ant-btn-primary').first(), 1400);
      }
    }
  });

  // s08: ERP 齐套禁止手工报工 + 导入 ERP 齐套表
  await runScene(page, t0, timeline, 's08-erp-kitting-import', async (scene) => {
    await setHud(page, scene, true);
    await loginUI(page, 'pm_zhang');
    await ensureOverlay(page);
    await openLine1Planning(page);
    const kitRow = page.locator('tr:has-text("M1-KIT")').first();
    await highlightLocator(page, kitRow, 1400);
    await clickWithTrace(page, page.locator('button:has-text("外部过渡导入")').first(), 1200);
    const modal = page.locator('.ant-modal').last();
    await typeWithTrace(page, modal.locator('input[type="text"], input:not([type="file"])').nth(0), `VID-KIT-${tsBatch}`, 35);
    await highlightLocator(page, modal.locator('.ant-table').first(), 1000);
    await clickWithTrace(page, modal.locator('button.ant-btn-primary:has-text("确认导入")').first(), 2000);
    await page.waitForTimeout(1000);
  });

  // s09: ERP 生产工单入库 + OA/汇联易报销归集
  await runScene(page, t0, timeline, 's09-erp-wo-and-expense', async (scene) => {
    await setHud(page, scene, true);
    const modal = page.locator('.ant-modal').last();
    await clickWithTrace(page, modal.locator('.ant-tabs-tab:has-text("ERP 生产工单入库")').first(), 1000);
    await typeWithTrace(page, modal.locator('input[type="text"], input:not([type="file"])').nth(0), `VID-WO-${tsBatch}`, 35);
    await clickWithTrace(page, modal.locator('button.ant-btn-primary:has-text("确认导入")').first(), 2600);
    await page.waitForTimeout(1600);
    await clickWithTrace(page, modal.locator('.ant-tabs-tab:has-text("OA / 汇联易报销归集")').first(), 1000);
    await typeWithTrace(page, modal.locator('input[type="text"], input:not([type="file"])').nth(0), `VID-HLY-${tsBatch}`, 35);
    await clickWithTrace(page, modal.locator('button.ant-btn-primary:has-text("确认导入")').first(), 2600);
    await page.waitForTimeout(1400);
    const closeBtn = modal.locator('button:has-text("关 闭"), button:has-text("关闭"), .ant-modal-close').first();
    await clickWithTrace(page, closeBtn, 1200);
    // 确保弹窗已完全关闭，避免遮挡后续页签点击
    if (await page.locator('.ant-modal-wrap:visible').count()) {
      await page.keyboard.press('Escape');
      await page.waitForTimeout(500);
    }
  });

  // s10: PBS 全景看板 + 项目费用核算自动入账
  await runScene(page, t0, timeline, 's10-pbs-and-finance', async (scene) => {
    await setHud(page, scene, true);
    await highlightLocator(page, page.locator('div[role="button"]:has-text("主机#1 制造子计划")').first(), 1400);
    await clickWithTrace(page, page.locator('.ant-tabs-tab:has-text("PBS全景看板")').first(), 2200);
    await highlightLocator(page, page.locator('text=零件齐套').first(), 1200);
    await smoothScroll(page, 260, 6, 180);
    await clickWithTrace(page, page.locator('.ant-tabs-tab:has-text("项目费用")').first(), 2200);
    await highlightLocator(page, page.locator('text=OA/汇联易费用归集核算').first(), 1500);
    await smoothScroll(page, 260, 6, 180);
  });

  // s11: 片尾总结卡片
  await runScene(page, t0, timeline, 's11-outro', async (scene) => {
    await showCard(page, scene);
  });

  await context.close();
  await browser.close();
  const rawVideo = await video.path();
  fs.writeFileSync(
    path.join(OUT_DIR, 'timeline.json'),
    JSON.stringify({ base_url: BASE, raw_video: rawVideo, errors, scenes: timeline }, null, 2),
    'utf8'
  );
  console.log('RECORDED:', rawVideo, 'errors:', errors.length);
  if (errors.length) console.log('ERRORS:', errors);
}

main().catch((e) => { console.error(e); process.exit(1); });
