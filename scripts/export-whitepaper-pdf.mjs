#!/usr/bin/env node
// 将 docs/pms/HC-PMS-产品功能白皮书.md 导出为高质量中文 PDF（含 Mermaid 泳道图矢量渲染）.
// 用法: node scripts/export-whitepaper-pdf.mjs [--in <md>] [--out <pdf>]

import fs from 'fs';
import path from 'path';
import { execFileSync } from 'child_process';
import { fileURLToPath } from 'url';
import { createRequire } from 'module';

const require = createRequire(import.meta.url);
const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const { chromium } = require('playwright');

const args = process.argv.slice(2);
const argValue = (flag, fallback) => {
  const i = args.indexOf(flag);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};

const REPO = path.resolve(__dirname, '..');
const IN_MD = path.resolve(argValue('--in', path.join(REPO, 'docs/pms/HC-PMS-产品功能白皮书.md')));
const OUT_PDF = path.resolve(argValue('--out', path.join(REPO, 'outputs/pms-role-training/HC-PMS-产品功能白皮书与分角色操作手册.pdf')));
const WORK_DIR = path.join(path.dirname(OUT_PDF), 'pdf-build');
const HEADLESS_SHELL = '/Users/a123/Library/Caches/ms-playwright/chromium_headless_shell-1255/chrome-headless-shell-mac-x64/chrome-headless-shell';

const PRINT_CSS = `
  @page {
    size: A4;
    margin: 18mm 14mm 18mm 14mm;
  }
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0;
    font-family: "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", -apple-system, sans-serif;
    font-size: 9.8pt;
    line-height: 1.68;
    color: #1e293b;
    background: #ffffff;
  }
  .cover {
    padding: 28mm 14mm 20mm;
    border-radius: 12px;
    background: linear-gradient(145deg, #0f172a 0%, #1e3a5f 58%, #1d4ed8 100%);
    color: #f8fafc;
    margin-bottom: 14mm;
    page-break-after: always;
    min-height: 238mm;
    display: flex;
    flex-direction: column;
    justify-content: space-between;
  }
  .cover-eyebrow {
    font-size: 10pt; font-weight: 700; letter-spacing: 2.5px;
    color: #93c5fd; margin-bottom: 10mm;
  }
  .cover-title {
    font-size: 23.5pt; font-weight: 700; line-height: 1.38;
    margin: 0 0 8mm; color: #ffffff;
  }
  .nowrap { white-space: nowrap; }
  .cover-sub {
    font-size: 12.5pt; line-height: 1.75; color: #cbd5e1;
    max-width: 92%;
  }
  .cover-meta {
    border-top: 1px solid rgba(148, 163, 184, 0.35);
    padding-top: 7mm;
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 5mm 10mm;
    font-size: 9.2pt;
    color: #e2e8f0;
  }
  .cover-meta strong { color: #93c5fd; display: block; margin-bottom: 1.5mm; font-size: 8.5pt; }
  .cover-badges { display: flex; flex-wrap: wrap; gap: 3mm; margin-top: 8mm; }
  .cover-badge {
    padding: 1.8mm 4.5mm; border-radius: 999px; font-size: 8.5pt; font-weight: 600;
    background: rgba(255, 255, 255, 0.14); border: 1px solid rgba(255, 255, 255, 0.28);
    color: #f8fafc;
  }
  article > h1:first-child { display: none; }
  h2 {
    font-size: 15.5pt; font-weight: 700; color: #0f172a;
    margin: 12mm 0 4.5mm; padding-bottom: 2.2mm;
    border-bottom: 2px solid #2563eb;
    page-break-after: avoid;
  }
  h3 {
    font-size: 12pt; font-weight: 700; color: #1e3a8a;
    margin: 7.5mm 0 3mm;
    padding-left: 3mm;
    border-left: 3.5px solid #3b82f6;
    page-break-after: avoid;
  }
  h4 {
    font-size: 10.2pt; font-weight: 700; color: #0f172a;
    margin: 5mm 0 2mm;
    page-break-after: avoid;
  }
  p { margin: 2.2mm 0; text-align: justify; }
  ul, ol { margin: 2mm 0 3.5mm; padding-left: 6mm; }
  li { margin: 1.2mm 0; }
  hr {
    border: none; border-top: 1px solid #e2e8f0;
    margin: 6mm 0;
  }
  blockquote {
    margin: 3.5mm 0; padding: 3.2mm 4.5mm;
    background: #eff6ff; border-left: 3.5px solid #2563eb;
    border-radius: 0 6px 6px 0; color: #1e3a5f;
    break-inside: avoid;
  }
  blockquote p { margin: 1.2mm 0; }
  code {
    font-family: "SF Mono", "Menlo", monospace;
    font-size: 8.6pt; padding: 0.4mm 1.5mm;
    background: #f1f5f9; border-radius: 3px; color: #0f172a;
  }
  table {
    width: 100%; border-collapse: collapse; margin: 3.5mm 0 5mm;
    font-size: 8.9pt; line-height: 1.55;
    table-layout: fixed;
    break-inside: auto;
  }
  thead { display: table-header-group; }
  tr { break-inside: avoid; }
  th, td {
    border: 1px solid #cbd5e1;
    padding: 2.4mm 3mm;
    text-align: left;
    vertical-align: top;
    word-wrap: break-word;
    overflow-wrap: break-word;
  }
  th {
    background: #f1f5f9; font-weight: 700; color: #0f172a;
  }
  tbody tr:nth-child(even) td { background: #f8fafc; }
  .swimlane-box {
    margin: 4mm 0 6.5mm;
    padding: 3.5mm;
    border: 1px solid #dbeafe;
    border-radius: 8px;
    background: #ffffff;
    text-align: center;
    break-inside: avoid;
  }
  .swimlane-box img {
    max-width: 100%;
    max-height: 218mm;
    width: auto;
    height: auto;
    object-fit: contain;
    display: block;
    margin: 0 auto;
  }
  .swimlane-section {
    break-inside: avoid;
    page-break-inside: avoid;
  }
  .swimlane-cap {
    margin-top: 2mm;
    font-size: 8pt;
    color: #64748b;
  }
`;

