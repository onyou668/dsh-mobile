# DSH Mobile

Android 提供 Kotlin + Jetpack Compose 和 Native Shell 两种界面。两版都通过系统 WebView 加载 Harness，首次默认使用本地引擎。

查看 [最新发行版](https://github.com/onyou668/dsh-mobile/releases/latest)、[更新记录](CHANGELOG.md) 和 [跨平台规划](ROADMAP.md)。

- 远程引擎使用手机可以访问的 HTTPS 地址。
- 点首页右上角的设置图标，选择默认引擎并填写远程地址。远程地址留空时，远程模式显示「远程引擎未配置」。
- 首次启动本地引擎时，从 [GitHub Release](https://github.com/onyou668/dsh-mobile/releases/tag/runtime-android-arm64-r17) 下载运行时。下载中断后重新打开 App 或点「重试」即可续传。进度包含下载、校验、解包和引擎启动。本地引擎通过就绪检查后进度到达 100%，随后打开网页。允许通知后，通知栏也显示进度。
- 已安装匹配版本的运行时可离线启动。选择远程引擎时可直接连接已配置的服务。
- 登录链接的查询参数和片段仅用于当次打开，保存的地址会移除这两部分。

引擎使用 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)。在安装了官方 CLI 的机器上，可用 `dsh --profile web --host 127.0.0.1 --port 8080 --no-open` 启动本机 Web 服务。

## 验证连接

对已运行的 Web 服务，首次连接时在 App 中粘贴服务启动后给出的完整登录链接。需要认证的 DSH 服务在收到未登录请求时可能返回 `401`，可用新的登录链接重新建立会话。

1. 在 ARM64 安卓手机上启动内置版，等待本地引擎初始化和网页打开。验证远程模式时，从右上角设置切换默认引擎并填写手机可访问的 HTTPS 登录链接。
2. 在网页里打开会话并发送一条消息，确认回复能持续显示。
3. 将 App 切到后台再返回，确认页面可继续操作。退出并重新打开 App，确认保存的服务地址会自动加载。

本地引擎仅监听回环地址，实际端口由引擎启动时给出。

在开发电脑上，可用 `node verify-harness.cjs <DSH CLI lib/bin.js 路径>` 验证官方 CLI 的启动与认证流程。脚本使用临时配置和随机回环端口，不调用模型接口，也不打印登录链接。

安装官方 Harness 0.4.0-rc.1 后，可用 `node verify-model-session.cjs <DSH CLI lib/bin.js 路径>` 验证 Web 会话。脚本使用临时配置和本地测试模型，检查消息提交、两段实时回复、会话完成和回复写入历史。

## Android 构建

跨平台 Native Shell 界面和界面测试位于 `nsh/`。`android/app-nsh/` 注册界面调用的宿主操作和网页视图。其他平台可以复用该界面，并实现相同的宿主约定。

Android 的 Compose 入口位于 `android/app-kotlin/`。两版共用 `android/runtime/` 和 Android 工程的版本号，应用 ID 分别为 `dev.nativeapps.dshmobile` 和 `dev.nativeapps.dshmobile.nsh`。

使用 JDK 17 或更新版本、Gradle 9.3.1、Android SDK 36 和 Build Tools 37.0.0。Native Shell 版另外需要 NSH 0.11.0 CLI 和同版发布的 Android 嵌入 AAR，将后者放在 `.nsh/android-embed/nsh.aar`。

```powershell
.\scripts\android\prepare-runtime.ps1 -RuntimeApk <ARM64_APK> -RuntimeApkSha256 <SHA256>
.\scripts\android\build.ps1 -App all -BuildType Release -Abi arm64-v8a -KeyStore <KEYSTORE>
.\scripts\android\build.ps1 -App all -BuildType Debug -Abi x86_64
gradle -p android -PemulatorRuntime=true :app-kotlin:assembleDebugAndroidTest
.\scripts\android\verify.ps1 -App all -Serial <ADB_SERIAL>
```

发行签名从 `DSH_MOBILE_SIGN_PASS` 读取密码。使用现有 Kotlin 发行证书可覆盖升级。签名 APK 和 SHA-256 文件输出到 `dist/`。从 [DSH Go 发布清单](https://dl.chimneys.ai/update.json) 获取运行时 APK 及其摘要。当前使用 DSH Go 2.3.3 的运行时。ARM64 用户首次启动本地引擎时下载 rootfs。x86_64 模拟器使用预先准备在 `.nsh/runtime/x86_64` 的匹配运行时。

## 双版本验收

在同一台设备并装后，对两版分别检查以下流程。

- 本地引擎启动、运行时进度、失败重试、下载包清理。
- 远程 HTTPS 登录、切回本地、远程加载失败后原页面恢复。
- 关闭入门提示、选择工作区、打开网页设置并切换页签、网站触发的文件选择。
- 刷新页面和退到后台后返回。

在 `nsh/` 目录执行 `nsh test .` 可独立运行界面测试。
