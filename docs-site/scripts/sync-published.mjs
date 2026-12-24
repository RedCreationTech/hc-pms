import fs from 'node:fs'
import path from 'node:path'
import crypto from 'node:crypto'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const SITE_DIR = path.resolve(__dirname, '..')
const REPO_ROOT = path.resolve(SITE_DIR, '..')
const SRC_DIR = path.join(SITE_DIR, 'src')
const POSTS_DIR = path.join(SRC_DIR, 'posts')
const ASSETS_DIR = path.join(SRC_DIR, 'public', 'assets')
const VP_DIR = path.join(SRC_DIR, '.vitepress')
const NAV_OUT = path.join(VP_DIR, 'published-nav.mjs')

const manifest = JSON.parse(fs.readFileSync(path.join(SITE_DIR, 'published.json'), 'utf8'))
const site = manifest.site || {}
const rawBase = process.env.DOCS_BASE || '/'
const basePrefix = rawBase.endsWith('/') ? rawBase : `${rawBase}/`
const published = (manifest.docs || []).filter((d) => d.published === true)
const unpublishedCount = (manifest.docs || []).length - published.length

// Reset generated folders cleanly so unpublishing immediately removes old HTML/MD
fs.rmSync(POSTS_DIR, { recursive: true, force: true })
fs.rmSync(ASSETS_DIR, { recursive: true, force: true })
fs.mkdirSync(POSTS_DIR, { recursive: true })
fs.mkdirSync(ASSETS_DIR, { recursive: true })
fs.mkdirSync(VP_DIR, { recursive: true })

// Map absolute source file paths -> published slugs
const sourceToSlug = new Map()
for (const doc of published) {
  const abs = path.resolve(REPO_ROOT, doc.source)
  if (!fs.existsSync(abs)) {
    throw new Error(`[sync-published] 找不到源文件: ${doc.source}`)
  }
  sourceToSlug.set(abs, doc.slug)
}

function escapeYaml(str) {
  return JSON.stringify(String(str ?? ''))
}

function stripFrontmatter(md) {
  if (md.startsWith('---\n')) {
    const end = md.indexOf('\n---\n', 4)
    if (end !== -1) return md.slice(end + 5)
  }
  return md
}

function copyLocalAsset(absPath) {
  if (!fs.existsSync(absPath) || !fs.statSync(absPath).isFile()) return null
  const ext = path.extname(absPath).toLowerCase()
  const hash = crypto.createHash('sha1').update(absPath).digest('hex').slice(0, 8)
  const base = path.basename(absPath, ext).replace(/[^a-zA-Z0-9_-]/g, '_')
  const outName = `${base}-${hash}${ext}`
  fs.copyFileSync(absPath, path.join(ASSETS_DIR, outName))
  return `/assets/${outName}`
}

