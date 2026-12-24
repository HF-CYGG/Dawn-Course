---
alwaysApply: true
---
# Jetpack Compose UI 规范

本规则始终加载，适用于 Android UI、Compose、动效及交互工作。新增或改动须遵守完整的 [UI、动效与交互设计规范](../../docs/DESIGN_RULES.md)。存量偏差按相应获授权任务逐项整改。

## 组件职责

- Composable 只负责 UI 渲染
- 不直接访问 Repository / UseCase

## 状态原则

- 单一数据源（Single Source of Truth）
- UI = f(state)

## 命名

- Screen：ScheduleScreen
- 组件：ScheduleGrid

## 性能规则

- 禁止在 Composable 中创建 Flow
- 使用 remember / derivedStateOf