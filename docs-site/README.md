# HC-PMS 选择性发布文档站（VitePress + Mermaid）

这是一个独立于主仓库 `package.json` 的轻量文档博客站点，用来把仓库内选中的 `.md` 文档渲染成清爽的 GitHub 风格网页（支持**原生 Mermaid 架构/时序图、中文全文检索、深色模式与白名单隔离**）。

## 1. 本地预览与生成静态包

```bash
cd docs-site
npm install          # 仅首次需要
npm run dev          # 热更新预览（http://localhost:5173）
npm run build        # 生成静态网页包：docs-site/src/.vitepress/dist/
npm run preview      # 预览已生成的静态包（http://localhost:4173）
```

## 2. 如何选择性发布文档

只需要编辑 [published.json](published.json)：

- 想**发布**某篇文档：将其设为 `"published": true`（或新增一条 `{ slug, source, title, category, audience, date, featured, summary, published: true }`）。
- 想**撤下/隐藏**某篇文档：改为 `"published": false`，重新运行 `npm run build` 即会彻底从站点与构建产物中移除。
- **内部死链自动安全降级**：若已发布文档里链接了未发布的内部文档，同步脚本会自动降级为纯文字「（内部文档，未公开）」，绝不泄露或导致构建失败；若引用了本地图片，会自动复制到 `public/assets/`。

## 3. 后续发布到 GitHub Pages（随时可启用）

确定目标仓库后，将该仓库设为 GitHub Pages Source = `GitHub Actions`，添加 `.github/workflows/docs.yml`：

```yaml
name: Deploy Docs Site
on:
  push:
    branches: [main]
    paths: ["docs/**", "docs-site/**"]
  workflow_dispatch:
permissions:
  contents: read
  pages: write
  id-token: write
jobs:
  build:
    runs-on: ubuntu-latest
    defaults:
      run:
        working-directory: docs-site
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with:
          node-version: 20
      - run: npm install
      - run: DOCS_BASE=/hc-pms/ npm run build
      - uses: actions/upload-pages-artifact@v3
        with:
          path: docs-site/src/.vitepress/dist
  deploy:
    needs: build
    runs-on: ubuntu-latest
    environment:
      name: github-pages
      url: ${{ steps.deployment.outputs.page_url }}
    steps:
      - id: deployment
        uses: actions/deploy-pages@v4
```

> 若发布到独立个人博客根域名（如 `<username>.github.io`），将 `DOCS_BASE=/hc-pms/` 改为 `DOCS_BASE=/` 即可。
