const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');
const { LifecycleHelper, PROJECT_NO, DEMO_PWD, BASE } = require('./lifecycle_helper');

const OUT_DIR = path.resolve(__dirname, '../../../outputs/pms-full-lifecycle');
const STORYBOARD = JSON.parse(fs.readFileSync(path.join(__dirname, 'storyboard.json'), 'utf8'));
const DURATIONS = JSON.parse(fs.readFileSync(path.join(OUT_DIR, 'durations.json'), 'utf8'));
const SCENE_MAP = Object.fromEntries(STORYBOARD.scenes.map((s) => [s.id, s]));

const OVERLAY_CSS = `
  #lf-root { position: fixed; inset: 0; z-index: 2147483000; pointer-events: none;
    font-family: "PingFang SC", "Hiragino Sans GB", -apple-system, "Microsoft YaHei", sans-serif; }
  #lf-hud { position: absolute; top: 10px; left: 50%; transform: translateX(-50%);
    display: flex; align-items: center; gap: 8px; padding: 5px 15px; border-radius: 999px;
    white-space: nowrap; max-width: 94vw;
    background: rgba(15, 23, 42, 0.92); backdrop-filter: blur(10px);
    border: 1px solid rgba(148, 163, 184, 0.34); color: #f8fafc; font-size: 12.5px;
    box-shadow: 0 8px 22px rgba(0, 0, 0, 0.32); opacity: 0; transition: opacity .22s ease; }
  #lf-hud.on { opacity: 1; }
  #lf-hud .pill { padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 700;
    background: rgba(37, 99, 235, 0.42); color: #bfdbfe; border: 1px solid rgba(96, 165, 250, 0.44); }
  #lf-hud .stage { padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 600;
    background: rgba(245, 158, 11, 0.25); color: #fde68a; border: 1px solid rgba(251, 191, 36, 0.4); }
  #lf-hud .role { padding: 2px 9px; border-radius: 999px; font-size: 11.5px; font-weight: 600;
    background: rgba(16, 185, 129, 0.24); color: #6ee7b7; border: 1px solid rgba(52, 211, 153, 0.4); }
  #lf-caption { position: absolute; left: 50%; bottom: 14px; transform: translateX(-50%);
    max-width: 88%; padding: 8px 20px 8px 16px; border-radius: 12px;
    display: flex; align-items: center; gap: 10px;
    background: rgba(10, 15, 28, 0.91); backdrop-filter: blur(14px);
    border: 1px solid rgba(148, 163, 184, 0.3);
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.45);
    color: #f8fafc; font-size: 15px; font-weight: 500; line-height: 1.45;
    opacity: 0; visibility: hidden; transition: opacity .2s ease, visibility .2s ease; }
  #lf-caption.on { opacity: 1; visibility: visible; }
  #lf-caption .bar { width: 4px; align-self: stretch; min-height: 18px; border-radius: 99px;
    background: linear-gradient(180deg, #38bdf8 0%, #6366f1 100%); flex-shrink: 0; }
  #lf-card { position: absolute; inset: 0; display: flex; justify-content: center; align-items: center;
    background:
      radial-gradient(680px circle at 16% 18%, rgba(37, 99, 235, 0.28), transparent 62%),
      radial-gradient(620px circle at 85% 82%, rgba(99, 102, 241, 0.25), transparent 62%),
      linear-gradient(160deg, #070b14 0%, #0b1221 55%, #0f172a 100%);
    color: #f8fafc; opacity: 0; visibility: hidden; transition: opacity .28s ease, visibility .28s ease; }
  #lf-card.on { opacity: 1; visibility: visible; }
  #lf-card .shell { width: min(940px, 88vw); padding: 44px 50px 40px; border-radius: 22px;
    background: rgba(15, 23, 42, 0.90); border: 1px solid rgba(148, 163, 184, 0.26);
    box-shadow: 0 32px 84px rgba(0, 0, 0, 0.62); }
  #lf-card .kicker { display: inline-block; padding: 5px 14px; border-radius: 999px; font-size: 13px; font-weight: 700;
    background: rgba(59, 130, 246, 0.28); border: 1px solid rgba(96, 165, 250, 0.44); color: #93c5fd; margin-bottom: 18px; }
  #lf-card .ttl { font-size: 38px; font-weight: 800; line-height: 1.25; margin-bottom: 12px; letter-spacing: -0.01em; }
  #lf-card .sub { font-size: 16.5px; color: #94a3b8; margin-bottom: 26px; }
  #lf-card ul { list-style: none; padding: 0; margin: 0; display: grid; gap: 14px; }
  #lf-card li { display: flex; align-items: flex-start; gap: 12px; font-size: 16.5px; color: #e2e8f0; line-height: 1.5; }
  #lf-card li::before { content: ""; width: 8px; height: 8px; border-radius: 50%; margin-top: 9px;
    background: linear-gradient(135deg, #38bdf8, #818cf8); flex-shrink: 0; }
`;

