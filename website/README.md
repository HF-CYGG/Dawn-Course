# 破晓课程表 · 从破晓到星夜

本目录采用 **Vite + TypeScript** 模块化构建，输出纯静态产物至 `dist/`（`base: './'`，可直接托管至任意子路径或静态站点服务）。

## 目录结构

- `index.html`、`404.html`：主站与电影级 2.5D 404 多入口模板。
- `src/styles/`：统一设计令牌（`tokens.css`）、基础排版与三态按压（`base.css`）、克制的 Liquid Glass 材质（`glass.css`）和六大叙事章节样式（`sections.css`）。
- `src/phone/`：`DawnPhone` 22 屏真实 Android 界面 ES 模块，支持**增量 DOM 更新快路径**（拖动时间轴/切换主题壁纸不重建 `innerHTML`）。
- `src/effects/`：桌面端 `Lenis` + `GSAP ScrollTrigger` 滚动编排、Canvas 2D 实时昼夜大气粒子（光尘/飞鸟/丁达尔光束/星夜流星）、Odometer 滚轮数字、弹簧分段滑块与磁吸微交互。
- `src/sections/`：2.5D 首屏（`HeroSection.ts`）、Sticky 课表与拖拽调课游乐场（`TimetableStage.ts`）、FLIP 魔术导入（`ImportSection.ts`）、旅行风景盒与五通道互传忙闲（`CraftSection.ts`）、3D 透视画廊（`GallerySection.ts`）和 FAQ / 星夜下载区（`DownloadSection.ts`）。
- `src/easterEggs/`：独立触发的 **Bayer 4×4 抖动昼夜像素校园**（`PixelCampusModal.ts`）与按需懒加载 `matter-js` 的**放假重力课表**（`GravityEasterEgg.ts`）。
- `public/art/`：校园原画、透明前景层、`thumbs/` 轻量缩略图与 `blur/` 预模糊图。

## 本地开发与构建

```bash
cd website
npm install
npm run dev      # 本地热更新开发
npm run build    # TypeScript 类型检查 + 产出纯静态 dist/
npm run preview  # 预览 dist/ 生产产物
```

`matter-js` 已拆分为独立懒加载 chunk（`assets/matter-easter-egg-*.js`），仅在用户点击「放假模式 / 放假重力课表」时才会加载，不影响首屏速度。

## 交互与性能亮点

- **连续自然滚动**：移除原有的 `dc-paged` 强制分页劫持，桌面端使用 `Lenis` 平滑阻尼滚动，移动端与减弱动效模式保持 100% 原生滚动，完整恢复 `Ctrl+F` 与自由选字。
- **2.5D 景深与星轨时间仪**：首屏与 `404.html` 均采用 `z-scene` + 巨型标题/404 + `z-near` 透明前景层夹层视差；星夜模式点击天空可召唤流星。
- **趣味互动**：早八闹钟提前 `<= 10 min` 会颤抖吐槽，未来 7 天支持 3D 翻牌跳过；「大学物理实验」支持直接抓起拖拽调课并触发微纸屑爆发；导入页支持散落卡片 GSAP Flip 磁吸组装。
- **无障碍与性能护栏**：支持 `prefers-reduced-motion`、`prefers-reduced-transparency` 回退，离屏 Canvas 自动暂停，壁纸缩略图与下载区星夜原画按需懒加载。

## Android 视觉依据

网页页面、卡片和组件以 Android 生产源码为准。演示使用合成课表和 10 节自定义作息。真实系统动态取色、字体和启动器显示可能因设备而异。

| 网页演示 | Android 生产源码（相对于本文件） |
| --- | --- |
| 主导航、周表、今日、课程详情、调课与编辑 | [DawnFeatureNavigation.kt](../app/src/main/java/com/dawncourse/app/DawnFeatureNavigation.kt)、[TimetableScreen.kt](../feature/timetable/src/main/java/com/dawncourse/feature/timetable/TimetableScreen.kt)、[TodayTimetable.kt](../feature/timetable/src/main/java/com/dawncourse/feature/timetable/TodayTimetable.kt)、[CourseDetailSheet.kt](../feature/timetable/src/main/java/com/dawncourse/feature/timetable/CourseDetailSheet.kt)、[CourseActionSnapSheet.kt](../feature/timetable/src/main/java/com/dawncourse/feature/timetable/CourseActionSnapSheet.kt)、[CourseEditorScreen.kt](../feature/timetable/src/main/java/com/dawncourse/feature/timetable/CourseEditorScreen.kt) |
| 闹钟、横向桌面小组件 | [SmartAlarmRoute.kt](../feature/alarm/src/main/java/com/dawncourse/feature/alarm/SmartAlarmRoute.kt)、[WidgetSchemeC.kt](../feature/widget/src/main/java/com/dawncourse/feature/widget/WidgetSchemeC.kt)、[WidgetTheme.kt](../feature/widget/src/main/java/com/dawncourse/feature/widget/WidgetTheme.kt) |
| 导入、解析预览、同步审阅 | [ImportScreen.kt](../feature/import/src/main/java/com/dawncourse/feature/import_module/ImportScreen.kt)、[ImportReviewComponents.kt](../feature/import/src/main/java/com/dawncourse/feature/import_module/ImportReviewComponents.kt)、[QidiAutoSyncScreen.kt](../feature/import/src/main/java/com/dawncourse/feature/import_module/QidiAutoSyncScreen.kt) |
| 外观、设置、备份与同步、多课表 | [SettingsAppearanceSection.kt](../feature/settings/src/main/java/com/dawncourse/feature/settings/SettingsAppearanceSection.kt)、[SettingsScreen.kt](../feature/settings/src/main/java/com/dawncourse/feature/settings/SettingsScreen.kt)、[SettingsDataSyncSection.kt](../feature/settings/src/main/java/com/dawncourse/feature/settings/SettingsDataSyncSection.kt)、[DawnSyncSheet.kt](../core/ui/src/main/java/com/dawncourse/core/ui/components/DawnSyncSheet.kt)、[ProfileManagementScreen.kt](../feature/settings/src/main/java/com/dawncourse/feature/settings/ProfileManagementScreen.kt) |
| 共享、接收、空闲时间 | [TransferRoute.kt](../feature/transfer/src/main/java/com/dawncourse/feature/transfer/TransferRoute.kt)、[TransferImportPreview.kt](../feature/transfer/src/main/java/com/dawncourse/feature/transfer/TransferImportPreview.kt)、[AvailabilityRoute.kt](../feature/availability/src/main/java/com/dawncourse/feature/availability/AvailabilityRoute.kt) |
| 颜色与通用卡片 | [Theme.kt](../core/ui/src/main/java/com/dawncourse/core/ui/theme/Theme.kt)、[DawnDesignTokens.kt](../core/ui/src/main/java/com/dawncourse/core/ui/theme/DawnDesignTokens.kt)、[DawnDialogComponents.kt](../core/ui/src/main/java/com/dawncourse/core/ui/components/DawnDialogComponents.kt)、[CourseColorUtils.kt](../core/ui/src/main/java/com/dawncourse/core/ui/util/CourseColorUtils.kt) |

