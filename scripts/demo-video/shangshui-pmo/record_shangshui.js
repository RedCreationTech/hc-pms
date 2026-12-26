#!/usr/bin/env node
/**
 * 尚水智能 PMO 访谈落地方案实操说明视频录制脚本 v3 (逐幕独立录屏 + Beat 级严格对齐).
 * 彻底消除跨幕音画累积漂移：
 *  - 每个场景单独启动 BrowserContext 与 recordVideo，保存 clips/<scene_id>.webm
 *  - 角色切换通过 API 静默注入 JWT，让录屏 100% 聚焦业务操作与讲解节奏
 *  - 每个 Beat 严格执行「显示该拍字幕 -> 执行专属动作 -> 等待至少 beatAudioMs」，
 *    并写入精确 wall_start_ms / wall_end_ms 供 compose_shangshui.py 逐拍 1:1 锁帧拼接。
 */
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const BASE = process.env.BASE_URL || 'http://106.12.6.24:34269';
const DEMO_PWD = process.env.DEMO_PWD || 'Pms!2026';
const CHROME_PATH = process.env.CHROME_PATH ||
  '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';
const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-shangshui-pmo');
const CLIPS_DIR = path.join(OUT_DIR, 'clips');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));
const SCENE_MAP = Object.fromEntries(STORYBOARD.scenes.map((s) => [s.id, s]));

const OVERLAY_CSS = `
  #ss-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #ss-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 8px; padding: 5px 15px; border-radius: 999px;
    white-space: nowrap; max-width: 94vw;
    background: rgba(15, 23, 42, 0.90); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.28); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 6px 18px rgba(0, 0, 0, 0.24); opacity: 0; transition: opacity .2s ease; }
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
    background: rgba(10, 15, 28, 0.90); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.28);
    box-shadow: 0 10px 28px rgba(0, 0, 0, 0.40);
    color: #f8fafc; font-size: 15.5px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .15s ease, visibility .15s ease; }
  #ss-caption.on { opacity: 1; visibility: visible; }
  #ss-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #ss-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.28), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.25), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; }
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
  #ss-cursor { position: fixed; top: 0; left: 0; width: 22px; height: 26px; margin: 0;
    transform: translate3d(-100px, -100px, 0);
    transition: transform .32s cubic-bezier(.22,.8,.28,1), opacity .2s ease;
    pointer-events: none; z-index: 2147483500; opacity: 0;
    filter: drop-shadow(0 2px 4px rgba(15, 23, 42, 0.38)); }
  #ss-cursor.on { opacity: 1; }
  #ss-ripple { position: fixed; width: 18px; height: 18px; margin: -9px 0 0 -9px; border-radius: 50%;
    border: 1.5px solid rgba(22, 119, 255, 0.55); background: rgba(22, 119, 255, 0.10);
    pointer-events: none; z-index: 2147483499; opacity: 0; transform: scale(0.5); }
  @keyframes ssRipple {
    0% { opacity: 0.65; transform: scale(0.5); }
    100% { opacity: 0; transform: scale(2.2); }
  }
  #ss-ripple.go { animation: ssRipple .36s ease-out forwards; }
`;

const CURSOR_SVG = `<svg width="22" height="26" viewBox="0 0 22 26" fill="none" xmlns="http://www.w3.org/2000/svg">
  <path d="M2 1.8L2 20.6L6.6 16.2L10.2 23.4L13.1 21.9L9.6 14.9L16 14.9L2 1.8Z"
        fill="#111827" stroke="#FFFFFF" stroke-width="1.6" stroke-linejoin="round"/>
</svg>`;