let currentHud = { pill: '', stage: '', role: '', title: '', showHud: false };

async function ensureOverlay(page) {
  try {
    await page.evaluate(({ css, hud }) => {
      if (!document.getElementById('lf-root')) {
        const style = document.createElement('style');
        style.textContent = css;
        document.head.appendChild(style);
        const root = document.createElement('div');
        root.id = 'lf-root';
        root.innerHTML = `
          <div id="lf-hud">
            <span class="pill" id="lf-hud-pill"></span>
            <span class="stage" id="lf-hud-stage"></span>
            <span class="role" id="lf-hud-role"></span>
            <span id="lf-hud-txt"></span>
          </div>
          <div id="lf-caption"><div class="bar"></div><div id="lf-cap-txt"></div></div>
          <div id="lf-card"><div class="shell">
            <div class="kicker" id="lf-card-kicker"></div>
            <div class="ttl" id="lf-card-ttl"></div>
            <div class="sub" id="lf-card-sub"></div>
            <ul id="lf-card-pts"></ul>
          </div></div>`;
        document.body.appendChild(root);
      }
      document.getElementById('lf-hud-pill').textContent = hud.pill;
      document.getElementById('lf-hud-stage').textContent = hud.stage;
      document.getElementById('lf-hud-role').textContent = hud.role;
      document.getElementById('lf-hud-txt').textContent = hud.title;
      document.getElementById('lf-hud').classList.toggle('on', !!hud.showHud);
    }, { css: OVERLAY_CSS, hud: currentHud });
  } catch (_) {
    // 忽略导航切换瞬间的 Execution context was destroyed, 下一次刷新自动重挂载
  }
}

async function setHud(page, scene, showHud = true) {
  currentHud = { pill: scene.badge || '', stage: scene.stage || '', role: scene.role || '', title: scene.title || '', showHud };
  await ensureOverlay(page);
}

async function setCaption(page, text) {
  await ensureOverlay(page);
  try {
    await page.evaluate((t) => {
      const cap = document.getElementById('lf-caption');
      if (!cap) return;
      if (t) {
        document.getElementById('lf-cap-txt').textContent = t;
        cap.classList.add('on');
      } else {
        cap.classList.remove('on');
      }
    }, text || '');
  } catch (_) {
    // 忽略导航瞬间的上下文重建
  }
}

async function showCard(page, opts) {
  await ensureOverlay(page);
  await page.evaluate((s) => {
    document.getElementById('lf-card-kicker').textContent = s.kicker || '';
    document.getElementById('lf-card-ttl').textContent = s.title || '';
    document.getElementById('lf-card-sub').textContent = s.subtitle || '';
    const ul = document.getElementById('lf-card-pts');
    ul.innerHTML = '';
    (s.bullets || []).forEach((b) => {
      const li = document.createElement('li');
      li.textContent = b;
      ul.appendChild(li);
    });
    document.getElementById('lf-caption').classList.remove('on');
    document.getElementById('lf-hud').classList.remove('on');
    document.getElementById('lf-card').classList.add('on');
  }, opts);
}

