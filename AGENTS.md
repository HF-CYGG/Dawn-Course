# AGENTS.md

本文件供 OpenAI Codex 使用。

本项目原始规则文件位于：

- `.trae/rules/00-memory-summary.md`
- `.trae/rules/00-project-overview.md`
- `.trae/rules/01-architecture.md`
- `.trae/rules/02-android-coding.md`
- `.trae/rules/03-ui-compose.md`

## Codex 工作要求

在修改本项目代码前，必须遵守以下规则：

1. 优先阅读并理解 `.trae/rules/` 目录下的项目规则。
2. 不要只根据局部文件猜测架构，应结合项目总览、架构规则、Android 编码规则和 Compose UI 规则。
3. 修改代码前先说明影响范围。
4. 修改完成后检查是否破坏现有架构分层。
5. 对 Android / Kotlin / Compose 代码，遵守 `.trae/rules/02-android-coding.md` 和 `.trae/rules/03-ui-compose.md`。
6. 对服务端、脚本同步、自动修复相关代码，优先遵守 `.trae/rules/01-architecture.md`。
7. 不要随意重构无关模块。
8. 不要删除已有注释、配置、脚本和规则文件，除非明确要求。
9. 输出中文说明。
10. 对复杂修改，先给方案，再执行代码修改。

## UI、动效与交互设计规则

Android UI、app 导航、`core/ui`、`feature` 页面及受影响设计系统的新增与改动必须遵守 [设计规范](docs/DESIGN_RULES.md)。改动前检查 §1–§5，按 §6 验收。审查问题按 What / Why / Fix 报告，Fix 给出具体修复建议。存量偏差按相应获授权任务逐项整改。

## 中文代码注释规范

新增或更新的人写注释及文档字符串使用简体中文，遗留注释随受影响代码维护。保留 API 标识、语言工具要求的标签和语法、许可证、SPDX、机器指令、生成及第三方注释原样。

注释说明意图、不变量、边界、防回归原因及必要的线程、安全和错误契约，避免机械逐行复述。模块说明适用边界和替代入口，关键字段及枚举项逐项说明。存在相应风险的公开 API 说明错误、线程和安全前提。KDoc 按项目约定置于 Kotlin 注解前，遵循中英文混排与 Markdown 规则。TSDoc 不重复 TypeScript 类型，纯 JavaScript 的 JSDoc 类型若为真实检查来源则保留。

使用带上下文的 `NOTE:`、`TODO(scope):`、`FIXME(scope):`、`HACK:` 和 `SAFETY:`。重构时保留并核准仍有效的防回归、边界和安全前提注释，代码与关联注释同次同步。

完整规范见 [中文代码注释规范](docs/CODE_COMMENT_RULES.md)。
