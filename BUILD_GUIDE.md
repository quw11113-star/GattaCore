# GattaCore 框架编译指南

> 从零开始：下载工具 → 准备环境 → 编译 → 签名 → 安装

---

## 一、项目技术参数速查

| 参数 | 值 |
|------|----|
| compileSdk | 37 |
| minSdk | 33 (Android 13) |
| targetSdk | 37 |
| NDK | 30.0.16248370 |
| AGP (Android Gradle Plugin) | 9.4.1 |
| Kotlin | 2.4.20 |
| KSP | 2.3.12 |
| Gradle | 9.7.1 |
| Java Toolchain | 25 (即 JDK 25) |
| ABI | arm64-v8a 仅此一个 |

---

## 二、需要下载的软件

### 1. JDK 25 (Early Access)

这个项目使用 Java 25 工具链。Gradle 9.7.1 通过 `foojay-resolver-convention` 插件可以**自动下载**对应 JDK，所以你也可以跳过手动安装——首次编译时 Gradle 会自动从 Adoptium 拉取。

如果你想手动安装：

- **Oracle OpenJDK 25 EA**
  - 下载：https://jdk.java.net/25/
  - 选择 `Linux / AArch64` 或 `Windows / x64` 对应平台的 tar.gz / zip
  - 当前最新版本：`25-ea+26`（EA 版本号持续更新，选最新即可）

- **Eclipse Adoptium / Temurin 25**（等正式发布后可用）
  - 下载：https://adoptium.net/temurin/releases/
  - 项目的 `settings.gradle.kts` 已配置 foojay resolver，Gradle 会自动从这里拉

> **推荐做法**：本机安装任意 JDK 21+ 用于启动 Gradle，让 Gradle 的 foojay 插件自动下载 JDK 25 作为编译工具链。这样你不需要手动找 JDK 25 EA 包。

### 2. Android Studio + Android SDK

- **Android Studio**
  - 版本：**Meerkat Feature Drop (2024.3.2)** 或更新
  - 下载：https://developer.android.com/studio
  - 为什么需要这个版本：AGP 9.4.1 需要配套的 Studio 版本

- **Android SDK** (通过 Android Studio SDK Manager 安装)
  - SDK Platform：**API 37**（`compileSdk = 37` 必须）
  - SDK Build-Tools：**36.0.0 / 37.0.0** 或最新
  - NDK：**30.0.16248370**（精确版本，项目 `libs.versions.toml` 指定）
  - SDK Command-Line Tools：最新版

  在 Android Studio 中：`Settings → Languages & Frameworks → Android SDK`
  - SDK Platforms 标签页：勾选 `API 37`
  - SDK Tools 标签页：勾选 `NDK (Side by side)` → 展开选择 `30.0.16248370`

### 3. Git

- 下载：https://git-scm.com/downloads
- 版本：2.40+ 即可
- 用于拉取源码（如果源码已在本地则可选）

---

## 三、环境配置

### 1. 设置 ANDROID_HOME

确保环境变量 `ANDROID_HOME` 指向你的 Android SDK 路径：

```bash
# Linux / macOS
export ANDROID_HOME=$HOME/Android/Sdk

# Windows (PowerShell)
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
```

### 2. 确认 Gradle Wrapper

项目自带 `gradlew`（Gradle Wrapper），**不需要**全局安装 Gradle。Wrapper 会自动下载 Gradle 9.7.1。

```bash
# Linux / macOS
chmod +x gradlew

# 验证
./gradlew --version
```

首次运行会下载 Gradle 9.7.1（约 150MB），耐心等待。

### 3. JDK 自动下载

`settings.gradle.kts` 中已配置：
```kotlin
id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
```

这意味着只要你本机有 JDK 21+ 能启动 Gradle，编译时 Gradle 会自动从 foojay 下载 JDK 25 EA 到 `~/.gradle/jdks/`。

如果网络不好，手动下载 JDK 25 EA 后设置：
```bash
export JAVA_HOME=/path/to/jdk-25
```

---

## 四、编译

### Debug 包（日常测试用）

```bash
./gradlew assembleDebug
```

产出位置：
```
app/build/outputs/apk/debug/GattaCore-v3.11.230-debug.apk
```

Debug 包**自动使用 Android 默认 debug 签名**（`~/.android/debug.keystore`），可以直接安装到手机。

### Release 包（正式发布用）

```bash
./gradlew assembleRelease
```

产出位置：
```
app/build/outputs/apk/release/GattaCore-v3.11.230.apk
```

---

## 五、签名

### Debug 包

**不需要手动签名。** Gradle 自动使用系统 debug keystore 签名。直接 `adb install` 即可。

### Release 包

Release 包有两种情况：

#### 情况 A：提供签名环境变量（推荐）

项目的 `build.gradle.kts` 已配置从环境变量读取签名信息：