async function hideCard(page) {
  await ensureOverlay(page);
  await page.evaluate(() => document.getElementById('lf-card').classList.remove('on'));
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
  await page.waitForTimeout(1100);
  await ensureOverlay(page);
}

async function closeDrawerIfOpen(page) {
  const close = page.locator('.ant-drawer-close').first();
  if (await close.isVisible().catch(() => false)) {
    await close.click();
    await page.waitForTimeout(400);
  }
}

async function switchRole(page, username, pwd = DEMO_PWD) {
  await page.evaluate(() => { localStorage.clear(); sessionStorage.clear(); });
  await page.goto(BASE, { waitUntil: 'networkidle', timeout: 30000 });
  await page.waitForTimeout(500);
  const userInput = page.locator('input[placeholder*="账号"], input[placeholder*="用户名"], input[type="text"]').first();
  const passInput = page.locator('input[type="password"]').first();
  await userInput.waitFor({ state: 'visible', timeout: 10000 });
  await userInput.fill(username);
  await passInput.fill(pwd);
  await page.locator('button[type="submit"], button:has-text("登 录"), button:has-text("登录")').first().click();
  await page.waitForTimeout(2000);
  await page.waitForLoadState('networkidle');
  await ensureOverlay(page);
}

async function openLF01(page) {
  const drawer = page.locator('.ant-drawer').first();
  if (await drawer.isVisible().catch(() => false)) return drawer;
  await openMenu(page, '项目管理', '项目台账');
  const row = page.locator('table tbody tr', { hasText: PROJECT_NO }).first();
  await row.waitFor({ state: 'visible', timeout: 15000 });
  const btn = row.locator('button:has-text("详情"), a:has-text("详情")').first();
  if (await btn.isVisible().catch(() => false)) await btn.click();
  else await row.click();
  await page.waitForTimeout(2000);
  await page.waitForLoadState('networkidle');
  await ensureOverlay(page);
  return drawer;
}

async function clickDrawerTab(page, label) {
  const tab = page.locator('.ant-drawer .ant-tabs-tab', { hasText: label }).first();
  await tab.click();
  await page.waitForTimeout(1600);
  await page.waitForLoadState('networkidle');
  await ensureOverlay(page);
}

async function scrollDrawer(page, y) {
  await page.evaluate((pos) => {
    const d = document.querySelector('.ant-drawer-body');
    if (d) d.scrollTo({ top: pos, behavior: 'smooth' });
  }, y);
}

async function playScene(page, t0, timeline, sceneId, actionFn) {
  const scene = SCENE_MAP[sceneId];
  const audioMs = DURATIONS[sceneId];
  const startMs = Date.now() - t0;
  console.log(`[SCENE] ${sceneId} (${scene.role} | ${scene.stage}) audio=${(audioMs / 1000).toFixed(1)}s`);

  const chunks = splitChunks(scene.text, 34);
  const totalChars = chunks.reduce((a, c) => a + c.length, 0) || 1;
  let captionStop = false;

  const captionLoop = (async () => {
    if (scene.kind === 'card') return;
    await setHud(page, scene, true);
    let elapsed = 0;
    for (const c of chunks) {
      if (captionStop) break;
      const d = Math.max(1200, Math.round((audioMs * c.length) / totalChars));
      const chunkStart = Date.now();
      // 每 350ms 幂等刷新一次字幕，保证角色登录跳转后字幕与 HUD 立即可见
      while (!captionStop && Date.now() - chunkStart < d) {
        await setHud(page, scene, true);
        await setCaption(page, c);
        await page.waitForTimeout(Math.min(350, Math.max(80, d - (Date.now() - chunkStart))));
      }
      elapsed += d;
    }
    if (!captionStop && elapsed < audioMs) await page.waitForTimeout(audioMs - elapsed);
  })();

  if (scene.kind === 'card') {
    await showCard(page, scene);
  }
  await actionFn();
  const minEnd = startMs + audioMs + 600;
  while (Date.now() - t0 < minEnd) {
    await page.waitForTimeout(150);
  }
  captionStop = true;
  await captionLoop;
  await setCaption(page, '');
  timeline.scenes.push({ id: sceneId, start_ms: startMs, audio_ms: audioMs, end_ms: Date.now() - t0, text: scene.text });
}