## 图层与演示接口

- 首屏由校园原画、前景文字和 `DawnPhone` 手机演示三层组成。样机保持正面，轻视差只作用于校园原画。时间轴默认 `07:50`，从 `05:30` 到 `22:00` 以 5 分钟为步长，同步更换校园光线、手机壁纸、明暗主题与状态栏时间。窄屏采用纵向取景，时间轴放在样机上方。
- 故事章节分别持有自己的课表、主题和桌面小组件实例。画廊按分类展示独立的只读实例，放大预览也有自己的实例。换分类时释放旧实例。
- `DawnPhone.mount(host, options)` 的 `host` 由调用方提供宽度。手机宽高比约为 `0.49`，横向小组件约为 `1.62`。

| 参数 | 用途 |
| --- | --- |
| `view` | 默认 `week`。可展示 `today`、`detail`、`adjust`、`add`、`alarm`、`notify`、`import`、`school`、`generic`、`files`、`sync`、`change`、`records`、`appearance`、`transfer`、`receive`、`availability`、`backup`、`settings`、`profiles`、`widget`。 |
| `theme` | `light` 或 `dark`，默认 `light`。 |
| `wallpaper` | `morning`、`noon`、`sunset`、`night`、`sakura`、`forest` 或 `none`，默认 `none`。 |
| `minutes` | 一天内的分钟数 `0–1439`，默认 `470`，对应 `07:50`。 |
| `interactive` | 默认为 `false`。故事区可按界面开启示例操作，例如切周、查看课程、调整本周的一节课或切换小组件的今日和明日。 |

网站演示不能登录教务系统，也不承载、保存或上传真实校园数据。只使用内置示例和当前页面内的交互状态，各章节的示例互不影响。

## 章节分页

- 首页、功能、周课表、导入、外观、分享、忙闲比对、数据与隐私、画廊、常见问题和下载依次呈现。底部可点击「上一页」「下一页」，也可以通过章节选择器直达。快速同向操作会顺序补一次相邻翻页，反向、章节选择或浏览器返回会替换待处理的请求。链接继续使用对应的 URL 片段。
- 用滚轮、触控板、非控件区域的上下滑动，或键盘方向键和 PageUp／PageDown 翻页。长内容先在章节内滚动，到边界后另一次操作才翻页。触摸拖动可预览相邻章节，拉动距离或释放速度达到条件才翻页，慢拖不足或反向撤回会回到原页。输入、横向预览、手机内滚动、文本选择、缩放和原生弹窗保留各自的操作方式。
- `site.js` 为页面根节点维护 `dc-paged`，为现有章节维护 `dc-page` 和 `dc-page--active`，章节的演示实例、控件状态及滚动位置在切换时保留。锚点链接可把目标章节滚回指定位置。故事继续挂载在原有 `#stories` 容器内，通过继承的 `--dc-pager-space` 为分页控件留位。
- 章节跟手和收尾只更新可见两页的位移。常规翻页使用 Web Animations API 和原生 CSS 编排组件入场，跟手提交或反向接管沿用已经露出的画面。减弱动效时即时切换。禁用 JavaScript 或缺少容器尺寸、`inert` 或分页外框所需能力时，页面仍可连续阅读并通过锚点导航。双击 `dist/index.html` 仍可本地浏览，无需构建。

## 独立静态托管

将完整 `dist/` 作为独立 Sites 源码目录的静态产物，托管清单使用 `static.directory` 为 `dist`。源码与托管清单都应在独立站点目录维护。确定正式站点地址后，可在部署来源中补齐社交卡片图片的绝对地址。404 由静态托管方作为错误页返回。

更换发行版本时，同步更新首页版本号、三个安装包地址和大小、校验文件及版本说明地址。二维码使用最新版固定入口，常规版本更新不需要重新生成。