```bash
export GATTA_RELEASE_STORE_FILE=/path/to/your-keystore.jks
export GATTA_RELEASE_STORE_PASSWORD=你的密码
export GATTA_RELEASE_KEY_ALIAS=你的别名
export GATTA_RELEASE_KEY_PASSWORD=你的密钥密码

./gradlew assembleRelease
```

这样产出的 APK 已经签过名，可以直接安装。

#### 情况 B：没有 keystore，先创建一个

```bash
keytool -genkeypair \
  -alias gatta \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -keystore gatta-release.jks \
  -storepass 你想设的密码 \
  -keypass 你想设的密码 \
  -dname "CN=GattaCore, OU=Dev, O=Personal, L=Unknown, ST=Unknown, C=CN"
```

然后设置上面的 4 个环境变量指向它，再 `assembleRelease`。

#### 情况 C：不配环境变量直接编译 Release

Release APK 会产出，但**未签名**（`signingConfig` 为 null 时 AGP 不签名）。需要手动用 `apksigner` 签名：

```bash
# apksigner 在 Android SDK build-tools 目录下
$ANDROID_HOME/build-tools/37.0.0/apksigner sign \
  --ks gatta-release.jks \
  --ks-key-alias gatta \
  --out GattaCore-v3.11.230-signed.apk \
  app/build/outputs/apk/release/GattaCore-v3.11.230.apk
```

> **重要**：安装到已有 GattaCore 的手机上时，新 APK 的签名必须与手机上已安装版本一致，否则需要先卸载旧版。

---

## 六、安装到手机

```bash
# USB 连接手机，开启 USB 调试
adb install -r app/build/outputs/apk/debug/GattaCore-v3.11.230-debug.apk

# 或者 Release（需已签名）
adb install -r app/build/outputs/apk/release/GattaCore-v3.11.230.apk
```

也可以直接把 APK 传到手机上用文件管理器点击安装。

### 构建 Windows PC Agent 安装程序与测试

电脑端控制服务源码位于 `app/src/main/assets/pc-agent/`，可在 Windows 上运行脚本自动准备 `uv` / PyInstaller 并打包：

```powershell
# 运行 PC Agent Python 单元测试
$env:PYTHONDONTWRITEBYTECODE = '1'
python -B -m unittest discover -s app\src\test\pc_agent -v

# 打包独立安装程序：输出 build\pc-agent-dist\GattaCore-PCAgent-Setup.exe
powershell -ExecutionPolicy Bypass -File app\src\main\assets\pc-agent\build_installer_exe.ps1
```

---

## 七、常见问题

### Q：编译报 `Could not resolve JDK 25`
Gradle 的 foojay 插件在自动下载 JDK 25 EA。如果网络不通，手动下载 JDK 25 EA 并设置 `JAVA_HOME`。

### Q：`NDK not found` 或 `NDK version 30.0.16248370 not installed`
打开 Android Studio → SDK Manager → SDK Tools → NDK (Side by side) → 勾选 30.0.16248370。
或者命令行：
```bash
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "ndk;30.0.16248370"
```

### Q：`compileSdk 37 not found`
```bash
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-37"
```

### Q：ProGuard 报错 / minify 问题
目前 `app/build.gradle.kts` 中 `release` 构建类型配置为 `isMinifyEnabled = false` 与 `isShrinkResources = false`；若后续开启代码混淆，需检查 `proguard-rules.pro` 是否已覆盖新增的反射/`@Serializable` 类。

### Q：Windows 上运行 Robolectric 单元测试崩溃（`EXCEPTION_ACCESS_VIOLATION`）
当系统 `%TEMP%` 路径包含中文或非 ASCII 字符时，Robolectric 内置 SQLite/ICU 原生库可能崩溃。运行测试前将临时目录指向纯 ASCII 路径即可：
```powershell
$env:TEMP = 'E:\tmp'
$env:TMP = 'E:\tmp'
$env:JAVA_TOOL_OPTIONS = '-Djava.io.tmpdir=E:\tmp'
```

### Q：首次编译很慢
正常。Gradle 需要下载自身(~150MB) + JDK 25(~200MB) + 所有依赖(~500MB)。后续编译走缓存会快很多。

---

## 八、版本对应关系总结

| 组件 | 精确版本 | 下载来源 |
|------|---------|---------|
| Gradle | 9.7.1 | 自动 (wrapper) |
| JDK | 25 EA | 自动 (foojay) 或 https://jdk.java.net/25/ |
| AGP | 9.4.1 | 自动 (Maven Central) |
| Kotlin | 2.4.20 | 自动 (Maven Central) |
| KSP | 2.3.12 | 自动 (Maven Central) |
| Android SDK Platform | API 37 | SDK Manager |
| NDK | 30.0.16248370 | SDK Manager |
| Build-Tools | 37.0.0 | SDK Manager |
| Android Studio | Meerkat 2024.3.2+ | https://developer.android.com/studio |

---

*文档更新时间：基于 GattaCore v3.11.230 (versionCode 2026121904) 源码*