const tokenCache = {};
async function getToken(username) {
  if (tokenCache[username]) return tokenCache[username];
  const res = await fetch(`${BASE}/api/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password: DEMO_PWD }),
  });
  const json = await res.json();
  if (json.code !== 200) throw new Error(`login ${username} failed: ${json.msg}`);
  tokenCache[username] = json.data.token;
  return tokenCache[username];
}

let line1IdCache = null;
async function getLine1Id() {
  if (line1IdCache) return line1IdCache;
  const token = await getToken('pm_zhang');
  const res = await fetch(`${BASE}/api/pms/projects?page_size=200`, {
    headers: { Authorization: `Bearer ${token}` },
  });
  const json = await res.json();
  const rows = json.data.rows || json.data;
  const hit = rows.find((p) => p.project_no === 'SS-2026-LINE01');
  if (!hit) throw new Error('SS-2026-LINE01 not found');
  line1IdCache = hit.project_id;
  return line1IdCache;
}

function makeOverlayState(scene) {
  return {
    hud: {
      pill: scene.badge || '',
      stage: scene.stage || '',
      role: scene.role || '',
      title: scene.title || '',
      showHud: scene.kind === 'live',
    },
    cap: '',
    cur: { x: 720, y: 450, on: false },
  };
}

async function ensureOverlay(page, state) {
  try {
    await page.evaluate(({ css, svg, st }) => {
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
          <div id="ss-ripple"></div>
          <div id="ss-cursor">${svg}</div>
          <div id="ss-card"><div class="shell">
            <div class="kicker" id="ss-card-kicker"></div>
            <div class="ttl" id="ss-card-ttl"></div>
            <div class="sub" id="ss-card-sub"></div>
            <ul id="ss-card-pts"></ul>
          </div></div>`;
        document.body.appendChild(root);
      }
      document.getElementById('ss-hud-pill').textContent = st.hud.pill;
      document.getElementById('ss-hud-stage').textContent = st.hud.stage;
      document.getElementById('ss-hud-role').textContent = st.hud.role;
      document.getElementById('ss-hud-txt').textContent = st.hud.title;
      document.getElementById('ss-hud').classList.toggle('on', !!st.hud.showHud);
      const capEl = document.getElementById('ss-caption');
      if (st.cap) {
        document.getElementById('ss-cap-txt').textContent = st.cap;
        capEl.classList.add('on');
      } else {
        capEl.classList.remove('on');
      }
      const c = document.getElementById('ss-cursor');
      c.style.transform = `translate3d(${st.cur.x}px, ${st.cur.y}px, 0)`;
      c.classList.toggle('on', !!st.cur.on);
    }, { css: OVERLAY_CSS, svg: CURSOR_SVG, st: state });
  } catch (_) {}
}

async function showCard(page, state, scene) {
  state.hud.showHud = false;
  state.cap = '';
  state.cur.on = false;
  await ensureOverlay(page, state);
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
  }, scene);
}

async function moveCursorTo(page, state, x, y) {
  state.cur = { x: Math.round(x), y: Math.round(y), on: true };
  await ensureOverlay(page, state);
  try {
    await page.evaluate(({ x, y }) => {
      const c = document.getElementById('ss-cursor');
      if (c) { c.classList.add('on'); c.style.transform = `translate3d(${x}px, ${y}px, 0)`; }
    }, state.cur);
  } catch (_) {}
  await page.waitForTimeout(340);
}

async function pointAt(page, state, locator, holdMs = 700) {
  try {
    if (!(await locator.count())) return;
    await locator.first().scrollIntoViewIfNeeded().catch(() => {});
    const box = await locator.first().boundingBox();
    if (!box) return;
    await moveCursorTo(page, state, box.x + Math.min(box.width * 0.45, box.width - 10), box.y + box.height / 2);
    if (holdMs > 0) await page.waitForTimeout(holdMs);
  } catch (_) {}
}

async function clickWithTrace(page, state, locator, waitAfterMs = 550) {
  try {
    await locator.first().scrollIntoViewIfNeeded().catch(() => {});
    const box = await locator.first().boundingBox();
    if (box) {
      const cx = box.x + box.width / 2;
      const cy = box.y + box.height / 2;
      await moveCursorTo(page, state, cx, cy);
      await page.evaluate(({ x, y }) => {
        const r = document.getElementById('ss-ripple');
        if (!r) return;
        r.style.left = `${x}px`;
        r.style.top = `${y}px`;
        r.classList.remove('go');
        void r.offsetWidth;
        r.classList.add('go');
      }, { x: cx, y: cy });
      await page.waitForTimeout(160);
    }
    await locator.first().click({ timeout: 8000 });
    await page.waitForTimeout(waitAfterMs);
  } catch (e) {
    console.warn('[clickWithTrace warn]', e.message);
  }
}