// Protect fenced code blocks from link rewriting
function transformMarkdown(rawMd, absSourcePath, doc) {
  const dir = path.dirname(absSourcePath)
  let body = stripFrontmatter(rawMd)

  // Extract fenced blocks (``` ... ```) so Mermaid/code stay untouched
  const fences = []
  body = body.replace(/```[\s\S]*?```/g, (block) => {
    const idx = fences.length
    fences.push(block)
    return `\u0000FENCE_${idx}\u0000`
  })

  // Rewrite markdown images ![alt](target)
  body = body.replace(/!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g, (match, alt, target) => {
    if (/^(https?:|data:|\/)/i.test(target)) return match
    const absImg = path.resolve(dir, decodeURIComponent(target.split('#')[0]))
    const copied = copyLocalAsset(absImg)
    if (copied) return `![${alt}](${copied})`
    return `> *（图：${alt || path.basename(target)} — 源文件未随发布包提供）*`
  })

  // Rewrite markdown links [label](target) — skip images (![...]) and already-rewritten /assets/ links
  body = body.replace(/(?<!!)\[([^\]]+)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g, (match, label, target) => {
    if (/^(https?:|mailto:|#|\/assets\/)/i.test(target)) return match
    const [rawPath, hashPart] = target.split('#')
    if (!rawPath) return match
    const absTarget = path.resolve(dir, decodeURIComponent(rawPath))
    const slug = sourceToSlug.get(absTarget)
    if (slug) {
      return `[${label}](/posts/${slug}${hashPart ? `#${hashPart}` : ''})`
    }
    // Check if it points to a viewable static asset (images / pdf)
    const ext = path.extname(absTarget).toLowerCase()
    const allowedAssets = new Set(['.png', '.jpg', '.jpeg', '.svg', '.gif', '.webp', '.pdf'])
    if (allowedAssets.has(ext) && fs.existsSync(absTarget) && fs.statSync(absTarget).isFile()) {
      const copied = copyLocalAsset(absTarget)
      if (copied) {
        const assetHref = `${basePrefix}${copied.replace(/^\/+/, '')}`
        return `<a href="${assetHref}" target="_blank" rel="noopener">${label}</a>`
      }
    }
    // Gracefully downgrade unpublished internal doc link so VitePress never hits dead links
    return `**${label}**（内部文档，未公开）`
  })

  // Escape Vue mustache syntax outside code blocks/inline code
  const inlineCodes = []
  body = body.replace(/`[^`\n]+`/g, (c) => {
    const idx = inlineCodes.length
    inlineCodes.push(c)
    return `\u0000CODE_${idx}\u0000`
  })
  body = body.replace(/\{\{/g, '\\{\\{')
  // Restore inline code
  body = body.replace(/\u0000CODE_(\d+)\u0000/g, (_, i) => inlineCodes[Number(i)])
  // Restore fenced blocks
  body = body.replace(/\u0000FENCE_(\d+)\u0000/g, (_, i) => fences[Number(i)])

  const metaBar = [
    `<div class="hc-post-meta">`,
    `  <span class="hc-badge">${doc.category || '文档'}</span>`,
    doc.audience ? `  <span class="hc-meta-item">适用对象：${doc.audience}</span>` : '',
    doc.date ? `  <span class="hc-meta-item">更新：${doc.date}</span>` : '',
    `</div>`,
    '',
  ].filter(Boolean).join('\n')

  // Insert meta badge right after the first H1 if present, else at top
  if (/^# .+\n/.test(body)) {
    body = body.replace(/^(# .+\n)/, `$1\n${metaBar}\n`)
  } else {
    body = `# ${doc.title}\n\n${metaBar}\n${body}`
  }

  const fm = [
    '---',
    `title: ${escapeYaml(doc.title)}`,
    `description: ${escapeYaml(doc.summary || '')}`,
    `date: ${escapeYaml(doc.date || '')}`,
    `category: ${escapeYaml(doc.category || '')}`,
    `audience: ${escapeYaml(doc.audience || '')}`,
    `outline: [2, 3]`,
    '---',
    '',
  ].join('\n')

  return fm + body
}

// Write each published post
for (const doc of published) {
  const abs = path.resolve(REPO_ROOT, doc.source)
  const raw = fs.readFileSync(abs, 'utf8')
  const transformed = transformMarkdown(raw, abs, doc)
  fs.writeFileSync(path.join(POSTS_DIR, `${doc.slug}.md`), transformed, 'utf8')
}

// Group by category for sidebar & archive
const categoryOrder = []
const byCategory = new Map()
for (const doc of published) {
  const cat = doc.category || '精选文档'
  if (!byCategory.has(cat)) {
    byCategory.set(cat, [])
    categoryOrder.push(cat)
  }
  byCategory.get(cat).push(doc)
}

const sidebar = categoryOrder.map((cat) => ({
  text: cat,
  collapsed: false,
  items: byCategory.get(cat).map((d) => ({
    text: d.title,
    link: `/posts/${d.slug}`,
  })),
}))

const featured = published.filter((d) => d.featured)
const homeCards = (featured.length ? featured : published).slice(0, 6)
const publishedBySlug = new Map(published.map((d) => [d.slug, d]))
const primaryHeroDoc =
  publishedBySlug.get('shangshui-integration-architecture') ||
  publishedBySlug.get('system-data-flow') ||
  published[0]
const primaryHeroLabel =
  primaryHeroDoc?.slug === 'shangshui-integration-architecture'
    ? '阅读集成架构总览'
    : primaryHeroDoc?.slug === 'system-data-flow'
      ? '阅读数据流全景'
      : '开始阅读'

// Generate blog home page
const indexMd = `---
layout: home
title: ${escapeYaml(site.title || 'HC-PMS 共识文档')}

hero:
  name: ${escapeYaml(site.title || 'HC-PMS 共识文档')}
  text: "用文档与图表建立共识"
  tagline: ${escapeYaml(site.subtitle || '')}
  actions:
    - theme: brand
      text: ${escapeYaml(primaryHeroLabel)}
      link: /posts/${primaryHeroDoc?.slug || ''}
    - theme: alt
      text: "浏览全部已发布 (${published.length})"
      link: /archive

features:
${homeCards.map((d) => `  - title: ${escapeYaml(d.title)}
    details: ${escapeYaml(d.summary || '')}
    link: /posts/${d.slug}
    linkText: "阅读全文"`).join('\n')}
---

<div class="hc-home-note">
  <h3>关于本站</h3>
  <p>本站由 <code>docs-site/published.json</code> 白名单驱动，<strong>仅打包标记为 <code>published: true</code> 的共识文档</strong>（当前已发布 <strong>${published.length}</strong> 篇，其余 <strong>${unpublishedCount}</strong> 篇内部草稿自动隔离）。支持全文检索、暗黑模式与原生 Mermaid 架构/时序图渲染。</p>
</div>
`
fs.writeFileSync(path.join(SRC_DIR, 'index.md'), indexMd, 'utf8')

// Generate blog archive page (chronological / categorized feed)
const archiveSections = categoryOrder.map((cat) => {
  const items = byCategory.get(cat)
    .slice()
    .sort((a, b) => String(b.date || '').localeCompare(String(a.date || '')))
    .map((d) => `
<a class="hc-archive-card" href="${basePrefix}posts/${d.slug}">
  <div class="hc-archive-top">
    <span class="hc-badge">${d.category || '文档'}</span>
    <span class="hc-archive-date">${d.date || ''}</span>
  </div>
  <div class="hc-archive-title">${d.title}</div>
  <div class="hc-archive-summary">${d.summary || ''}</div>
  <div class="hc-archive-foot">适用对象：${d.audience || '通用'} · <span>阅读 →</span></div>
</a>`)
    .join('\n')
  return `## ${cat}\n\n<div class="hc-archive-grid">\n${items}\n</div>\n`
}).join('\n')

const archiveMd = `---
title: "全部已发布文档"
outline: [2]
---

# 全部已发布文档

当前通过白名单共发布 **${published.length}** 篇共识文档，修改 \`docs-site/published.json\` 中的 \`published\` 开关即可随时增删。

${archiveSections}
`
fs.writeFileSync(path.join(SRC_DIR, 'archive.md'), archiveMd, 'utf8')

// Export generated nav/sidebar module
const navItems = [
  { text: '首页', link: '/' },
  { text: '文章归档', link: '/archive' },
]
if (publishedBySlug.has('shangshui-integration-architecture')) {
  navItems.push({ text: '集成架构总览', link: '/posts/shangshui-integration-architecture' })
}
if (publishedBySlug.has('business-process-guide')) {
  navItems.push({ text: '业务过程详解', link: '/posts/business-process-guide' })
}
if (publishedBySlug.has('system-data-flow')) {
  navItems.push({ text: '数据流全景', link: '/posts/system-data-flow' })
}

const navModule = `// Auto-generated by scripts/sync-published.mjs — do not edit manually
export const siteMeta = ${JSON.stringify(site, null, 2)}
export const publishedCount = ${published.length}
export const publishedSidebar = ${JSON.stringify(sidebar, null, 2)}
export const publishedNav = ${JSON.stringify(navItems, null, 2)}
`
fs.writeFileSync(NAV_OUT, navModule, 'utf8')

console.log(`[sync-published] 已同步 ${published.length} 篇已发布文档（隔离未发布 ${unpublishedCount} 篇）`)
