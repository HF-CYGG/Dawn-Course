# Dawn-Course UI、动效与交互设计规范（Project Rules）

> **适用项目**：Dawn-Course（破晓课程表，Kotlin 2.2 + Jetpack Compose Material 3，`core/ui` + `feature/*`） **适用对象**：Codex / Claude Code / Cursor / Antigravity 等 AI 编程代理与人类贡献者 **权威优先级**：本规范以 **FlClash**（`prism_ui` 四层材质、iOS 实测弹簧参数、三态按压反馈与 120Hz 渲染规范）为**设计参照的优先基准**；融合 9 项外部设计工程实践（Liquid Glass、UI Moments、App Animation、Continuity Craft、Bluma、Apple Design Skill、Stringers、ScreenBench、Emil Kowalski Skills）补充空间连续性、组件动词分类、无障碍红线、防多屏漂移与验收审查流程。**外部设计参考冲突时优先参考 FlClash。必须服从用户授权、现有架构、安全、系统尺寸及无障碍约束。**

---

## 0. 代理执行铁律（AI Agent Hard Rules）

本规范适用于新增或改动的 Android UI、应用导航、`core/ui`、`feature` 页面及受影响设计系统。存量偏差随相应获授权任务逐项整改。既有保护、系统尺寸和无障碍约束继续适用。

`core/ui/scaffold/`、`core/ui/motion/`、`DawnSprings.kt`、`DawnCorner` 和 `SurfaceLevel.Floating` 是逻辑命名或目标契约。优先遵循既有架构，复用 `core/ui/src/main/java/com/dawncourse/core/ui/theme/` 下的 `DawnDesignTokens.kt`、`DawnSettingsSurfaces.kt`、`DawnMotionTokens.kt`、`Type.kt` 和 `LocalReducedMotion`。依赖与架构调整遵循现有授权规则。

1. **禁止即兴造轮子与跨屏漂移（ScreenBench / Stringers）**：所有页面必须严格读取 `core/ui/theme/` 中锁定的四层 Surface、圆角、弹簧与排版 Token；禁止在 `feature/*` 页面中硬编码颜色值、圆角数值、阴影或随意引入紫色渐变 / 磨砂玻璃。
2. **UI 层零业务耦合（FlClash 三层边界）**：
   * `core/ui/components/`：纯展示与交互原语，**禁止**依赖 ViewModel、Room、Hilt 或 `feature/*` 业务模型。
   * `core/ui/scaffold/` 与 `core/ui/motion/`：应用级外壳、共享元素与弹簧规格，通过 `CompositionLocal` 传递层级与玻璃能力。
   * `feature/*`：仅负责状态映射与组装，不直接手写底层动画物理公式。
3. **单一动词职责（bilalgursen/liquid-glass）**：每个基础交互组件只承担一个明确动词职责，互不重叠（如 `Press` 按钮、`Merge` 异步提交按钮、`Travel` 分段滑块、`Drag` 滑动确认、`Rise` 弹窗、`Part` 折叠展开、`Arrive` 堆叠提示）。
4. **先诊断、后单点落地（zacharyzhang / app-animation）**：对存量界面做动效或交互优化时，必须先列出当前体验最突兀的跳变清单（最多 10 项并按高频度排序），同一页面或交互链每次处理并验证一项。单独获授权的独立写集遵循既有并行规则，整批统一审查和验收。
5. **实机态验证与规则进化（Bluma / emilkowalski learn-taste）**：每个新组件或改版必须在浅色/深色双主题、动态壁纸开启/关闭、极端长短数据与中途打断下通过检查；凡是人工修正过的设计偏差，必须将“修改了什么 + 为什么”回写到本文档末尾的《Taste Log》，防止后续会话复发。

---

## 1. 视觉系统与四层 Surface 契约（FlClash 基准）

### 1.1 去边框、靠明度分层（Zero Structural Borders）

界面结构完全由 **4 个明度层级** 表达，**禁止**为卡片、分组容器或列表项添加常规描边（`BorderStroke`）或弥散投影。

