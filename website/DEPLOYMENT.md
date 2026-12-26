# 官网部署、构建与故障排查

官网位于仓库 `website/`，是 Vite 6 + TypeScript 的纯静态站点，通过独立工作流 `.github/workflows/deploy-website.yml`（名称 `Website · Deploy`）发布到 GitHub Pages：<https://hf-cygg.github.io/Dawn-Course/>

## 本地开发与构建

```bash
cd website
npm ci            # 严格按 package-lock.json 安装
npm run dev       # 开发服务器
npm run build     # tsc 类型检查 + vite build，产物在 dist/
npm run preview   # 预览 dist/
```

- Node 版本：22（与 CI 一致）。
- `vite.config.ts` 使用 `base: './'`，所有资源为相对路径，因此同一份产物可部署在 `/Dawn-Course/` 子路径、自定义域名根路径或本地目录。
- `404.html` 内含小段脚本：在 `*.github.io` 下自动把 `<base>` 指向 `/仓库名/`，保证任意深度的未知路径都能正确加载资源与返回首页；自定义域名下指向 `/`。

## 部署流程

1. push 到 `main` 且改动命中 `website/**` 或工作流自身，触发 `Website · Deploy`；也可在 Actions 页面手动 `Run workflow`（仅 `main` 会部署）。
2. `build` Job：`npm ci` → `npm run build` → 仅上传 `website/dist` 作为 Pages 产物。
3. `deploy` Job：使用 `github-pages` Environment 部署，仅该 Job 持有 `pages: write` 与 `id-token: write`。
4. PR 只运行 `build`（类型检查与构建校验），不部署。
5. 并发组 `dawn-course-website`（`cancel-in-progress: false`）：不会中断正在进行的部署，排队中的旧运行会被最新提交替换。

不创建 `gh-pages` 分支，不提交构建产物，不使用 PAT。

## 与 Android 工作流的隔离

| 工作流 | 官网改动时 | 说明 |
| --- | --- | --- |
| Website · Deploy | 运行 | 仅 `website/**` 与自身变更触发 |
| Android CI | 触发后由 `changes` Job 判定 `android_build=false`，各重任务仅输出跳过提示 | 保留 `build` 等 Required Check 的状态上报，不改动 |
| CodeQL | `website/**/*.ts` 会使 `js_ts=true`，仅执行 JS/TS 扫描，不执行 Java/Kotlin | 属于安全扫描，不是 Android 构建 |
| Android Release / Mirrors / Reconcile / main-mirrors | 不受影响（Tag、Release、定时、手动触发） | `main-mirrors` 为全量代码镜像，随 main 推送运行，与官网无关 |

并发组互相独立：`dawn-course-website` 与 `android-ci-*`、`codeql-*`、`android-release-*` 无重叠。

## 需要人工完成的 GitHub 设置

1. **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**。
2. **Settings → Environments → github-pages**：确认存在；建议将 Deployment branches 限制为 `main`。
3. 若 `main` 有分支保护：无需把 `Website · Deploy` 设为 Required Check（它按路径触发，未命中时不会出现，设为必需会阻塞无关 PR）。
4. 绑定自定义域名时：在 Pages 设置中填写域名并按提示配置 DNS；无需修改代码。

## 故障排查

- **Pages 部署报 `Get Pages site failed` / 404**：未将 Source 设为 GitHub Actions（见上）。
- **deploy Job 被 Environment 规则拒绝**：检查 `github-pages` 的分支规则是否允许 `main`。
- **构建失败**：本地执行 `npm ci && npm run build` 复现；网站构建失败不会影响 Android 工作流。
- **页面空白或资源 404**：检查产物中是否出现以 `/` 开头的绝对路径；新增资源请使用相对路径，或经 `new URL('./x', document.baseURI)` 引用。
- **旧版本覆盖新版本**：由并发组保证，仍可在 Actions 中手动重新运行最新一次部署。
