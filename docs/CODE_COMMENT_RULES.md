# 全局中文代码注释规范（Global Chinese Comment Rules）

> **适用范围**：全局跨项目规则（覆盖 Kotlin / Jetpack Compose、TypeScript / JavaScript、Python、Dart / Flutter、Go、Rust 等语言） **适用对象**：人类开发者与 Codex / Claude Code / Cursor / Antigravity 等 AI 编程代理 **参考基准**：综合 [Google Kotlin Style Guide](https://developer.android.com/kotlin/style-guide)、[Google TypeScript Style Guide](https://google.github.io/styleguide/tsguide.html)、[AndroidX KDoc Guidelines](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/docs/kdoc_guidelines.md)、[Go Doc Comments](https://go.dev/doc/comment)、[Linux Kernel Coding Style](https://docs.kernel.org/process/coding-style.html)、[Rust API Guidelines](https://rust-lang.github.io/api-guidelines/documentation.html)、Redis 作者 antirez《[Writing system software: code comments](https://antirez.com/news/124)》、John Ousterhout《[A Philosophy of Software Design](https://web.stanford.edu/~ouster/cgi-bin/aposd2ndEdExtract.pdf)》与阿里巴巴 Java 开发手册。

本规范适用于新增或更新的人写注释和文档字符串。遗留注释随受影响代码维护。保留 API 标识、语言工具要求的标签和语法、许可证与 SPDX、机器指令、生成内容及第三方注释原样。

---

## 1. 核心哲学：写“为什么”，在不同抽象层补充信息

1. **高价值注释不是代码的失败，而是抽象的边界（Ousterhout）**：代码只表达“机器怎么执行（How）”，注释负责表达代码无法直接传递的信息——**业务意图（Why）、反面边界（Not For）、前置约束（Precondition）、不变量（Invariant）与权衡取舍（Trade-off）**。
2. **绝不复述代码字面意思**：如果删除注释后，阅读代码依然能在 3 秒内得出完全相同的信息，该注释就是噪音，必须删除。
3. **接口注释与实现注释严格分层**：
   * **接口注释（文档注释）**：面向**调用方**。说明“做什么、不做什么、参数边界、返回值含义、错误/异常条件、线程或协程上下文要求”，**不暴露内部实现细节**。
   * **实现注释（行内注释）**：面向**维护者**。解释防回归原因、非直觉顺序、状态机转换条件、平台兼容 Workaround、魔法数字来源与性能妥协。
4. **先改命名，再补注释**：若一段逻辑需要大段中文注释才能读懂，优先通过提取具名函数、常量或语义化类型来降低复杂度，而不是用注释掩盖坏代码。

---

## 2. 中文语言与排版红线

1. **统一使用简体中文，保留英文专有名词（阿里巴巴规约）**：所有文档注释、行内说明与 `TODO` 描述一律使用准确、简洁的简体中文；专有名词、API 名称、类名、参数名、单位与标准缩写保留英文原样（如 `TCP`、`Compose`、`Flow`、`State`、`120Hz`、`dp`、`UTC`），**禁止**将 `TCP 连接超时` 硬翻为 `传输控制协议连接超时`。
2. **中英文混排空格**：中文与英文单词、数字、反引号代码之间保留 **1 个半角空格**（例：`// 限制色度 chroma <= 3，避免暗色表面发灰`），中文全角标点与英文之间不加空格。
3. **符号与标点规范**：
   * 双斜杠 `//` 后必须空 1 格；行尾注释在代码与 `//` 之间至少空 1 格（Google Style Guide）。
   * 正文引用代码标识符、布尔值或常量时，一律使用反引号包裹（如 `` `null` ``、`` `true` ``、`` `SurfaceLevel.Card` ``）。
   * 文档注释首句为**摘要短语**（Summary Fragment），直接以动词或名词短语开头（如 `计算当前周次的起止日期。`），禁止使用“该方法用于……”“本类主要实现……”等冗余套话。
   * 仅使用 Markdown 语法排版，**禁止**混用 HTML 标签（如 `<p>`、`<br>`、`<code>`）。

---

## 3. 注释分级策略：必须写 vs 绝对禁止

| 级别 | 场景分类 | 具体要求 |
| :--- | :--- | :--- |
| **必须写（MUST）** | 公开 API 与接口契约 | 跨模块/对外暴露的 `public` 类、接口、抽象方法（含对子类的实现要求）、核心函数 |
| **必须写（MUST）** | 反面边界声明（Go） | 模块、包或工具类头部明确说明**不适用什么场景，以及应该改用哪个替代类/包** |
| **必须写（MUST）** | 数据模型与枚举字段（Linux / 阿里） | 核心数据结构/状态类关键字段及**所有枚举项**逐个注释用途、单位与取值范围（每行只声明一个字段） |
| **必须写（MUST）** | 防回归注释（Redis） | 因修 Bug 或边界条件导致的反直觉代码顺序、特殊位置或额外判空，必须注明原因防止被重构改回 |
| **必须写（MUST）** | 并发、状态与生命周期契约 | 锁保护范围、线程/调度器要求（如“仅限主线程”或“可安全在 IO 线程调用”）、协程取消与缓存失效边界 |
| **必须写（MUST）** | 领域不变量与魔法字面量 | 索引 0-based / 1-based、区间开闭 `[start, end)`、非自明字面量单位（如 `1000 /* ms */` 或命名参数） |
| **禁止写（NEVER）** | 字面翻译与类型重复 | 如 `i++ // i 自增 1`、`// 获取用户名`，或与静态类型签名完全重复的无信息 `@param` |
| **禁止写（NEVER）** | 注释掉的死代码 | 废弃代码直接删除，历史记录交给 Git，严禁大段 `//` 残留 |
| **禁止写（NEVER）** | 流水账与变更日志 | 严禁写 `// 2026-12-17 修改：修复了崩溃`、`// 新增功能` 等 Git Commit 职责内容 |
| **禁止写（NEVER）** | 装饰性分隔横幅 | 严禁使用 `// ========== 工具方法 ==========` 等 ASCII 艺术线（拆分文件或小类替代） |
| **禁止写（NEVER）** | 过时与矛盾注释（路网与导航） | 修改代码逻辑时**必须**同步更新或删除关联注释，错误注释比没有注释危害更大 |

---

## 4. 文档注释规范（契约分节 + 非冗余原则）

### 4.1 固定契约分节与非冗余 `@param`（Rust / Linux / Google）

1. **按需使用固定契约小节**：对于复杂、可能失败或涉及并发/不安全的公开 API，在摘要段落后使用清晰的中文契约小节：
   * **适用边界 / 非适用场景**：说明不处理什么，指向替代 API（Go 风格）。
   * **错误与异常条件**（对应 Rust `# Errors` / `# Panics`）：说明何种输入返回错误或抛出异常。
   * **线程与上下文**（对应 Linux `Context:`）：说明是否阻塞/挂起、线程安全保证或依赖的锁。
   * **安全前置条件**（对应 Rust `# Safety`）：说明调用方必须满足的不变量。
2. **非冗余 `@param` / `@return` 原则（Google）**：
   * 当参数名和类型已经完全自明且无额外边界约束时（如 `logger: Logger`、`onClick: () -> Unit`），**允许省略**对应的 `@param`，避免机械凑数。
   * 凡是存在单位、范围、空值语义、索引基准或副作用的参数与返回值，**必须**写明 `@param` / `@return`。
   * 对外发布为独立 SDK / 公共库（如开启 Dokka 检查）的公开 API，仍按库规范补全所有参数标签。

### 4.2 Kotlin / Jetpack Compose（AndroidX KDoc 铁律）

1. **注解必须位于 KDoc 之后**：`@Composable`、`@Deprecated`、`@Immutable` 等注解必须紧贴声明放在 `/** ... */` **下方**，这是本规范适用于各项目的约定。
2. **单行与多行形式**：仅当不含块标签且整行不超长时使用单行 `/** 简短说明。 */`；其余一律使用标准多行块。
3. **主构造函数文档化**：统一写在类头 KDoc 中，使用 `@constructor`、`@property`、`@param`，不要在 `constructor` 上方另起块。
4. **标签细节**：泛型写 `@param T`（不加尖括号）；禁止自引用链接（类内用 `` `Course` `` 而非 `[Course]`）；`@see` 必须带类名且不混用 Markdown 链接。

```kotlin
/**
 * 课程周次范围解析器，仅支持标准正整数周次表达式（如 `"1-16"`、`"1-15(单)"`）。
 *
 * 本类不处理跨学期绝对日期换算；如需按公历日期定位周次，请改用 [SemesterCalendarResolver]。
 *
 * **异常条件**：当表达式包含非正数或起止周倒挂时抛出 [IllegalArgumentException]。
 * **线程上下文**：无内部可变状态，可在任意协程调度器并发调用。
 *
 * @param expression 教务系统原始周次字符串，需已去除首尾空白。
 * @return 按升序去重后的 1-based 周次集合。
 * @see SemesterCalendarResolver
 */
fun parseWeekExpression(expression: String): Set<Int> { ... }
```

### 4.3 多语言文档注释对照表

| 语言 | 注释语法 | 核心约定 |
| :--- | :--- | :--- |
| **Kotlin** | `/** ... */` (KDoc) | 摘要句先行；注解在 KDoc 之后；非冗余 `@param` / `@property` / `@return` / `@throws` |
| **TypeScript / JS** | `/** ... */` (TSDoc / JSDoc) | TypeScript 类型由签名表达，TSDoc 不重复类型。启用类型检查的 JavaScript 中，若 JSDoc 类型为检查来源则保留。补充约束时写 `@param` |
| **Python** | `"""..."""` (Google 风格) | 置于 `def` / `class` 内部首行；分节使用 `Args:`、`Returns:`、`Raises:` |
| **Dart / Flutter** | `/// ...` (DartDoc) | 统一使用三斜杠 `///` 而非 `/** */`，方括号 `[ClassName]` 引用符号 |
| **Go** | `// 函数名 ...` (GoDoc) | 紧贴声明上方无空行，首句以导出标识符名开头；包注释写清适用边界与替代包 |
| **Rust** | `/// ...` / `//! ...` (Rustdoc) | 使用 `# Errors` / `# Panics` / `# Safety` / `# Examples`；示例用 `?` 禁止滥用 `.unwrap()`；每个 `unsafe` 块前必写 `// SAFETY:` |

---

## 5. 标准化行内标签与防回归规范

行内特殊标记仅允许使用以下 5 个标准前缀，且必须附带**上下文原因**，严禁裸写：

* `// NOTE:` — 关键设计取舍、业务前提、**防回归说明**或易误解的不变量
  * 正例：`// NOTE: 必须先递增游标再执行回调，否则回调重入时会重复处理当前节点（防回归）`
* `// TODO(模块或人):` — 待办事项 + 触发条件或关联 Issue
  * 正例：`// TODO(import): 接入验证码自动识别 — 待后端 OCR 接口上线后替换 (#142)`
* `// FIXME(模块或人):` — 已知缺陷及临时影响范围
  * 正例：`// FIXME(timetable): 跨午夜课程在周日 23:59 会被截断，需改为按绝对时间戳切片`
* `// HACK:` — 临时绕过方案（必须注明平台/版本与移除条件）
  * 正例：`// HACK: Android 13 上 RuntimeShader 首次编译偶发丢帧，预热 1px 离屏层绕过，minSdk >= 35 时可移除`
* `// SAFETY:` — 解释 `unsafe`、强转或抑制告警为何满足前置条件且绝对安全
  * 正例：`// SAFETY: 上游已通过 require(index in indices) 校验，此处强取不会越界`

**导读注释（Guide Comments，Redis 风格）**：对于超过 40 行且不便继续拆分的复杂算法或状态机，允许在各逻辑阶段顶部写 1 句简短中文导读（如 `// 阶段 2：合并同一节次内时间重叠的冲突课程`），帮助读者先把握主干再看细节；禁止降级为逐行翻译。

---

## 6. AI 编程代理防污染规则（Anti-AI-Slop）

AI 代理在编写或重构代码时，**必须**遵守以下 5 条反污染纪律：

1. **禁止“解说员式”逐行注释**：严禁在每个 `if`、`for`、`val` 或状态更新前加一行中文解说（如 `// 初始化列表`、`// 遍历课程`、`// 更新 UI 状态`）。
2. **禁止修改日记式注释**：绝不允许在代码中写入 `// 修复：之前这里会空指针`、`// 改为使用 spring 动画`、`// 新增对深色模式的支持`。这类信息只属于 Commit Message 或 PR 描述。
3. **重构时严禁静默删除防回归与 Why-注释**：重构或格式化时保留并核对仍有效的 `NOTE`、`HACK`、`SAFETY` 和防回归、边界或安全前提说明。前提变化或消除时随同次代码修改更新或删除对应说明。
4. **禁止为自明代码强行补齐样板注释**：简单的局部辅助函数、直白的状态转换或完全自明的参数，**保持精简或零注释**比凑数注释更干净。
5. **代码与注释原子同步**：修改函数参数、边界条件、默认值或算法逻辑时，在同一笔改动中同步更新其文档注释与行内注释。

---

## 7. 正反示例对比

### 反例（噪音多、复述代码、漏掉关键枚举与边界说明）

```kotlin
enum class PressLook { INK, TINT, ELASTIC }

@Composable
/**
 * 渲染课程卡片的方法
 * @param course 课程
 * @param onClick 点击回调
 */
fun CourseCard(course: Course, onClick: () -> Unit) {
    // 定义卡片颜色
    val bgColor = MaterialTheme.colorScheme.surfaceBright
    // 2026-12-17 修改：去掉了阴影
    // val elevation = 4.dp
    // 如果课程名为空就返回
    if (course.name.isBlank()) return
    Box(modifier = Modifier.background(bgColor).clickable { onClick() }) {
        Text(text = course.name)
    }
}
```

### 正例（枚举与数据字段清晰、反面边界明确、非冗余 `@param`、防回归说明到位）

```kotlin
/** 交互控件的三级按压反馈模式，严格按组件层级分流，禁止跨级混用。 */
enum class PressLook {
    /** 卡片与列表行专用：10% 内容色状态层 + 水波纹，严禁缩放。 */
    INK,
    /** 常规按钮专用：浅色降不透明度至 75%，深色叠加 20% 白色。 */
    TINT,
    /** 顶栏胶囊与弹窗主按钮专用：ElasticPress 物理微弹反馈。 */
    ELASTIC,
}

/**
 * 课表网格内的单个课程块。
 *
 * 仅用于主课表网格渲染；如需展示课程详情弹窗或列表卡片，请改用 [CourseDetailCard]。
 * 当 [course] 名称为空时静默跳过渲染，避免脏导入数据撑破网格布局。
 *
 * @param course 不可变课程展示模型（节次索引为 1-based）。
 */
@Composable
fun CourseCard(
    course: Course,
    onClick: () -> Unit,
) {
    if (course.name.isBlank()) return

    // NOTE: 必须先过滤空名称再绑定 clickable，防止不可见占位块截获下方空白格子的点击事件（防回归）
    Box(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceBright)
            .clickable(onClick = onClick),
    ) {
        Text(text = course.name)
    }
}
```

---

## 8. Codex 入口与应用

项目入口为项目根目录 `AGENTS.md`，全局入口为 `~/.codex/AGENTS.md`。两个入口均链接各自同内容的规范文件，并独立概述核心强制条款。按受影响代码维护既有注释，保留语言工具要求的语法和机器指令。此文档中的源码示例仅供说明。