function renderMermaidDiagrams(mdText) {
  const puppeteerCfgPath = path.join(WORK_DIR, 'puppeteer-config.json');
  const mermaidCfgPath = path.join(WORK_DIR, 'mermaid-config.json');
  fs.writeFileSync(puppeteerCfgPath, JSON.stringify({
    executablePath: HEADLESS_SHELL,
    args: ['--no-sandbox', '--disable-setuid-sandbox'],
  }, null, 2));
  fs.writeFileSync(mermaidCfgPath, JSON.stringify({
    theme: 'base',
    themeVariables: {
      fontFamily: '"PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif',
      fontSize: '14px',
      primaryColor: '#eff6ff',
      primaryTextColor: '#0f172a',
      primaryBorderColor: '#3b82f6',
      lineColor: '#475569',
      secondaryColor: '#f0fdf4',
      tertiaryColor: '#f8fafc',
      clusterBkg: '#f8fafc',
      clusterBorder: '#94a3b8',
    },
    flowchart: {
      htmlLabels: false,
      curve: 'basis',
      padding: 16,
      nodeSpacing: 36,
      rankSpacing: 46,
    },
  }, null, 2));

  let idx = 0;
  const regex = /```mermaid\s*\n([\s\S]*?)```/g;
  return mdText.replace(regex, (_, code) => {
    idx += 1;
    const mmdFile = path.join(WORK_DIR, `diagram-${idx}.mmd`);
    const pngFile = path.join(WORK_DIR, `diagram-${idx}.png`);
    // A4 竖版中超宽 LR 泳道图文字会缩小，导出 PDF 时自动改为 TD 纵排提升可读性
    const oriented = code.trim().replace(/^flowchart\s+LR\b/, 'flowchart TD');
    fs.writeFileSync(mmdFile, oriented + '\n', 'utf8');
    execFileSync('/usr/local/bin/mmdc', [
      '-i', mmdFile,
      '-o', pngFile,
      '-p', puppeteerCfgPath,
      '-c', mermaidCfgPath,
      '-b', 'white',
      '-s', '2',
      '-w', '1400',
    ], { stdio: 'inherit' });
    console.log(`[mermaid] 渲染泳道图 #${idx} -> ${pngFile} (${(fs.statSync(pngFile).size / 1024).toFixed(1)} KB)`);
    return `\n<div class="swimlane-box"><img src="file://${pngFile}" alt="业务泳道图 ${idx}" /><div class="swimlane-cap">图 ${idx}：HC-PMS 跨角色业务协作泳道图（矢量高清导出）</div></div>\n`;
  });
}