async function typeWithTrace(page, state, locator, text, delay = 36) {
  await clickWithTrace(page, state, locator, 100);
  await locator.first().fill('');
  await locator.first().type(text, { delay });
  await page.waitForTimeout(140);
}

async function scrollToLocator(page, locator) {
  try {
    if (await locator.count()) {
      await locator.first().evaluate((el) => el.scrollIntoView({ behavior: 'smooth', block: 'center' }));
      await page.waitForTimeout(700);
    }
  } catch (_) {}
}

async function smoothScroll(page, dy, steps = 8, wait = 180) {
  for (let i = 0; i < steps; i++) {
    await page.evaluate((y) => {
      window.scrollBy(0, y);
      const main = document.querySelector('.ant-layout-content');
      if (main && main.scrollHeight > main.clientHeight) main.scrollBy(0, y);
    }, dy / steps);
    await page.waitForTimeout(wait);
  }
}

function splitChunks(text, maxChars = 32) {
  const sents = text.split(/(?<=[。！？；])/).map((s) => s.trim()).filter(Boolean);
  const out = [];
  for (const s of sents) {
    if (s.length <= maxChars) out.push(s);
    else {
      const clauses = s.split(/(?<=[，、—：])/).map((c) => c.trim()).filter(Boolean);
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

function startBeatCaptions(page, state, text, audioMs) {
  const chunks = splitChunks(text, 32);
  const totalChars = chunks.reduce((a, c) => a + c.length, 0) || 1;
  let stopped = false;
  const p = (async () => {
    for (const chunk of chunks) {
      if (stopped) break;
      state.cap = chunk;
      await ensureOverlay(page, state);
      await page.waitForTimeout(Math.max(700, Math.round((audioMs * chunk.length) / totalChars)));
    }
  })();
  return {
    stop() { stopped = true; },
    async done() { await p; },
  };
}

async function authContext(browser, username, initUrl, clipDir) {
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    recordVideo: { dir: clipDir, size: { width: 1440, height: 900 } },
  });
  const page = await context.newPage();
  const errors = [];
  page.on('pageerror', (e) => errors.push(`pageerror: ${e.message}`));
  page.on('console', (m) => { if (m.type() === 'error') errors.push(`console: ${m.text()}`); });

  if (username) {
    const token = await getToken(username);
    // 先静默注入 token 再打开目标页面，录屏开始时直接准备就绪
    await page.addInitScript((t) => {
      try { window.localStorage.setItem('ruoyi_token', t); } catch (_) {}
    }, token);
  }
  await page.goto(initUrl, { waitUntil: 'networkidle' });
  await page.waitForTimeout(1200);
  return { context, page, errors };
}

async function recordScene(browser, scene, setupFn, runBeatsFn) {
  const tmpDir = path.join(CLIPS_DIR, `_tmp_${scene.id}`);
  fs.rmSync(tmpDir, { recursive: true, force: true });
  fs.mkdirSync(tmpDir, { recursive: true });
  const state = makeOverlayState(scene);
  const { context, page, errors, extra } = await setupFn(browser, tmpDir);
  await ensureOverlay(page, state);
  const t0 = Date.now();
  const beatsLog = [];

  async function runBeat(beatId, actionFn) {
    const beat = scene.beats.find((b) => b.id === beatId);
    if (!beat) throw new Error(`unknown beat ${beatId}`);
    const audioMs = DURATIONS[beatId];
    const bStart = Date.now() - t0;
    const cap = scene.kind === 'live' ? startBeatCaptions(page, state, beat.text, audioMs) : null;
    if (actionFn) await actionFn(page, state, audioMs);
    if (cap) await cap.done();
    const elapsed = Date.now() - (t0 + bStart);
    const pad = Math.max(120, audioMs + 150 - elapsed);
    await page.waitForTimeout(pad);
    const bEnd = Date.now() - t0;
    beatsLog.push({ id: beatId, text: beat.text, audio_ms: audioMs, wall_start_ms: bStart, wall_end_ms: bEnd });
    console.log(`  [beat] ${beatId} audio=${(audioMs / 1000).toFixed(2)}s wall=${((bEnd - bStart) / 1000).toFixed(2)}s`);
  }

  console.log(`[scene] ${scene.id}`);
  await runBeatsFn({ page, state, runBeat, extra });
  const wallTotalMs = Date.now() - t0;
  const video = page.video();
  await context.close();
  const srcPath = await video.path();
  const dstPath = path.join(CLIPS_DIR, `${scene.id}.webm`);
  fs.renameSync(srcPath, dstPath);
  fs.rmSync(tmpDir, { recursive: true, force: true });
  console.log(`  -> saved ${scene.id}.webm wall=${(wallTotalMs / 1000).toFixed(2)}s errors=${errors.length}`);
  return {
    id: scene.id,
    clip: dstPath,
    wall_total_ms: wallTotalMs,
    errors,
    beats: beatsLog,
  };
}

async function waitPlanningLoaded(page) {
  await page.waitForSelector('text=计划层级树', { timeout: 15000 }).catch(() => {});
  await page.waitForTimeout(900);
}

async function main() {
  fs.mkdirSync(CLIPS_DIR, { recursive: true });
  const line1Id = await getLine1Id();
  const line1PlanUrl = `${BASE}/pms/project?id=${line1Id}&tab=planning`;
  const tsBatch = Date.now().toString().slice(-6);

  const browser = await chromium.launch({ headless: true, executablePath: CHROME_PATH });
  const sceneLogs = [];

  // s01: 开篇卡片
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s01-intro'],
    async (br, dir) => {
      const ctx = await authContext(br, null, `${BASE}/`, dir);
      await showCard(ctx.page, makeOverlayState(SCENE_MAP['s01-intro']), SCENE_MAP['s01-intro']);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await showCard(page, state, SCENE_MAP['s01-intro']);
      await runBeat('s01_b1');
      await runBeat('s01_b2');
    }
  ));

  // s02: director_zhou -> 统一树状大项目群汇总表
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s02-director-program'],
    async (br, dir) => {
      const ctx = await authContext(br, 'director_zhou', `${BASE}/pms/portfolio`, dir);
      await ctx.page.waitForSelector('text=大项目群层级汇总', { timeout: 15000 }).catch(() => {});
      await ctx.page.waitForTimeout(900);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s02_b1', async () => {
        await pointAt(page, state, page.locator('text=大项目群层级汇总').first(), 900);
        await pointAt(page, state, page.locator('text=尚水智能·干法电极整线大项目群').first(), 1000);
      });
      await runBeat('s02_b2', async () => {
        const foldBtn = page.locator('button[aria-label="折叠"]').first();
        if (await foldBtn.count()) {
          await clickWithTrace(page, state, foldBtn, 1100);
          await clickWithTrace(page, state, page.locator('button[aria-label="展开"]').first(), 1000);
        }
        await pointAt(page, state, page.locator('text=SS-2026-LINE01').first(), 1100);
      });
    }
  ));

  // s03: ?embed=1 无边框大屏模式
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s03-embed-bigscreen'],
    async (br, dir) => {
      const ctx = await authContext(br, 'director_zhou', `${BASE}/pms/dashboard?embed=1`, dir);
      await ctx.page.waitForTimeout(1200);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s03_b1', async () => {
        await pointAt(page, state, page.locator('button:has-text("退出大屏模式")').first(), 1200);
        await pointAt(page, state, page.locator('text=项目生命周期状态分布').first(), 1100);
      });
      await runBeat('s03_b2', async () => {
        await pointAt(page, state, page.locator('text=重点项目实时进度').first(), 1000);
        await smoothScroll(page, 340, 8, 180);
      });
    }
  ));

  // s04: pm_zhang -> 主计划左置可折叠树 + 单行工具栏 + 阶段视图
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s04-pm-main-plan'],
    async (br, dir) => {
      const ctx = await authContext(br, 'pm_zhang', line1PlanUrl, dir);
      await waitPlanningLoaded(ctx.page);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s04_b1', async () => {
        await pointAt(page, state, page.locator('button:has-text("外部过渡导入")').first(), 900);
        await pointAt(page, state, page.locator('button:has-text("更多编制")').first(), 1100);
      });
      await runBeat('s04_b2', async () => {
        await pointAt(page, state, page.locator('text=计划层级树').first(), 900);
        const foldBtn = page.locator('button[title="折叠计划层级树"]').first();
        if (await foldBtn.count()) {
          await clickWithTrace(page, state, foldBtn, 1200);
          await clickWithTrace(page, state, page.locator('button[title="展开计划层级树"]').first(), 1100);
        }
      });
      await runBeat('s04_b3', async () => {
        await pointAt(page, state, page.locator('span[title="主机#1 设计子计划"]').first(), 1000);
        await clickWithTrace(page, state, page.locator('.ant-select:has-text("默认树状视图")').first(), 600);
        const stageOpt = page.locator('.ant-select-item-option:has-text("阶段×结构视图")').first();
        if (await stageOpt.count()) {
          await clickWithTrace(page, state, stageOpt, 2200);
          await clickWithTrace(page, state, page.locator('.ant-select:has-text("阶段×结构视图")').first(), 600);
          await clickWithTrace(page, state, page.locator('.ant-select-item-option:has-text("默认树状视图")').first(), 1000);
        }
      });
    }
  ));

  // s05: 左树一键下钻 + 局部指标 60% + 甘特图返回主计划
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s05-pm-drilldown-gantt'],
    async (br, dir) => {
      const ctx = await authContext(br, 'pm_zhang', line1PlanUrl, dir);
      await waitPlanningLoaded(ctx.page);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s05_b1', async () => {
        await clickWithTrace(page, state, page.locator('div[role="button"]:has-text("主机#1 设计子计划")').first(), 1500);
      });
      await runBeat('s05_b2', async () => {
        await pointAt(page, state, page.locator('text=整项目主计划 / 主机#1 设计子计划').first(), 1000);
        await pointAt(page, state, page.locator('text=子计划进度').first(), 1000);
        await pointAt(page, state, page.locator('text=气动与除尘管道设计').first(), 1100);
      });
      await runBeat('s05_b3', async () => {
        await clickWithTrace(page, state, page.locator('.ant-segmented-item:has-text("甘特图")').first(), 2800);
        await clickWithTrace(page, state, page.locator('.ant-segmented-item:has-text("表格视图")').first(), 800);
        await clickWithTrace(page, state, page.locator('div[role="button"]:has-text("整项目主计划")').first(), 900);
      });
    }
  ));

  // s06: design_pm_lin 分权隔离 + 真实增删任务
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s06-design-pm-rbac'],
    async (br, dir) => {
      const ctx = await authContext(br, 'design_pm_lin', line1PlanUrl, dir);
      await waitPlanningLoaded(ctx.page);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s06_b1', async () => {
        await pointAt(page, state, page.locator('text=只读').first(), 1400);
      });
      await runBeat('s06_b2', async () => {
        await clickWithTrace(page, state, page.locator('div[role="button"]:has-text("主机#1 设计子计划")').first(), 1000);
        await pointAt(page, state, page.locator('text=子计划分权模式').first(), 900);
        const addBtn = page.locator('button:has-text("拆解本子计划任务")').first();
        if (await addBtn.count()) {
          await clickWithTrace(page, state, addBtn, 800);
          const modal = page.locator('.ant-modal').last();
          await typeWithTrace(page, state, modal.locator('input').nth(0), 'M1-DES.99', 40);
          await typeWithTrace(page, state, modal.locator('input').nth(1), '安全联锁罩详图校核', 45);
          await clickWithTrace(page, state, modal.locator('button.ant-btn-primary').first(), 1500);
          const tempRow = page.locator('tr:has-text("安全联锁罩详图校核")').first();
          if (await tempRow.count()) {
            await pointAt(page, state, tempRow, 800);
            await clickWithTrace(page, state, tempRow.locator('button:has-text("删除")').first(), 700);
            await clickWithTrace(page, state, page.locator('.ant-modal').last().locator('button.ant-btn-primary').first(), 1200);
          }
        }
      });
    }
  ));

  // s07: ERP 齐套禁止手工报工 + 导入 ERP 齐套 CSV（精修中文预览表）
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s07-erp-kitting-import'],
    async (br, dir) => {
      const ctx = await authContext(br, 'pm_zhang', line1PlanUrl, dir);
      await waitPlanningLoaded(ctx.page);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s07_b1', async () => {
        await pointAt(page, state, page.locator('tr:has-text("M1-KIT")').first(), 1500);
      });
      await runBeat('s07_b2', async () => {
        await clickWithTrace(page, state, page.locator('button:has-text("外部过渡导入")').first(), 1100);
        const modal = page.locator('.ant-modal').last();
        await typeWithTrace(page, state, modal.locator('input[type="text"], input:not([type="file"])').nth(0), `VID3-KIT-${tsBatch}`, 30);
        await pointAt(page, state, modal.locator('.ant-table').first(), 1200);
        await clickWithTrace(page, state, modal.locator('button.ant-btn-primary:has-text("确认导入")').first(), 2000);
      });
    }
  ));

  // s08: ERP 生产工单入库 + OA/汇联易报销归集 + 关闭核验左树进度跳升
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s08-erp-wo-and-expense'],
    async (br, dir) => {
      const ctx = await authContext(br, 'pm_zhang', line1PlanUrl, dir);
      await waitPlanningLoaded(ctx.page);
      await ctx.page.locator('button:has-text("外部过渡导入")').first().click();
      await ctx.page.waitForTimeout(800);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      const modal = page.locator('.ant-modal').last();
      await runBeat('s08_b1', async () => {
        await clickWithTrace(page, state, modal.locator('.ant-tabs-tab:has-text("ERP 生产工单入库")').first(), 900);
        await typeWithTrace(page, state, modal.locator('input[type="text"], input:not([type="file"])').nth(0), `VID3-WO-${tsBatch}`, 30);
        await clickWithTrace(page, state, modal.locator('button.ant-btn-primary:has-text("确认导入")').first(), 2200);
      });
      await runBeat('s08_b2', async () => {
        await clickWithTrace(page, state, modal.locator('.ant-tabs-tab:has-text("OA / 汇联易报销归集")').first(), 1000);
        await typeWithTrace(page, state, modal.locator('input[type="text"], input:not([type="file"])').nth(0), `VID3-HLY-${tsBatch}`, 30);
        await pointAt(page, state, modal.locator('.ant-table').first(), 1300);
        await clickWithTrace(page, state, modal.locator('button.ant-btn-primary:has-text("确认导入")').first(), 2200);
      });
      await runBeat('s08_b3', async () => {
        const closeBtn = modal.locator('button:has-text("关 闭"), button:has-text("关闭"), .ant-modal-close').first();
        await clickWithTrace(page, state, closeBtn, 1200);
        if (await page.locator('.ant-modal-wrap:visible').count()) {
          await page.keyboard.press('Escape');
          await page.waitForTimeout(400);
        }
        await pointAt(page, state, page.locator('div[role="button"]:has-text("主机#1 制造子计划")').first(), 1400);
        await pointAt(page, state, page.locator('div[role="button"]:has-text("整项目主计划")').first(), 1200);
      });
    }
  ));

  // s09: 全新四算财务工作台详解 + 承诺预算控制 + PBS 全景看板 (使用总监账号确保完整财务读权限)
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s09-finance-four-count'],
    async (br, dir) => {
      const ctx = await authContext(br, 'director_zhou', `${BASE}/pms/project?id=${line1Id}&tab=finance`, dir);
      await ctx.page.waitForSelector('text=四算闭环口径', { timeout: 15000 }).catch(() => {});
      await ctx.page.waitForTimeout(1000);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s09_b1', async () => {
        await pointAt(page, state, page.locator('text=四算闭环口径').first(), 1000);
        await pointAt(page, state, page.locator('text=01 · 概算').first(), 1100);
        await pointAt(page, state, page.locator('text=02 · 预算').first(), 1100);
        await pointAt(page, state, page.locator('text=03 · 核算').first(), 1200);
      });
      await runBeat('s09_b2', async () => {
        await scrollToLocator(page, page.locator('text=目标预算 vs 动态核算').first());
        await pointAt(page, state, page.locator('text=目标预算 vs 动态核算').first(), 1000);
        await pointAt(page, state, page.locator('text=动态核算费用来源拆解').first(), 1100);
        await scrollToLocator(page, page.locator('h3:has-text("成本明细")').first());
        await pointAt(page, state, page.locator('h3:has-text("成本明细")').first(), 1400);
      });
      await runBeat('s09_b3', async () => {
        await page.evaluate(() => {
          window.scrollTo(0, 0);
          const main = document.querySelector('.ant-layout-content');
          if (main) main.scrollTo(0, 0);
        });
        await page.waitForTimeout(500);
        await clickWithTrace(page, state, page.locator('.ant-tabs-tab:has-text("承诺与预算控制")').first(), 1600);
        await pointAt(page, state, page.locator('text=预算占用评估').first(), 1400);
        await clickWithTrace(page, state, page.locator('.ant-tabs-tab:has-text("PBS全景看板")').first(), 1800);
        await pointAt(page, state, page.locator('text=零件齐套').first(), 1100);
      });
    }
  ));

  // s10: 殿后梳理 /docs/ 数据对接与过渡架构
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s10-docs-data-architecture'],
    async (br, dir) => {
      const ctx = await authContext(br, null, `${BASE}/docs/posts/shangshui-e2e-transition-plan.html`, dir);
      await ctx.page.waitForTimeout(1000);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await runBeat('s10_b1', async () => {
        await smoothScroll(page, 620, 10, 200);
        await page.waitForTimeout(700);
        await smoothScroll(page, 700, 10, 200);
      });
      await runBeat('s10_b2', async () => {
        await page.goto(`${BASE}/docs/posts/multilevel-plan-governance.html`, { waitUntil: 'networkidle' });
        await ensureOverlay(page, state);
        await page.waitForTimeout(900);
        await smoothScroll(page, 540, 10, 200);
      });
    }
  ));

  // s11: 收官卡片
  sceneLogs.push(await recordScene(
    browser, SCENE_MAP['s11-outro'],
    async (br, dir) => {
      const ctx = await authContext(br, null, `${BASE}/`, dir);
      await showCard(ctx.page, makeOverlayState(SCENE_MAP['s11-outro']), SCENE_MAP['s11-outro']);
      return ctx;
    },
    async ({ page, state, runBeat }) => {
      await showCard(page, state, SCENE_MAP['s11-outro']);
      await runBeat('s11_b1');
    }
  ));

  await browser.close();
  const totalErrors = sceneLogs.reduce((a, s) => a + s.errors.length, 0);
  fs.writeFileSync(
    path.join(OUT_DIR, 'timeline.json'),
    JSON.stringify({ base_url: BASE, total_errors: totalErrors, scenes: sceneLogs }, null, 2),
    'utf8'
  );
  console.log(`ALL 11 SCENES RECORDED! total_errors=${totalErrors}`);
  if (totalErrors > 0) {
    console.log(sceneLogs.filter((s) => s.errors.length).map((s) => ({ id: s.id, errors: s.errors })));
  }
}

main().catch((e) => { console.error(e); process.exit(1); });
