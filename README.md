# DSH Mobile

Native Shell 手机应用。Android 内置版默认自动初始化本地引擎，就绪后打开 DSH 网页。会话侧栏由 Harness 网页提供。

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

## 构建 Android ARM64 按需下载版

使用 JDK 17 或更高版本、Gradle 9.3.1 和 Android SDK 36。先准备以下两项构建输入。

- 从 [DSH Go 发布清单](https://dl.chimneys.ai/update.json) 获取 ARM64 APK 和对应 SHA-256，把匹配的运行时提取到 `.nsh/runtime-arm64`。当前验证过的发布版本为 DSH Go 2.3.3，内含 DeepSeek Harness 0.3.0-rc.2。
- 从 [Native Shell 0.11.0 发布页](https://github.com/longbridge/nsh/releases/tag/v0.11.0) 下载 Android embedding SDK，验证发布摘要后将 `nsh.aar` 放到 `.nsh/android-embed/nsh.aar`。使用同版本 `nsh` 构建界面资源。

```powershell
python stage_android_runtime.py <DSH_Go_ARM64_APK> .nsh/runtime-arm64 --sha256 <APK_SHA256>
nsh test .
nsh build App.tsx --release --out .nsh/android-embed-assets/nsh
gradle -p android :app:assembleDebug
```

调试 APK 输出到 `android/app/build/outputs/apk/debug/`。ARM64 APK 包含运行时清单、许可证及启动器，rootfs 由 App 下载。更新运行时需要同步固定的 Release 下载地址以及包内清单中的大小和 SHA-256。侧载构建使用目标 SDK 28，以支持 PRoot 启动应用目录内的 Linux 程序。首次安装运行时建议预留 1.2 GB 可用空间。

构建侧载发行版时，把 Gradle 任务换成 `:app:assembleRelease`，再用 `apksigner` 和发行密钥签署产出的 APK。0.2.0 发行版使用本地发行证书，后续覆盖升级须沿用同一证书。如果手机上装有同包名的调试版，请先备份本地数据，再卸载调试版并安装发行版。

在连接的测试设备上运行下面的命令，可验证本机引擎启动和 HTTP 登录。测试结束时会停止引擎。

```powershell
gradle -p android :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w dev.nativeapps.dshmobile.test/dev.nativeapps.dshmobile.EngineSmoke
```

对于 x86_64 模拟器，先将同版 x86_64 运行时放到 `.nsh/runtime/x86_64`，并在上面的 Gradle 命令中加 `-PemulatorRuntime=true`。安装时使用 `android/app/build/emulator/outputs/apk/` 下的两个 APK。

## 构建 WebView 连接版

在项目目录运行以下命令。首次运行 Android 打包命令需要安装 Native Shell 的 Android 组件。

```powershell
nsh test .
nsh package --target android --abi arm64-v8a .
```

连接版 Android APK 默认输出到 `.nsh/out/`。iOS 打包使用 macOS 和 Xcode，通过 `nsh package --target ios .` 生成应用包，真机安装需要配置签名。