async function main() {
  fs.mkdirSync(OUT_DIR, { recursive: true });
  const rawDir = path.join(OUT_DIR, 'raw');
  fs.mkdirSync(rawDir, { recursive: true });
  for (const f of fs.readdirSync(rawDir)) {
    if (f.endsWith('.webm')) fs.unlinkSync(path.join(rawDir, f));
  }

  const helper = new LifecycleHelper();
  await helper.init();

  const execPath = '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';
  const browser = await chromium.launch({
    headless: true,
    executablePath: fs.existsSync(execPath) ? execPath : undefined,
    args: ['--no-sandbox', '--disable-setuid-sandbox'],
  });
  const context = await browser.newContext({
    viewport: { width: 1440, height: 900 },
    recordVideo: { dir: rawDir, size: { width: 1440, height: 900 } },
    locale: 'zh-CN',
  });
  const page = await context.newPage();
  const apiErrors = [];
  const pageErrors = [];
  page.on('pageerror', (e) => pageErrors.push(e.message));
  page.on('response', (r) => {
    const u = r.url();
    if (u.includes('/api/') && r.status() >= 400 && !u.includes('governance/approvals?biz_type=charter')) {
      apiErrors.push(`${r.status()} ${u}`);
    }
  });

  await page.goto(BASE, { waitUntil: 'networkidle', timeout: 30000 });
  await ensureOverlay(page);
  const t0 = Date.now();
  const timeline = { base_url: BASE, raw_video: '', scenes: [] };

  // === S01: 开篇总览卡片（后台创建 LF01 草稿 + 成员 + 套用模板） ===
  await playScene(page, t0, timeline, 's01-intro', async () => {
    await helper.prepareStageDraftAndInitiate();
  });

  // === S02: 项目经理张工 — 建档、双栏团队设置弹窗、确认立项 ===
  await playScene(page, t0, timeline, 's02-create-draft', async () => {
    await hideCard(page);
    await switchRole(page, 'pm_zhang');
    await setHud(page, SCENE_MAP['s02-create-draft'], true);
    await openLF01(page);
    await page.waitForTimeout(3500);
    // 打开 B1 团队设置双栏弹窗展示
    const teamBtn = page.locator('.ant-drawer-extra button:has-text("团队设置")').first();
    await teamBtn.click();
    await page.waitForTimeout(6000);
    const modal = page.locator('.ant-modal').last();
    await modal.locator('[role="button"]:has-text("协作成员")').first().click().catch(() => {});
    await page.waitForTimeout(3000);
    await modal.locator('[role="button"]:has-text("全部成员")').first().click().catch(() => {});
    await page.waitForTimeout(2500);
    await modal.locator('.ant-modal-close').click().catch(() => {});
    await page.waitForTimeout(1000);
    await scrollDrawer(page, 260);
    await page.waitForTimeout(4000);
    await helper.preparePresalesHandover();
  });

  // === S03: 售前工程师吴工 — 售前资料交接全绿 ===
  await playScene(page, t0, timeline, 's03-presales-handover', async () => {
    await switchRole(page, 'presales_wu');
    await setHud(page, SCENE_MAP['s03-presales-handover'], true);
    await openLF01(page);
    await clickDrawerTab(page, '售前资料交接');
    await page.waitForTimeout(6000);
    await scrollDrawer(page, 320);
    await page.waitForTimeout(5000);
    await scrollDrawer(page, 0);
    await helper.preparePlanningSubmitted();
  });

  // === S04: 项目经理张工 — 03 计划: 五级 WBS 树状计划 + 甘特图视图 ===
  await playScene(page, t0, timeline, 's04-plan-wbs-gantt', async () => {
    await switchRole(page, 'pm_zhang');
    await setHud(page, SCENE_MAP['s04-plan-wbs-gantt'], true);
    await openLF01(page);
    await clickDrawerTab(page, '计划与执行');
    await page.waitForTimeout(6000);
    // 切换 A1 交互式矢量甘特图视图
    const ganttBtn = page.locator('.ant-drawer .ant-segmented-item:has-text("甘特图"), .ant-drawer button:has-text("甘特图")').first();
    if (await ganttBtn.isVisible({ timeout: 4000 }).catch(() => false)) {
      await ganttBtn.scrollIntoViewIfNeeded();
      await ganttBtn.click();
      await page.waitForTimeout(7000);
    } else {
      await scrollDrawer(page, 400);
      await page.waitForTimeout(6000);
    }
  });

  // === S05: 项目经理张工 — AI 工作台与 22 项业务工具 ===
  await playScene(page, t0, timeline, 's05-ai-assistant', async () => {
    await closeDrawerIfOpen(page);
    await openMenu(page, 'AI 能力', 'AI 工作台');
    await page.waitForTimeout(6000);
    // 打开能力/工具列表抽屉如可见
    const capBtn = page.locator('button:has-text("能力"), button:has-text("工具"), button:has-text("技能")').first();
    if (await capBtn.isVisible({ timeout: 3000 }).catch(() => false)) {
      await capBtn.click();
      await page.waitForTimeout(6000);
      await closeDrawerIfOpen(page);
    }
  });

  // === S06: 质量总监李总监 — 我的待办四分类 + 独立审批放行进入执行 ===
  await playScene(page, t0, timeline, 's06-qa-gate-execution', async () => {
    await switchRole(page, 'qa_li');
    await setHud(page, SCENE_MAP['s06-qa-gate-execution'], true);
    await openMenu(page, '项目管理', '我的待办');
    await page.waitForTimeout(6000);
    const procTab = page.locator('.ant-tabs-tab:has-text("流程与审批")').first();
    if (await procTab.isVisible().catch(() => false)) {
      await procTab.click();
      await page.waitForTimeout(4500);
    }
    await helper.approvePlanningAndEnterExecution();
    await openLF01(page);
    await clickDrawerTab(page, '需求与治理');
    await page.waitForTimeout(5000);
  });

  // === S07: 研发执行王工 — RBAC 隔离 + PBS 全景看板 + 工程交付 + 实际工时 ===
  await playScene(page, t0, timeline, 's07-eng-pbs-delivery', async () => {
    await switchRole(page, 'eng_wang');
    await setHud(page, SCENE_MAP['s07-eng-pbs-delivery'], true);
    await openLF01(page);
    await clickDrawerTab(page, 'PBS全景看板');
    await page.waitForTimeout(6500);
    const bomBtn = page.locator('.ant-drawer :text("计划工单")').first();
    if (await bomBtn.isVisible().catch(() => false)) {
      await bomBtn.click().catch(() => {});
      await page.waitForTimeout(3500);
    }
    await clickDrawerTab(page, '工程交付');
    await page.waitForTimeout(5000);
    await scrollDrawer(page, 400);
    await page.waitForTimeout(3500);
    await clickDrawerTab(page, '实际工时');
    await page.waitForTimeout(4500);
  });

  // === S08: 质量总监李总监 — 交付包分栏工作台 (B2) + URS 全阶段偏差矩阵 (B4) ===
  await playScene(page, t0, timeline, 's08-qa-docs-urs', async () => {
    await switchRole(page, 'qa_li');
    await setHud(page, SCENE_MAP['s08-qa-docs-urs'], true);
    await openLF01(page);
    await clickDrawerTab(page, '需求与治理');
    // B2 交付包分栏
    const evTab = page.locator('.ant-drawer .ant-tabs-tab:has-text("证据版本")').first();
    await evTab.click();
    await page.waitForTimeout(1500);
    const chk = page.locator('.ant-drawer table tbody tr td input[type="checkbox"]').first();
    if (await chk.isVisible({ timeout: 3000 }).catch(() => false)) {
      await chk.click();
      await page.waitForTimeout(1500);
    }
    await page.waitForTimeout(8000);
    // B4 URS 偏差矩阵
    const ursTab = page.locator('.ant-drawer .ant-tabs-tab:has-text("URS与追踪")').first();
    await ursTab.click();
    await page.waitForTimeout(1200);
    const mBtn = page.locator('.ant-drawer .ant-segmented-item:has-text("全阶段偏差矩阵")').first();
    if (await mBtn.isVisible({ timeout: 3000 }).catch(() => false)) {
      await mBtn.click();
    }
    await page.waitForTimeout(10000);
  });

  // === S09: 财务经理陈经理 — 四算全景产品线 + 双毛利率对照 (B3) + 决算批准 ===
  await playScene(page, t0, timeline, 's09-finance-four-calc', async () => {
    await switchRole(page, 'fin_chen');
    await setHud(page, SCENE_MAP['s09-finance-four-calc'], true);
    await openLF01(page);
    await clickDrawerTab(page, '项目费用');
    await page.waitForTimeout(5000);
    const fmHead = page.locator('.ant-drawer :text("四算全景与 10 项工业成本差异矩阵")').first();
    await fmHead.scrollIntoViewIfNeeded().catch(() => {});
    await page.waitForTimeout(7000);
    const stlHead = page.locator('.ant-drawer :text("决算与回款 / 开票 / 双毛利率对照")').first();
    await stlHead.scrollIntoViewIfNeeded().catch(() => {});
    await page.waitForTimeout(8000);
  });

  // === S10: 05 收尾 → 06 关闭归档 (五域就绪度 100% + 独立关闭审批 + 锁定只读) ===
  await playScene(page, t0, timeline, 's10-closing-archive', async () => {
    await helper.prepareClosingReady();
    await switchRole(page, 'pm_zhang');
    await setHud(page, SCENE_MAP['s10-closing-archive'], true);
    await openLF01(page);
    await clickDrawerTab(page, '结项与移交');
    await page.waitForTimeout(9000);
    await helper.approveAndCloseProject();
    // 重新打开显示最终「06 关闭」归档只读状态
    await closeDrawerIfOpen(page);
    await openLF01(page);
    await page.waitForTimeout(7000);
    await scrollDrawer(page, 400);
    await page.waitForTimeout(4500);
  });

  // === S11: 总经理赵总 — 驾驶舱三联图 + 多项目组合看板 + 经营目标 ===
  await playScene(page, t0, timeline, 's11-executive-portfolio', async () => {
    await switchRole(page, 'boss_zhao');
    await setHud(page, SCENE_MAP['s11-executive-portfolio'], true);
    await openMenu(page, '项目管理', '项目驾驶舱');
    await page.waitForTimeout(7000);
    await openMenu(page, '项目管理', '项目组合看板');
    await page.waitForTimeout(7500);
    await openMenu(page, '项目管理', '经营目标看板');
    await page.waitForTimeout(7500);
  });

  // === S12: 收官卡片 ===
  await playScene(page, t0, timeline, 's12-outro', async () => {
    await page.waitForTimeout(1000);
  });

  await context.close();
  await browser.close();

  const rawFiles = fs.readdirSync(rawDir).filter((f) => f.endsWith('.webm'));
  if (!rawFiles.length) throw new Error('未找到录屏文件 raw/*.webm');
  timeline.raw_video = path.join(rawDir, rawFiles[0]);
  fs.writeFileSync(path.join(OUT_DIR, 'timeline.json'), JSON.stringify(timeline, null, 2));
  console.log('RECORD_DONE:', timeline.raw_video);
  console.log('PAGE_ERRORS:', JSON.stringify(pageErrors));
  console.log('API_ERRORS:', JSON.stringify(apiErrors));
  if (pageErrors.length || apiErrors.length) process.exitCode = 1;
}

main().catch((e) => { console.error('RECORD_FATAL:', e); process.exit(1); });