| SurfaceLevel | 语义用途 | 浅色模式 Token & Tone | 深色模式 Token & Tone | 深色 Sheet 抬升（+1 级） |
| :--- | :--- | :--- | :--- | :--- |
| `Page` | 页面底层画布、课表外框背景 | `surfaceContainer` (Tone 94) | Tone 6 | Tone 15 |
| `Card` | 主卡片、Inset Grouped 列表组、课程详情卡片 | `surfaceBright` (Tone 98，**禁止纯白 #FFFFFF**) | Tone 15 | Tone 21 |
| `Block` | 卡片内次级区块、设置组内嵌套模块、悬浮栏底色（深色） | `surfaceContainer` (Tone 94) | Tone 21 | Tone 27 |
| `Inset` | 表单输入框底槽、分段控件底槽、搜索栏内嵌底色 | `surfaceContainerHighest` (Tone 90) | Tone 27 | Tone 32 |

* **悬浮控件材质（Floating Chrome）**：浅色模式取 `Card`（Tone 98），深色模式取 `Block`（Tone 21）。
* **中性色色度锁死**：从 Material You / 壁纸提取动态主题色时，所有 `surface*` 中性面的 HCT 色度严格限制为 `chroma <= 3`（浅色 `surface` / `surfaceBright` 限制为 `<= 1.5`），保持界面通透克制；深色正文 `onSurface` 抬升至 Tone 97 以确保 APCA 对比度。
* **仅允许保留的 3 类边框**：
  1. 键盘 / 遥控器焦点环（`2.dp`，仅在按键导航触发，触屏点击**绝不显示**）。
  2. 独立线框输入控件（`OutlinedTextField` 类）。
  3. 桌面/平板分栏（Split-Screen / NavigationRail）侧边栏分隔线。
* **组内分隔线**：统一使用 `onSurface.copy(alpha = 0.14f)` 的 `0.5.dp` 细线（Hairline），**禁止**使用 `outlineVariant`。

### 1.2 选中态规范（Selection Grammar）

* **禁止整卡染色**：列表行、学期切换项、导入源卡片被选中时，**禁止**用 `primaryContainer` 填满整个卡片背景。保持原有 `Card` 底色，使用行内勾选标（`SelectionCheck`）或独立卡片角标（`SelectionBadge`）表达选中。
* **唯一允许实心主色的控件**：紧凑型选项（`SegmentedControl` 选中滑块、单选短 Chip）使用 `primary` 底色 + `onPrimary` 文字。

### 1.3 连续超椭圆圆角与同心圆（Continuous Superellipse）

所有可见容器统一使用连续曲率圆角（优先封装 `RoundedCornerShape` 或 Squircle 路径；Android 15+ 适配系统平滑圆角），严格遵守同心圆公式：`outerRadius = innerRadius + padding`。

| Token | 数值 | 适用场景（Dawn-Course 映射） |
| :--- | :--- | :--- |
| `DawnCorner.None` | `0.dp` | 全宽顶部栏/底栏边缘 |
| `DawnCorner.Xs` | `4.dp` | 极小角标、周次小标签 |
| `DawnCorner.Sm` | `8.dp` | 课表网格内紧凑课程块（单节/双节） |
| `DawnCorner.Md` | `16.dp` | 表单输入框、普通按钮、通知 Toast |
| `DawnCorner.Lg` | `20.dp` | 中等卡片、导入预览卡片、小组件容器 |
| `DawnCorner.Xl` | `24.dp` | 全宽大卡片、多课表切换卡片 |
| `DawnCorner.ListGroup` | `26.dp` | Inset Grouped 设置分组容器 |
| `DawnCorner.Xxl` | `28.dp` | 搜索浮层、大型弹出菜单 |
| `DawnCorner.Alert` | `34.dp` | 居中确认弹窗（AlertDialog） |
| `DawnCorner.Sheet` | `38.dp` | 悬浮态底部抽屉（`SnapSheet` 半屏卡片态） |
| `DawnCorner.Full` | `1000.dp` | 胶囊按钮、`SegmentedControl` 滑块、顶部周次药丸 |

### 1.4 排版、数字对齐与动态壁纸规则

* **等宽数字（Tabular Numerals）**：所有时间轴（`08:00`）、节次（`1-2`）、周次（`第 12 周`）、课程数量统计与倒计时必须开启 `fontFeatureSettings = "tnum"`，避免数字滚动或切换时产生水平抖动。
* **动态壁纸对比度保护**：当 Dawn-Course 开启自定义课表壁纸时，必须经过高斯模糊与亮度压暗保护层；顶部周次栏、星期表头与课程文字须满足最低可读对比度（正文 >= 4.5:1，大号标题 >= 3:1），**禁止**在未压暗的高对比壁纸上直接裸放细体字。

---

## 2. Liquid Glass 液态玻璃使用红线（FlClash + Apple Design Skill）

Dawn-Course 在悬浮导航栏、顶栏周次胶囊、搜索浮层与弹出菜单中可启用 Liquid Glass，若采用两档方案，遵循 **Standard（性能优先）** 与 **Ultra（完整折射）** 的实现约束，可参考 Haze + Android 13+ AGSL `RuntimeShader` 的 `liquidGlassInner` 逻辑。优先遵循既有架构，新增依赖按现有授权规则处理。

### 强制红线（任一违反即打回）

1. **绝不覆盖主内容区**：课程表主网格、课程详情正文、设置列表主内容**禁止**使用液态玻璃；玻璃仅用于浮于内容之上的导航层与瞬态控制层（Toolbar、Floating Tab Bar、Anchored Popup、Overlay Pill）。
2. **禁止玻璃叠玻璃**：绝不允许在液态玻璃容器内部再嵌套一层液态玻璃子控件（例如玻璃底栏上再弹出玻璃菜单时，菜单与底栏必须视觉分离或降级材质）。
3. **静止锁定（Steady Frost）与单次离屏采样**：列表静止或页面无滚动时锁定模糊缓存，禁止每帧重复采样重绘；Android 12 及以下或低端机自动降级为无折射半透明 `Floating Chrome` 表面色。
4. **减少透明度回退（Reduce Transparency）**：检测系统/应用内“降低透明度”开关，开启时立即切换为高不透明度 `SurfaceLevel.Floating` 实色表面 + `0.5.dp` Hairline，保证文字清晰。

---

## 3. 动效、空间连续性与弹簧物理契约（FlClash + Zachary Zhang + Emil）

### 3.1 弹簧物理参数表（FlClash 实测基准，直接映射 Compose `spring()`）

所有核心动效**禁止**使用无物理惯性的线性动画（`LinearEasing` 仅限无限旋转加载指示器）；优先在现有 `DawnMotionTokens.kt` 集中复用和管理（`core/ui/motion/DawnSprings.kt` 仅为目标逻辑命名）：

| 动效名称 | 物理参数（FlClash 实测） | Compose `spring()` 映射 | 适用场景（Dawn-Course） |
| :--- | :--- | :--- | :--- |
| `ElasticPress` | `k = 311`, `ζ = 0.593` | `spring(dampingRatio = 0.593f, stiffness = 311f)` | 顶栏胶囊按钮、弹窗主按钮、搜索框按压微弹 |
| `SnapSheet` | Material3 标准抽屉的双档锚点 | `BottomSheetScaffold` 与 `SheetState` | 课程详情和表单的独立抽屉，常规档位为可用高度的 `9/16` 和 `0.9` |
| `SegmentedControl` | 领先边 `k = 520, ζ = 0.86`，跟随边 `k = 300, ζ = 0.88` | 两条边在段坐标中独立补间，反向时重新分配快慢弹簧 | 全站分段共用。实际绘制镜像 RTL，命中区域和选中语义由固定选项承载 |
| `AnchoredPopupOpen` | `k = 400, ζ = 0.754` (+70ms 圆角渐方) | `spring(dampingRatio = 0.754f, stiffness = 400f)` | 顶栏“更多”菜单、周次选择器锚点弹出 |
| `AnchoredPopupClose` | `k = 165, ζ = 0.80` | `spring(dampingRatio = 0.80f, stiffness = 165f)` | 锚点菜单收回至触发按钮 |
| `UnfoldReveal` | `k = 631.65, c = 50.27` (临界阻尼 `0.367s`) | `spring(dampingRatio = 1.0f, stiffness = 631.65f)` | 设置折叠面板、多节次冲突课程展开（刚体裁切展开，**无淡入、无错峰**） |
| `AlertEnter` | `k = 522.35, c = 45.71` (`0.404s`) | `spring(dampingRatio = 1.0f, stiffness = 522.35f)` | 居中弹窗入场（`scale 1.2f -> 1f` + `alpha 0 -> 1`；关闭仅淡出） |
| `HoverCapsule` | `k = 2350, ζ = 0.95` (\~120ms) | `spring(dampingRatio = 0.95f, stiffness = 2350f)` | 按钮组悬浮/切换指示胶囊 |
| `PagePushPop` | `280ms EaseOutStrong`，底页 `20%` 视差、`0.95` 缩放、`28%` 黑遮罩 | 前景实色全幅推入，逻辑方向随 RTL 镜像 | 常规层级页推入与返回 |
| `PageModal` | 入场 `300ms`、退场 `260ms`，底页 `0.94` 缩放、`34%` 黑遮罩 | 前景实色从底部全幅升起 | 临时任务页，如导入、编辑 |

### 3.2 空间连续性与过渡模式（Zachary Zhang + Continuity Craft）

核心原则：**用户操作的元素必须原地变形为下一状态，绝不凭空消失再闪现。**

1. **课程块 → 课程详情**使用共用的独立 `DawnSnapSheet`。课程格到详情的共享元素飞行另行实施。
   * **课表核心三态例外**：课程详情、调课的单课次及部分周次在同一个贴底容器内原位过渡。两个调课范围共用固定标题和分段控件，路由正文只使用一个高度过渡。容器使用全屏透明 Dialog，按实际内容变化，无吸附锚点。布局见 §4.2。
2. **周/日视图与搜索栏展开（Search / Filter）**：搜索栏从顶栏图标原位伸展，筛选结果列表使用 `Modifier.animateItem()` 平滑重排，**禁止**跨列斜向乱飞。
3. **卡片步骤和标签**共用 `200ms` 编排，旧内容在 `0–70ms` 淡出，新内容在 `90–200ms` 淡入。步骤仅移动内部内容，水平位移最多 `11%`，标签在原位切换。结构展开使用 `DawnUnfold`，同一容器的高度由一个动画控制。
4. **编排纪律（Emil `choreograph`）**要求复杂过渡明确领跑的容器边界、错峰的内部元素、并行变化的背景遮罩，以及保持在安全区的锚点。页面转场的黑色遮罩画在实色底页上，抽屉沿用当前主题的黑色遮罩。
5. **全程可打断（Emil `interrupt-ui`）**：所有动画（Sheet 拖拽、Unfold 展开、AnchoredPopup 弹出、页面侧滑返回）必须支持中途反向打断并继承当前速度（`initialVelocity`），**禁止**在动画播放期间锁定点击或导致状态跳变重置。

### 3.3 克制原则：什么时候绝对不要加动画（Emil `remove-animations`）

以下场景**禁止**添加入场或过渡动画，保持瞬间响应：

* 课表主页面首屏冷启动时的常规格子渲染（禁止给每个课程块加瀑布流淡入）。
* 频繁重复触发的高频操作（如连续点击“上一周/下一周”按钮超过 2 次时，应直接跟手跳转而非排队播放慢动画）。
* 窗口尺寸变化、分屏拖拽或折叠屏展开/合拢时的布局切换。
* 分组内连续切换的提示 Tooltip（第一个触发后，同组切换 `0ms` 延迟）。

### 3.4 精选微交互原语（UI Moments + bilalgursen 动词库）

仅在能直接提升反馈确定性的局部引入克制微交互：

* **Odometer 滚轮数字**：周次切换（`第 8 周 → 第 9 周`）或课程统计数字变动时，按位做竖向惯性滚动（`tnum` 等宽字体），时长 `<= 220ms`。
* **Async Merge 按钮**：教务导入、ICS 导入或备份导出按钮在点击后原地过渡为加载态并合并图标显示 `导入中… → 已导入 ✓`，不额外弹出打断型 Loading Dialog。
* **Invalid Shake 表单校验**：必填项（如课程名、周次范围）校验失败时，输入框执行短促水平阻尼抖动（`±6.dp`, `240ms`）并从下方轻柔升起错误提示文案，同时触发轻触觉反馈（`HapticFeedbackType.Reject`）。
* **Swipe / Hold to Confirm 危险操作**：清空当前课表、删除整个学期等不可逆操作，优先采用“长按确认”或“滑动确认”控件，减少用户对重复 `AlertDialog` 的盲点习惯（Apple Design Skill：“频繁弹窗意味着设计缺陷”）。

---

## 4. 交互规范与三态按压系统（FlClash 基准）

### 4.1 三级按压反馈分流（Press 3-Tier Split）

严禁全应用混用单一 Ripple 或滥用卡片缩放：

| 控件类型 | 反馈模式 | 精确表现 | 禁止事项 |
| :--- | :--- | :--- | :--- |
| **卡片与列表行**（课程块、设置项、课表列表项） | Ink | 叠加 `10%` 内容色状态层（`180ms EaseOutStrong`），鼠标悬停 `4%` | **严禁按压缩放（Scale）**，防止网格与列表视觉抖动 |
| **常规按钮**（填充按钮、文字按钮、次级操作） | Tint | 浅色混入 `25%` 页面底色，深色叠加 `20%` 白色。滚动容器内在触摸后约 `150ms` 显示，松手用 `250ms EaseOutStrong` 恢复 | 禁止无延迟抢占滚动手势 |
| **顶栏胶囊 / 搜索框 / 弹窗主按钮** | Elastic | 弹簧 `k = 311, ζ = 0.593`，抽屉主按钮按下时微胀至 `1.025` 倍 | 禁止用于长列表项 |

### 4.2 导航、操作栏与列表布局约定

* **TopAppBar 最多 3 个可见操作**：顶栏右侧最多展示 3 个直接操作图标（如：切换周次/今日、添加课程、更多），其余低频功能统一收进 `AnchoredPopup` 溢出菜单。
* **主课表例外**：主课表顶栏右侧按从左到右依次直接展示自动更新、新增或导入、协作工具（可用时）、设置；其他顶栏仍遵守上述三项限制。
* **模态页顶栏下拉**在非按钮区域识别拖动，向下超过 `96.dp` 后松手时调用原有返回逻辑。根级预测返回交给系统导航，设置子页跨过释放阈值时触发一次触感。
* **Inset Grouped 设置列表**：设置页与课表管理页全部采用 `DawnCorner.ListGroup (26.dp)` 的分组卡片，组内用 `14%` `onSurface` 细线分隔，外围留白 `16.dp`。
* **行尾禁止堆叠“更多”三点按钮**：列表项（如课表列表、课程列表）不在行尾放置三点菜单图标；次级操作通过长按上下文菜单（Context Menu）或点击进入详情页完成。
* **底部抽屉双档吸附（`SnapSheet`）**沿用共用窗口和主题材质。
  * 两档为安全区内可用高度的 `9/16` 与 `0.9`。两档共用左右和底部 `8.dp` 边距、`38.dp` 圆角、`600.dp` 最大宽度和零阴影。键盘展开或窗口高度不足时，允许使用完整可用高度。
  * 背景遮罩：浅色 `20%` 黑 / 深色 `48%` 黑，**禁止**对背后整页做实时高斯模糊。
  * **课表核心三态例外**：课程详情、单课次调课和部分周次调课左右贴边，底边覆盖导航栏，只有顶部两个圆角为 `24.dp`，内容水平内边距为 `16.dp`。导航栏内边距只施加于内部内容。容器无吸附锚点，向下拖动可关闭，短屏或大字号时允许正文滚动。
  * **更新系统视觉例外**：发布和诊断抽屉采用更新专用冷灰令牌，满宽贴底，顶部圆角 `28.dp`，正文左右留白 `22.dp`。允许参考稿的顶边细线、径向微光和局部柔和阴影。关于页更新区与后台下载胶囊复用相同色阶和细边；胶囊用专用半透明表面，减少透明度时切换实色。该例外仅适用于更新规格覆盖的组件。
* **零骨架屏原则（`NullStatusSwitcher`）**：本地 Room 查询与导入加载**禁止**使用闪烁灰色骨架屏（Skeleton）；仅在耗时超过阈值时显示轻量居中指示器，且一旦显示至少保持 `400ms` 再切换结果，避免一闪而过的视觉闪烁。
* **连续手势交接（Carried Press）**：长按呼出锚点菜单或课表快捷菜单后，手指无需抬起即可继续滑动高亮选项，松手即触发。

---

## 5. 120Hz Compose 性能预算与无障碍红线（FlClash + Apple Design Skill）

### 5.1 120Hz 渲染性能预算（8ms 单帧 UI 预算）

1. **Transform-Only 动画原则**：所有位移动画、缩放、淡入淡出必须在 `Modifier.graphicsLayer { ... }` 的 Draw 阶段读取 `State<Float>`，**严禁**在动画帧内驱动 `padding`、`width`、`height` 或触发 Recomposition。
2. **网格与滚动卡片零阴影**：课表网格中的所有课程块、滚动列表中的所有卡片**禁止**使用 `Modifier.shadow()` 或高 `tonalElevation` 投影。
3. **软键盘 Inset 隔离**：表单页面（添加/编辑课程）仅在真正需要避让键盘的容器局部读取 `WindowInsets.ime`，避免键盘弹出动画引起顶栏或背景整棵树重组。
4. **稳定类与 Baseline Profile**：所有传入 `feature/timetable` 网格的 UI State 必须为 `@Immutable` / `@Stable` 数据类（配置在 `compose_compiler_config.conf`），核心滑动路径纳入 `baselineprofile/`。

### 5.2 无障碍阻塞级底线（未达标不得合并）

1. **最小触控热区**：所有可点击控件最小触控区域 `>= 48.dp × 48.dp`（视觉尺寸小于 `48.dp` 时通过 `minimumInteractiveComponentSize()` 扩展热区）。
2. **减弱动态效果（Reduce Motion）**下，页面及卡片内容过渡采用 `150ms` 纯透明度变化，颜色和装饰性指示器直接切换。系统动画缩放为零时，受 Compose 动画时钟控制的过渡即时结束。
3. **字号缩放与防截断（Font Scale）**：在系统 `fontScale = 1.5x` 及分屏窄宽（`320.dp`）下，课程名、教室与周次标题不得重叠或截断关键操作按钮，严禁给包含文字的按钮写死固定 `width`。
4. **焦点与语义回归**：打开 Sheet / Dialog / AnchoredPopup 时，TalkBack 焦点自动移至标题或首个交互控件；关闭后焦点必须精确返回原触发按钮。所有纯图标按钮必须通过中英文资源提供准确的 `contentDescription`，随系统语言选择，保留中文标签。

---

## 6. AI 代理验收清单与审查格式（Emil `break-ui` + Apple Design Skill）

### 6.1 极端数据压力测试（`break-ui`）

每次完成课表、详情、导入或设置界面改动后，必须检查以下极端场景并确保零布局跳动（Zero Layout Shift）：

* **超长文本**：课程名 35 字以上（如“中国特色社会主义理论体系概论（实践强化班）”）+ 复杂教室名（如“教学主楼东区B座负一层阶梯教室 104”）。
* **极短文本**：1 字课程名（“体”）+ 空教室 + 空教师。
* **空态与满态**：0 门课（假期/新学期空表）、同一时间段 3+ 门单双周/重修冲突重叠课程、早 8 到晚 10 共 14 节满课。
* **快速连点与中途打断**：高速连点周次切换 5 次、Sheet 展开至一半立刻下拉取消、点击课程块展开瞬间触发系统侧滑返回（Predictive Back）。
* **双主题与动态壁纸**：浅色无壁纸、深色无壁纸、浅色高饱和壁纸、深色高对比壁纸。

### 6.2 规范审查输出格式（Code Review / Self-Audit）

当 AI 代理审查现有界面代码或自查 PR 时，每条问题必须严格按以下三段式输出：

* **What**：具体文件路径、Composable 名称及违背的现象。
* **Why**：引用本文档对应条款（如 `§1.1 四层 Surface`、`§2 玻璃叠玻璃禁令`、`§3.1 SnapSheet 弹簧`、`§5.2 48dp 热区`）。
* **Fix**：最小改动范围内具体、可执行的修复建议。代码提供及实施遵守当前角色职责和用户授权，单独评审按评审职责执行。

---

## 7. 接入 Dawn-Course 仓库指南

本文件是 UI、动效和交互规范的唯一完整权威文件，由以下项目规则入口强制引用：

1. [根目录 AGENTS.md](../AGENTS.md)
2. [Trae Compose UI 规则](../.trae/rules/03-ui-compose.md)

审查与验收遵循项目统一验收合同：覆盖适用场景并记录未验证项。整批冻结快照后集中检查，复用有效结果，遵守统一构建和审查规则。

---

## 8. Taste Log（人工审美修正记录）

> 每次人工推翻或微调 AI 生成的 UI / 动效实现后，在此追加一条记录（格式：`日期 | 场景 | 修正结论 | 原因`），让规范随项目持续进化。

* `2026-12-17 | 全局基准 | 确立 FlClash 为第一权威基准，融合 9 项外部设计工程规范 | 统一 Dawn-Course 的四层明度质感、iOS 级物理弹簧、空间连续性与 120Hz 性能红线`
* `2026-12-18 | 周课表课程卡片 | 去掉教室位置图钉 | 让教室文本使用可用宽度`
* `2026-12-19 | 主课表顶栏 | 恢复自动更新、新增或导入、协作工具、设置四个直接操作并按此排序 | 用户纠正主页面操作布局，要求常用操作直接可见`
* `2026-12-19 | 课程详情信息组 | 使用抽屉内协调的主题底面并去掉描边 | 用户反馈黑底圆角框过于生硬`
* `2026-12-19 | 今日课程 | 将进行中、待上和已结束课次用文字标题分组，今日无待上课次且没有课次正在进行时显示明日课程或明日无课 | 用户需要一眼区分待上与已结束，并及时查看明日安排`
* `2026-12-19 | 核心五屏 | 延续共享哑光层级与可读状态分组，保留课程色、原有交互和无障碍热区 | 人工纠正参考稿与现有设计规范的冲突，保证信息可读和操作连续`
* `2026-12-19 | 课表核心三态抽屉 | 改用贴底 24dp 顶圆角、固定冷色层级和紧凑控件，两个调课范围共用标题与分段控件，保留至少 48dp 的触控热区 | 上版三张实机截图出现暖灰层级不清、底部漏边与空白，切换范围时返回按钮和标题位置发生变化`
* `2026-12-19 | 更新发布与诊断 | 将视觉对齐附件的 28dp 贴底画报，48dp 主按钮在下载、校验和安装之间原地切换 | 保持版本信息和下载动作的空间连续性，短窗口仍能到达操作区`
* `2026-12-20 | 同步与备份 | 局部使用附件冷灰色阶、320ms 抽屉过渡、24dp 顶圆角和紧凑无框表单，保留至少 48dp 热区、系统安全区及高危确认 | 复刻附件的原生视觉节奏并保留真实备份操作和无障碍访问`
* `2026-12-20 | 课程详情标题 | 移除标题下的周次日期时间摘要并保留 8dp 间距 | 用户希望标题至信息卡片更简洁，正文继续展示课程时间与周次`
* `2026-12-21 | 标准横向小组件 | 日期与切换行上移 8dp，保留 48dp 点击区及课程区起点 | 截图显示上沿留白过多`
* `2026-12-21 | 周课表空白格 | 普通空白格不触发新增，手动新增从右上角＋进入 | 防止误触打开课程编辑器`
* `2026-12-21 | App 图标与更新页徽章 | 去掉厚重黑底与粗黑外框，统一为通透折光晶框与同心九宫格，并接入更新全状态连续物理动效 | 用户审阅后明确要求去掉底部黑底并保留精致边框，桌面图标与更新页/发布画报保持同源通透质感`
