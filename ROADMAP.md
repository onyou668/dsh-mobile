# 跨平台规划

## 已落地

- `nsh/` 是唯一的 Native Shell 应用源码目录，维护界面、宿主调用约定和界面测试。
- `android/app-kotlin/` 提供 Kotlin + Compose 应用，`android/app-nsh/` 提供 Native Shell 的 Android 宿主。两版保留独立应用 ID 和图标，可同时安装。
- `android/runtime/` 共用 Android 本地引擎和运行时安装逻辑，`scripts/android/` 集中构建、签名和验收。
- 两版对齐本地与远程引擎、设置、网页加载、刷新和失败回退等行为。Harness 网页负责会话与工作区界面。

## 后续

- 为 ARM64 实机补验首次安装运行时、本地和远程切换及网页交互。验收步骤见 [README](README.md#双版本验收)。
- 新增 iOS 或 Windows 宿主时，在对应平台目录接入系统 WebView 和引擎能力，复用 `nsh/` 界面和宿主约定。各平台的本地引擎能力以平台验证结果为准。
