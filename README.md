<div align="center">

<img src="./docs/readme-preview/dawn-course-logo.svg" alt="Dawn Course" width="128" height="128" />

# Dawn Course

**破晓课程表 · 免费、开源、无广告、本地优先的 Android 课程表应用**

面向高校学生日常学习、多方式教务导入与离线协作的现代课程表平台

<p align="center"><img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" /> <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.2" /> <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose Material 3" /> <img src="https://img.shields.io/badge/Architecture-MVVM%20%2B%20Clean-0EA5E9" alt="MVVM + Clean Architecture" /> <img src="https://img.shields.io/badge/Data-Local--First-10B981" alt="Local-First" /> <a href="./LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue" alt="License GPL-3.0" /></a></p>

[界面预览](#界面预览) · [官网](https://hf-cygg.github.io/Dawn-Course/) · [功能概览](#功能概览) · [核心原则](#核心原则) · [快速开始](#快速开始) · [技术栈与版本](#技术栈与版本) · [项目结构](#项目结构) · [脚本体系](#脚本体系) · [开源协议](#开源协议) · [Releases](https://github.com/HF-CYGG/Dawn-Course/releases)

</div>

---

> **官网**：<https://hf-cygg.github.io/Dawn-Course/>（源码位于 [`website/`](./website)，部署与排障见 [`website/DEPLOYMENT.md`](./website/DEPLOYMENT.md)）

> [!IMPORTANT]
> **升级提示**：旧版后端服务已停止维护，请旧版本用户尽快升级至 **`v2.0.0.0`**。

破晓课程表（Dawn Course）覆盖“教务导入、日常课表展示、调课提醒、多通道离线互传、多人忙闲比对与排班、本地加密备份与同步”完整使用流程，坚持**用户数据主权**与**本地优先**原则：

- **本地优先与离线可用**：不强制云账号，核心课表、导入、互传、闹钟与忙闲比对均可离线运行，支持本地备份与可选 WebDAV 同步。
- **多入口教务导入**：内置高校教务目录与通用教务智能识别，同时支持课表文件导入（HTML / XLSX / CSV / ICS / WakeUp）、WakeUp 分享口令与强智 API。
- **现代视觉与协作工具**：支持自定义壁纸与实时磨砂玻璃浮层、Jetpack Glance 桌面小组件、多通道离线课表互传、多人比对排班与智能课程闹钟。

技术栈：Kotlin、Jetpack Compose（Material 3）、Hilt、Room（SQLCipher）、Navigation Compose、Jetpack Glance、QuickJS、WorkManager。

## 界面预览

### 课表主视图与课程详情

<table>
  <tr>
    <th width="50%">图 1：周课表与自定义壁纸</th>
    <th width="50%">图 2：课程详情与快捷操作</th>
  </tr>
  <tr>
    <td align="center"><img src="./docs/readme-preview/timetable-week.webp" alt="周课表与自定义壁纸" width="260" /></td>
    <td align="center"><img src="./docs/readme-preview/course-detail.webp" alt="课程详情与快捷操作" width="260" /></td>
  </tr>
</table>

### 多方式教务与课表导入

<table>
  <tr>
    <th width="33.33%">图 3：选择导入方式</th>
    <th width="33.33%">图 4：高校教务目录检索</th>
    <th width="33.33%">图 5：通用教务智能识别</th>
  </tr>
  <tr>
    <td align="center"><img src="./docs/readme-preview/import-methods.webp" alt="选择导入方式" width="235" /></td>
    <td align="center"><img src="./docs/readme-preview/import-school-picker.webp" alt="高校教务目录检索" width="235" /></td>
    <td align="center"><img src="./docs/readme-preview/import-generic-edu.webp" alt="通用教务智能识别" width="235" /></td>
  </tr>
</table>

### 协作工具、离线互传与设置

<table>
  <tr>
    <th width="33.33%">图 6：协作与智能工具</th>
    <th width="33.33%">图 7：多通道离线课表互传</th>
    <th width="33.33%">图 8：设置与个性化中心</th>
  </tr>
  <tr>
    <td align="center"><img src="./docs/readme-preview/collaboration-tools.webp" alt="协作与智能工具" width="235" /></td>
    <td align="center"><img src="./docs/readme-preview/transfer-methods.webp" alt="多通道离线课表互传" width="235" /></td>
    <td align="center"><img src="./docs/readme-preview/settings.webp" alt="设置与个性化中心" width="235" /></td>
  </tr>
</table>

### 桌面小组件

<table>
  <tr>
    <th width="100%">图 9：桌面课程小组件（实时进度与明日切换）</th>
  </tr>
  <tr>
    <td align="center"><img src="./docs/readme-preview/desktop-widget.webp" alt="桌面课程小组件" width="520" /></td>
  </tr>
</table>

## 功能概览

### 课表与个性化展示

- **周视图 / 今日视图**：支持手势左右切周与下拉查看今日课程，切换流畅自然。
- **课程管理与调课**：支持查看与编辑课程名称、地点、教师、周次及颜色，提供快捷单次调课。
- **多课表与多学期管理**：支持创建与切换多套课表，独立维护学期与作息时间表。
- **自定义壁纸与磨砂玻璃**：支持自定义背景壁纸、高斯模糊、亮度调节及实时对齐的磨砂玻璃浮层。
- **Material You 主题**：支持 Material 3 动态取色、浅色/深色与跟随系统外观。
- **桌面小组件（Jetpack Glance）**：提供进行中课程进度条、一键切换“看明日”与半透明自适应卡片风格。

### 智能导入与教务同步

- **高校教务网页导入**：内置高校教务目录，支持首字母索引、校名/别名/网址检索与最近使用记录。
- **通用教务智能识别**：自动检测当前页面教务类型与解析方式，兼容新正方、强智、青果、树维等主流系统。
- **多种外部导入入口**：支持课表文件导入（HTML、XLSX、UTF-8 CSV、ICS、WakeUp 导出）、WakeUp 分享口令与强智 API 导入。
- **教务同步中心**：集中展示同步状态、课表变更记录与更新审核。
- **内置解析脚本体系**：本地内置多套教务提取与 HTML 解析脚本，不依赖外部解析服务即可完成导入。

### 协作与智能工具

- **课表共享与离线互传**：支持 `.dawnshare` 分享、保存文件、局域网、蓝牙、二维码与 NFC 多种通道，离线即可互传整份课表、指定课程与作息。
- **多人比对与排班**：离线比对多人共同空闲时段，便于社团、班委或团队高效排班。
- **组织协作**：按需手动连接并授权后支持组织级课表协作能力。
- **智能课程闹钟**：根据早课或当日首课自动计算并设置闹钟。
- **贴心提醒与维护**：上课提醒、自动静音/免打扰策略与应用内更新检查。

### 数据安全、备份与同步

- **本地加密持久化**：基于 Room 与 SQLCipher 保障本地数据安全，核心能力全程离线可用。
- **本地备份与还原**：支持导出/导入备份文件，还原前展示清晰预览信息。
- **WebDAV 同步（可选）**：用于跨设备备份文件上传与下载，支持按需或自动同步策略。

## 核心原则

本项目严格遵循以下原则：

1. **永久免费 & 开源**：遵循 GPL-3.0 协议，代码透明可审查。
2. **零干扰**：无广告、无会员强绑定、无非必要推送。
3. **本地优先**：核心功能离线可用，不强制依赖云端服务。
4. **可迁移**：提供多种导入与离线互传方式，支持完整备份与还原。
5. **可维护**：以可测试性、可替换性、长期维护为第一优先级。

## 快速开始

### 环境要求

- **JDK**：17+
- **Android Studio**：需支持 AGP 9.x 的版本（建议使用当前最新稳定版）
- **Android SDK**：Compile SDK 37（`minSdk 26` / `targetSdk 36`）

### 构建步骤

1. 克隆仓库：

   ```bash
   git clone https://github.com/HF-CYGG/Dawn-Course.git
   ```

2. 用 Android Studio 打开项目根目录，等待 Gradle Sync 完成
3. 连接真机或启动模拟器
4. 运行 `app` 模块

可选（推荐）：安装 Git 钩子以确保提交前自动执行质量检查：

```bash
./gradlew installGitHooks
```

## 技术栈与版本

以下版本信息以仓库默认配置为准；完整依赖以 [gradle/libs.versions.toml](./gradle/libs.versions.toml) 为最终来源。

- **语言**：Kotlin 2.2.10（AGP 9.3.1）
- **UI**：Jetpack Compose（Material 3，BOM 2026.08.00）
- **架构**：MVVM + Clean Architecture（App / Domain / Data / UI 分层）
- **依赖注入**：Hilt 2.60.1
- **异步**：Coroutines 1.10.2 + Flow
- **数据库与安全**：Room 2.8.4 + SQLCipher 4.18.0 + DataStore 1.2.1
- **网络**：Retrofit 2.11.0 + OkHttp 5.5.0
- **图片加载**：Coil 2.7.0
- **导航**：Navigation Compose 2.10.0
- **小组件**：Jetpack Glance 1.1.1
- **扫码与离线传输**：CameraX 1.6.2 + ZXing 3.5.4
- **脚本引擎**：QuickJS 3.2.3
- **后台任务**：WorkManager 2.11.2

## 项目结构

项目采用多模块结构，强调边界清晰与依赖方向可控：

```text
DawnCourse/
├── app/                # 壳工程：Application 初始化 / DI / 导航
├── core/               # 核心层
│   ├── data/           # 数据层：Repository 实现 / DB / DataStore / Sync
│   ├── domain/         # 领域层：UseCase / Model（纯 Kotlin，可测试）
│   └── ui/             # 通用 UI：设计系统 / 主题 / 共享组件
├── feature/            # 功能层（相互解耦）
│   ├── timetable/      # 周课表 / 今日课表 / 课程详情与调课
│   ├── import/         # 教务网页 / 文件 / WakeUp / 强智 API 导入
│   ├── widget/         # Jetpack Glance 桌面小组件
│   ├── settings/       # 设置 / 外观 / 多课表管理 / 备份与同步
│   ├── transfer/       # 离线课表共享与多通道互传
│   ├── availability/   # 多人忙闲比对与排班
│   ├── alarm/          # 智能课程闹钟与提醒
│   ├── edusync/        # 教务同步中心与变更审核
│   ├── organization/   # 组织协作能力
│   └── update/         # 应用内更新检查
├── benchmark/          # 性能基准测试
└── baselineprofile/    # 启动与渲染基线配置文件
```

服务端不属于本仓库，独立维护在
[HF-CYGG/DawnCourse-server](https://github.com/HF-CYGG/DawnCourse-server)。本地若存在被忽略的
`server/` 目录，它只是独立仓库的工作副本，不会由 Dawn Course 的 GitHub Actions 自动同步。
涉及 App 与服务端协议的发布必须分别更新、验证并提交两个仓库，并在发布概要中记录双方 commit hash；
不得恢复已删除的常驻跨仓库同步 Token。

### 分层依赖（强制）

- UI → ViewModel → UseCase → Repository → DataSource
- `feature` 模块之间不直接依赖
- UI 不直接访问 DAO
- ViewModel 不持有 Android Context

## 脚本体系

课表导入与教务同步依赖客户端内置的 JavaScript 交互与解析脚本，由 QuickJS 与 WebView 协同执行：

- **WebView 交互与提取脚本**：`app/src/main/assets/js/` 与 `feature/import/src/main/assets/school-catalog/`
- **教务 HTML 解析器**：`feature/import/src/main/assets/parsers/`（包含 `common_parser_utils.js`、`zhengfang.js`、`qiangzhi.js`、`kingosoft.js` 等）

如需贡献新的教务系统适配脚本，请参考：

- [教务系统解析脚本开发指南](./parser_contribution_guide.md)

## 常见问题（FAQ）

- **为什么强调本地优先？**  
  因为课程数据属于用户个人数据资产，应当离线可用、可迁移、可备份，并尽量避免强绑定云账号。
- **WebDAV 是必须的吗？**  
  不是。WebDAV 同步是可选能力，用于跨设备备份文件的上传/下载，不影响核心功能离线使用。
- **离线互传、忙闲比对和智能闹钟需要联网吗？**  
  不需要。课表互传、多人忙闲比对与智能课程闹钟均可离线使用；仅在您手动连接组织协作或打开教务同步页时才会访问网络。

## 贡献指南

欢迎提交 Issue 与 Pull Request。

- 反馈 Bug：请提交 Issue，并尽量附带复现步骤、设备信息与日志
- 功能建议：请提交 Issue 说明使用场景与期望行为
- 安全问题：请参阅 [SECURITY.md](./SECURITY.md)
- 代码规范：
  - 保持代码整洁，通过必要的构建与静态检查
  - 关键逻辑请添加中文注释（参见 [docs/CODE_COMMENT_RULES.md](./docs/CODE_COMMENT_RULES.md)）
  - 遵守 UI 设计规范（参见 [docs/DESIGN_RULES.md](./docs/DESIGN_RULES.md)）与模块分层依赖方向

## 开源协议

本项目采用 [GNU General Public License v3.0 (GPL-3.0)](./LICENSE) 开源协议。
