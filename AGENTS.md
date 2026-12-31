# DSH Mobile 维护约定

- 发布或修复用户可感知的问题时，更新 [Changelog](CHANGELOG.md)。开发过程中写到「未发布」，发布时归入版本条目。每条说明写清用户遇到的现象和更新后的行为。
- 发布 Android 应用时，从同一提交构建 Kotlin 和 NSH 双版。以 `android/gradle.properties` 的版本为准，核对 APK 的版本和文件名，再将 `v<版本>` Git 标签打到对应的源码提交。
- 将该版本的 Changelog 条目同步到 GitHub Release，附上两份签名 ARM64 APK。发布后核对远端标签指向、应用版本、下载资产和 SHA-256。运行时使用独立的 `runtime-android-*` 标签。
- 修改启动、引擎切换或 WebView 交互时，按 [双版本验收](README.md#双版本验收) 分别验证两版，并记录实际验证的平台。
- 调整目录、宿主接口或新增平台前，阅读 [跨平台规划](ROADMAP.md)。
