# Changelog

## 未发布

## v1.0.2

[GitHub Release](https://github.com/onyou668/dsh-mobile/releases/tag/v1.0.2)

### 新增

- 发布 Kotlin Compose 和 Native Shell 两份 Android ARM64 安装包。两版使用独立的应用 ID 和图标，可同时安装，均支持本地引擎与远程 HTTPS。

### 修复

- 修复 Android WebView 高度计算异常导致工作区选择器和部分网页设置页无法正常展开的问题。
- 保存引擎选择失败时恢复上一次设置，并保留原页面。
- 统一两版切换引擎时的目标网页检查。目标跳转到其他站点或超时时，保留原引擎和页面。
- 构建时校验 ARM64 运行时清单与已发布下载包一致，避免打包配置与下载资产不匹配。

### 项目结构

- 将可复用的 Native Shell 界面和测试集中到 `nsh/`，Android 两个应用共用 `android/runtime/` 和构建流程。

## v1.0.1（本地验收）

- 修复 Android WebView 中工作区选择器高度为零，以及 Models 和 Agent presets 无法正常显示的问题。该修复随 v1.0.2 公开发布。

## v1.0.0

[GitHub Release](https://github.com/onyou668/dsh-mobile/releases/tag/v1.0.0)

- Android 界面迁移到 Kotlin + Jetpack Compose。首次使用本地引擎时按需下载运行时。
- 修复本地引擎启动到网页显示之间的白屏，以及关闭欢迎提示后出现的布局白屏。
- 切换引擎时等待目标 Harness 页面加载成功。目标加载失败时保留原引擎和页面。
- 改善初始化进度、错误提示和刷新反馈。

## runtime-android-arm64-r17

[GitHub Release](https://github.com/onyou668/dsh-mobile/releases/tag/runtime-android-arm64-r17)

- 发布首次启动本地引擎所需的 ARM64 运行时 `rootfs-arm64-v8a.tar.xz`，大小为 201331528 字节。
- 运行时 SHA-256 为 `6628cc66ae80082f9d21f099b31e9bc4fe97b2756daaa361a1819b5b64b82bb8`。
- 该发行页也保留早期的 Android `0.4.0` 安装包。
