import { defineConfig } from 'vitepress'
import { withMermaid } from 'vitepress-plugin-mermaid'
import { siteMeta, publishedNav, publishedSidebar } from './published-nav.mjs'

const rawBase = process.env.DOCS_BASE || '/'
const base = rawBase.endsWith('/') ? rawBase : `${rawBase}/`

export default withMermaid(
  defineConfig({
    base,
    lang: 'zh-CN',
    title: siteMeta.title || 'HC-PMS 共识文档',
    description: siteMeta.description || '精选发布的产品共识文档库',
    lastUpdated: false,
    cleanUrls: true,
    ignoreDeadLinks: [/^\/assets\//],

    mermaid: {
      theme: 'default',
      securityLevel: 'loose',
      flowchart: { htmlLabels: true, curve: 'basis' },
      sequence: { actorMargin: 45, messageMargin: 35, useMaxWidth: true },
    },

    themeConfig: {
      nav: publishedNav,
      sidebar: {
        '/posts/': publishedSidebar,
        '/archive': publishedSidebar,
      },
      socialLinks: siteMeta.repoUrl
        ? [{ icon: 'github', link: siteMeta.repoUrl }]
        : [],
      search: {
        provider: 'local',
        options: {
          translations: {
            button: { buttonText: '搜索文档', buttonAriaLabel: '搜索文档' },
            modal: {
              noResultsText: '未找到相关内容',
              resetButtonTitle: '清除检索条件',
              footer: { selectText: '选择', navigateText: '切换', closeText: '关闭' },
            },
          },
        },
      },
      outline: { label: '本页目录', level: [2, 3] },
      docFooter: { prev: '上一篇', next: '下一篇' },
      returnToTopLabel: '返回顶部',
      sidebarMenuLabel: '文档导航',
      darkModeSwitchLabel: '深色模式',
      footer: {
        message: '基于 VitePress + Mermaid 构建 · 由 white-list 清单选择性发布',
        copyright: `Copyright © 2026 ${siteMeta.author || '红创 HC-PMS'}`,
      },
    },
  })
)