async function main() {
  fs.mkdirSync(WORK_DIR, { recursive: true });
  fs.mkdirSync(path.dirname(OUT_PDF), { recursive: true });

  const rawMd = fs.readFileSync(IN_MD, 'utf8');
  const processedMd = renderMermaidDiagrams(rawMd);
  const processedMdPath = path.join(WORK_DIR, 'whitepaper-processed.md');
  fs.writeFileSync(processedMdPath, processedMd, 'utf8');

  const bodyHtmlPath = path.join(WORK_DIR, 'body.html');
  execFileSync('/usr/local/bin/pandoc', [
    processedMdPath,
    '-f', 'gfm',
    '-t', 'html5',
    '--wrap=none',
    '-o', bodyHtmlPath,
  ]);
  const bodyHtml = fs.readFileSync(bodyHtmlPath, 'utf8')
    .replace(/\*\*“([^”]+)”\*\*/g, '<strong>“$1”</strong>')
    .replace(/\*\*「([^」]+)」\*\*/g, '<strong>「$1」</strong>')
    .replace(/(<h3[^>]*>泳道图[\s\S]*?<\/h3>\s*<div class="swimlane-box">[\s\S]*?<\/div>\s*<\/div>)/g, '<section class="swimlane-section">$1</section>');

  const fullHtml = `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>红创工业项目管理系统（HC-PMS）产品功能白皮书与分角色操作手册</title>
  <style>${PRINT_CSS}</style>
</head>
<body>
  <section class="cover">
    <div>
      <div class="cover-eyebrow">HC-PMS · PRODUCT WHITEPAPER &amp; ROLE PLAYBOOK</div>
      <h1 class="cover-title">红创工业项目管理系统<span class="nowrap">（HC-PMS）</span><br/>产品功能白皮书与分角色操作手册</h1>
      <p class="cover-sub">从真实使用者视角出发，完整拆解工业装备与非标产线交付全周期的五大跨角色协作泳道与七大岗位日常实战操作，零技术门槛，可直接用于客户部署培训、岗位赋能与管理宣贯。</p>
      <div class="cover-badges">
        <span class="cover-badge">5 张跨角色业务泳道图</span>
        <span class="cover-badge">7 大岗位操作手册</span>
        <span class="cover-badge">双主线真实案例贯穿</span>
        <span class="cover-badge">零技术术语 · 业务直读</span>
      </div>
    </div>
    <div class="cover-meta">
      <div><strong>适用对象</strong>总经理 / PMO、售前、项目经理、工程执行、质量评审、财务成本、业务管理员</div>
      <div><strong>贯穿示范案例</strong>HC-2026-EP08 华能新能源二期制浆整线项目<br/>HC-2026-PS09 宁德时代四期视觉检测单元</div>
      <div><strong>编制日期</strong>2026 年 12 月 24 日（标杆升级版）</div>
      <div><strong>验证状态</strong>全 7 角色实测通过 · 附 8m26s 刷新版实操视频与 4m23s 升级专题视频</div>
    </div>
  </section>
  <article>${bodyHtml}</article>
</body>
</html>`;

  const htmlPath = path.join(WORK_DIR, 'whitepaper.html');
  fs.writeFileSync(htmlPath, fullHtml, 'utf8');

  const browser = await chromium.launch({
    headless: true,
    executablePath: HEADLESS_SHELL,
  });
  const page = await browser.newPage();
  await page.goto('file://' + htmlPath, { waitUntil: 'networkidle' });
  await page.pdf({
    path: OUT_PDF,
    format: 'A4',
    printBackground: true,
    displayHeaderFooter: true,
    headerTemplate: '<div style="width:100%;font-size:8px;color:#64748b;padding:0 14mm;display:flex;justify-content:space-between;font-family:\'PingFang SC\',sans-serif;"><span>红创工业项目管理系统（HC-PMS）</span><span>产品功能白皮书与分角色操作手册</span></div>',
    footerTemplate: '<div style="width:100%;font-size:8px;color:#64748b;padding:0 14mm;display:flex;justify-content:space-between;font-family:\'PingFang SC\',sans-serif;"><span>客户部署培训与业务宣贯版</span><span>第 <span class="pageNumber"></span> / <span class="totalPages"></span> 页</span></div>',
    margin: { top: '18mm', bottom: '18mm', left: '14mm', right: '14mm' },
  });
  await browser.close();

  const sizeMb = fs.statSync(OUT_PDF).size / (1024 * 1024);
  console.log(`✅ PDF 导出成功: ${OUT_PDF} (${sizeMb.toFixed(2)} MiB)`);
}

main().catch((err) => {
  console.error('[PDF导出失败]', err);
  process.exit(1);
});
