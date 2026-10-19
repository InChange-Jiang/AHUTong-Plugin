# AHUTong 插件开发指引

面向插件作者。按本文操作，**不需要 AHUTong 主仓库的任何源码**。

- 包格式：`.ahup` v3
- SDK：`com.ahu.ahutong:plugin-api:1.0.0`（PLUGIN_API_LEVEL = 1）
- 模板：本仓库（`sdk-repo/` 内已随包提供 SDK，可离线解析）

---

## 0. 先理解运行模型

插件是一个 APK，但不是独立 App：它由安大通加载、在安大通进程内运行。
一个 `.ahup` 包就是：

```
manifest.json    元数据 + 签名 + 签名证书（Base64 X.509）
plugin.apk       你的代码（自己的类、res、assets、.so）
icon.png         小工具页入口图标
```

`.ahup` 由构建任务自动生成，不要手工拼。

**核心约束：`plugin.apk` 里不能打包 Compose、androidx、Kotlin 标准库。**
它们在宿主里已经有一份，运行时由宿主的 ClassLoader 提供。模板里所有依赖都是
`compileOnly`，示例插件的 release APK 只有约 8 KB。

如果插件自己再打一份这些库，会出现两份同名类，表现为：

| 重复打包的内容 | 运行期症状 |
|---|---|
| `kotlin-stdlib` | 点开插件即崩：`ClassCastException: ... cannot be cast to kotlin.jvm.functions.Function2` |
| `androidx.compose.*` 等 | 点开插件即崩：`IllegalStateException: ViewTreeLifecycleOwner not found from ComposeView` |
| `com.ahu.ahutong.core.plugin.*`（契约） | 插件能安装但装载失败：`<入口类> 未实现 AhuPlugin` |

所以：**不要**把任何 `compileOnly` 改成 `implementation`。

---

## 1. 环境要求

| 项 | 要求 |
|---|---|
| JDK | 17 或更高（构建、`keytool`、`java` 都用它） |
| Android SDK | platform 36、build-tools 36 |
| Gradle | 用工程自带 wrapper（9.2.0），首次运行会联网下载 |
| 网络 | 首次构建需要访问 `google()` / `mavenCentral()` 下载 AGP 与 Compose |
| Android Studio | 非必需，命令行可完成全部流程 |
| adb | 仅装机/看日志时需要 |
| 测试设备 | 支持插件（format 3 / PLUGIN_API_LEVEL 1）的安大通版本 |

安装插件时还需在安大通「小工具 → 插件」中打开 **开发者选项：允许安装插件**。

`java -version` 应显示 17+。若机器上有多个 JDK，设置 `JAVA_HOME` 指向 17+。

### SDK 路径

AGP 需要知道 Android SDK 位置，二选一：

- Android Studio 打开工程时自动生成 `local.properties`；
- 命令行：设置环境变量 `ANDROID_HOME`，或自己建 `local.properties`：

```properties
sdk.dir=/path/to/Android/Sdk
```

Windows 示例（正斜杠可用）：

```properties
sdk.dir=C:/Users/<you>/AppData/Local/Android/Sdk
```

macOS 默认：`/Users/<you>/Library/Android/sdk`
Linux 默认：`/home/<you>/Android/Sdk`

缺这一步会报 `SDK location not found`。

---

## 2. 五分钟跑通示例

### 2.1 构建

macOS / Linux：

```bash
./gradlew ahupPackage
```

Windows（CMD / PowerShell）：

```bat
gradlew.bat ahupPackage
```

任务会：编译 release → R8 → 用你的密钥签名 → 打成 `.ahup`。

成功输出示例：

```
> Task :plugin:ahupPackage
AHUP  <工程目录>/plugin/build/ahup/hello_plugin-1.0.0.ahup  (59783 bytes)
signer fingerprint = <64 位十六进制指纹>

BUILD SUCCESSFUL
```

> 首次构建会自动在 `~/.ahup/keys/<id>.p12` 生成 RSA 密钥（口令默认 `ahup-dev`），
> 不需要任何手工准备。每次新生成的指纹都不同，上面只是格式示意。

### 2.2 独立验签

```bash
java tools/AhupCheck.java plugin/build/ahup/hello_plugin-1.0.0.ahup
```

期望：

```
id/version/entry = hello_plugin / 1.0.0 / com.example.helloplugin.HelloPlugin
fingerprint match = true
signature valid   = true
cert subject      = CN=hello_plugin,O=AHUTong Plugin Dev,C=CN
RESULT            = PASS
```

`RESULT = FAIL` 说明包没走签名流程，不要分发。

### 2.3 签名密钥（默认自动生成）

首次 `ahupPackage` 会自动在 `~/.ahup/keys/<插件id>.p12` 生成 RSA 密钥
（PKCS12，口令默认 `ahup-dev`），通常不需要手动操作。

需要提前生成或自定义口令时：

```bash
keytool -genkeypair -v -keystore "$HOME/.ahup/keys/<插件id>.p12" -storetype PKCS12 -alias <插件id> -keyalg RSA -keysize 2048 -validity 10000 -storepass <口令> -keypass <口令> -dname "CN=<插件id>,O=AHUTong Plugin Dev,C=CN"
```

Windows（CMD）把 `"$HOME/..."` 换成 `"%USERPROFILE%\.ahup\keys\<插件id>.p12"`。

- 文件名必须与 `ahup.json` 的 `id` 一致（打包任务按 `<id>.p12` 查找）。
- 自定义口令时，构建加 `-Pahup.keyPass=<口令>`。
- **不要删除或覆盖这个文件**：删掉后下次构建会生成新身份，已安装用户会看到
  `E_SIGNER_CHANGED`，必须先卸载旧版。请自行备份。
- 不要把 key 提交进仓库。

### 2.4 装机

```bash
adb push plugin/build/ahup/hello_plugin-1.0.0.ahup /sdcard/Download/
```

然后在安大通里：

1. 底部导航进入 **小工具** 页，滑到底部 **插件** 卡片；
2. 打开 **开发者选项：允许安装插件**（首次需阅读 10 秒须知）；
3. 点 **安装插件包（.ahup）**，从文件选择器选刚推上去的包；
4. 确认弹窗会显示插件标题/版本、作者、API/SDK、声明能力、签名状态；
5. 点 **安装**。插件会出现在插件列表，以及小工具页的「插件」分组。

签名状态的含义：

| 状态 | 含义 |
|---|---|
| 官方开发 | AHUTong 团队证书 |
| 同一作者（已信任） | 与已安装版本指纹一致 |
| 新作者 + 指纹 | 首次安装，设备记住该指纹（TOFU） |
| 签名无效 | 包内容与签名不符，**不要安装** |
| 未签名 | 仅开发者模式可装，风险自负 |

同一 id 覆盖安装时若指纹变化，安装按钮会锁住并提示先卸载。

### 2.5 看日志

```bash
adb logcat -s PluginRegistry:V RuntimePluginLoader:V AhupInstaller:V PluginRoute:V PluginCameraService:V
```

关键输出：

- `PluginRegistry: 插件注册表：内置 0 个，运行期 1 个`
- `AhupInstaller: 插件已安装：<id> v<ver>（format 3，API 1）`
- `RuntimePluginLoader`：装载失败时打印完整异常

即使 logcat 不可用，插件管理区列表下方也会直接显示 `装载失败：<id>: <异常>`。

---

## 3. 工程结构

```
.
├─ settings.gradle.kts          # google / mavenCentral / sdk-repo
├─ build.gradle.kts             # AGP + Kotlin + Compose 插件版本
├─ gradle.properties            # kotlin.stdlib.default.dependency=false ← 不要删
├─ gradlew / gradlew.bat
├─ sdk-repo/                    # 随包分发的 plugin-api / plugin-platform（Maven 布局）
├─ tools/AhupCheck.java         # 独立验签工具
├─ buildSrc/src/main/kotlin/ahup/
│  ├─ AhupPackTask.kt           # 签名 + 打 ZIP
│  └─ AhupKeyTask.kt            # 首次构建自动生成密钥
└─ plugin/
   ├─ build.gradle.kts          # 全 compileOnly + ahupPackage 任务
   ├─ ahup.json                 # ★ 元数据的唯一来源
   ├─ proguard-rules.pro        # 入口类 keep + 缺类 dontwarn
   ├─ icon.png                  # 小工具页图标
   └─ src/main/
      ├─ AndroidManifest.xml    # 空 manifest：<manifest />
      └─ java/com/example/helloplugin/HelloPlugin.kt
```

`sdk-repo/` 让工程不依赖 AHUTong 主仓库或开发者机器的 Maven 缓存，任何机器 clone 后直接构建。
团队升级契约时，会以新的 `sdk-repo/` 内容或更高版本号分发。

---

## 4. 写一个自己的插件

### 4.1 复制模板

把整个工程复制一份（排除 `build/`、`.gradle/` 等构建产物），改 `settings.gradle.kts`
里的 `rootProject.name` 为你的插件名。

### 4.2 要改的四处

1. **包名 / 类名**：在 `plugin/src/main/java/` 下建自己的包，实现 `AhuPlugin`。
2. **`plugin/build.gradle.kts`**：`namespace` 与 `applicationId`。
3. **`plugin/ahup.json`**：

   | 字段 | 说明 |
   |---|---|
   | `id` | 全局唯一，只允许 `[a-z0-9_]+`（运行期按此校验） |
   | `title` / `summary` | 小工具卡片标题与副标题 |
   | `entryClass` | 入口类全限定名，`public` 且有无参构造 |
   | `version` | 插件版本；与 `build.gradle.kts` 的 `versionName` 一起改 |
   | `author` | 署名 |
   | `tint` | 入口图标配色，`0xAARRGGBB` |
   | `capabilities` | `NETWORK` / `PLUGIN_STORAGE` / `CAMERA` 的子集，可为空 |
   | `apiLevel` | 新插件填 `1`，除非用到了更新的契约 |
   | `icon` | 固定 `icon.png` |

4. **入口类里的 `meta`**：与 `ahup.json` 保持一致。
   运行期宿主会用 `ahup.json` 覆盖 `meta`（含图标），但 `PluginMeta` 仍会校验 `id` 格式。

插件可以带自己的 `res/`，`R.xxx` 指向插件自己的资源表；
**不要引用宿主的 `com.ahu.ahutong.R`**，也不要引用 `com.ahu.ahutong.ui.*` / `data.*`。

### 4.3 构建、验签、装机

重复第 2 节的 2.1 → 2.2 → 2.4。

升级版本时同时改 `ahup.json.version` 和 `versionName`，用同一把 key 重新打包即可覆盖安装。

### 4.4 结构自检（可选）

确认没有把宿主库打进插件：

```bash
cd "$(mktemp -d)"
jar xf /path/to/plugin/build/ahup/<id>-<version>.ahup
jar xf plugin.apk
"$ANDROID_HOME/build-tools/36.0.0/dexdump" -l plain classes.dex | grep "Class descriptor"
```

示例插件只有 6 个类，其中只有一个是你的入口类：

```
Class descriptor  : 'La/a;'
...
Class descriptor  : 'Lcom/example/helloplugin/HelloPlugin;'
```

Windows 用 `%ANDROID_HOME%\build-tools\36.0.0\dexdump.exe`，过滤改成 `findstr "Class descriptor"`。

> **不要用字符串搜索判断**“有没有打包 androidx”：DEX 的字符串池里必然出现对宿主类的
> 方法描述符引用，`grep` 命中是误报。只有 `Class descriptor` / `class_defs_size` 才算类定义。

---

## 5. 契约速查

### 5.1 入口

```kotlin
interface AhuPlugin {
    val meta: PluginMeta
    val capabilities: Set<PluginCapability>
    fun createContentView(context: Context, host: PluginHostServices): View
    fun onDestroy()
}
```

最小实现：

```kotlin
class MyPlugin : AhuPlugin {
    override val meta = PluginMeta(
        id = "my_plugin",
        title = "My Plugin",
        summary = "一句话简介",
        icon = PluginIcon.Resource(0),   // 运行期以包内 icon.png 为准
        tint = 0xFF607D8B,
        version = "1.0.0",
        author = "作者"
    )

    override val capabilities: Set<PluginCapability> = emptySet()

    override fun createContentView(context: Context, host: PluginHostServices): View =
        ComposeView(context).apply { setContent { MyScreen(host) } }

    override fun onDestroy() {}
}
```

- `createContentView` 在主线程调用，返回**填满父容器**的 View（宿主用 `AndroidView` 承载）。
- 离开插件页时宿主调用 `onDestroy()`：在这里释放相机、停止动画、取消自己的线程。
- 插件自己建的 `ComposeView` 会有独立的 Recomposer，这是正常的。

### 5.2 主题与 insets

宿主不消费插件子树的 insets，**插件必须自己处理**，否则内容会顶到状态栏：

```kotlin
@Composable
private fun Root(host: PluginHostServices) {
    val t = host.themeTokens()
    val scheme = if (t.isDark) darkColorScheme(
        primary = Color(t.primary), onPrimary = Color(t.onPrimary),
        background = Color(t.background), surface = Color(t.surface),
        onSurface = Color(t.onSurface), onSurfaceVariant = Color(t.onSurfaceVariant)
    ) else lightColorScheme(
        primary = Color(t.primary), onPrimary = Color(t.onPrimary),
        background = Color(t.background), surface = Color(t.surface),
        onSurface = Color(t.onSurface), onSurfaceVariant = Color(t.onSurfaceVariant)
    )
    MaterialTheme(colorScheme = scheme) {
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .systemBarsPadding()
        ) {
            // 你的 UI
        }
    }
}
```

`PluginThemeTokens`：`isDark / primary / onPrimary / background / surface / onSurface /
onSurfaceVariant / cornerRadiusDp / bodyFontSizeSp`（颜色为 ARGB Long）。

### 5.3 能力

| 能力 | 提供的方法 | 未声明就调用的后果 |
|---|---|---|
| `NETWORK` | `host.http()` | 抛 `PluginCapabilityDeniedException` |
| `PLUGIN_STORAGE` | `host.storage()` / `host.filesDir()` | 同上 |
| `CAMERA` | `host.camera()` | 同上 |
| 无需声明 | `host.pickImage()` / `host.close()` / `host.lifecycle` / `host.themeTokens()` | — |

代码里的 `capabilities` 是**唯一生效**的来源；`ahup.json` 的列表只用于安装弹窗展示，
两边必须一致。

### 5.4 HTTP

阻塞式，必须在后台线程调用：

```kotlin
scope.launch(Dispatchers.IO) {
    val resp = host.http().execute(
        PluginHttpRequest(
            method = "GET",
            url = "https://example.com/api",
            headers = mapOf("Accept" to "application/json"),
            body = null,
            connectTimeoutMs = 10_000,
            readTimeoutMs = 20_000
        )
    )
    val text = resp.bodyText()
    withContext(Dispatchers.Main) { /* 更新 UI */ }
}
```

- 六个参数都要显式传（契约刻意没有默认参数）。
- 这是裸客户端：**不带**宿主的 Cookie、登录态、拦截器。
- `PluginHttpResponse`：`code` / `headers` / `body`。

### 5.5 存储

```kotlin
host.storage().putString("draft", json)
val draft = host.storage().getString("draft")
val dir: File = host.filesDir()
```

按插件 id 隔离，卸载时清空。只支持 String / Long / Boolean，结构化数据请自行序列化。

### 5.6 相机

```kotlin
val camera = host.camera()
if (!camera.hasPermission()) {
    camera.requestPermission(object : PluginBooleanCallback {
        override fun onResult(granted: Boolean) { /* granted 后继续 */ }
    })
}

val preview: View = camera.createPreviewView()
val session = camera.startSession(preview, null)   // null = 不做逐帧分析

session.capture(object : PluginBitmapCallback {
    override fun onSuccess(bitmap: Bitmap) { /* 主线程回调 */ }
    override fun onError(message: String) { /* 失败 */ }
})
session.setTorch(true)

// 离开页面必须关（在 onDestroy 里）
session.close()
```

- 权限弹窗由宿主 Activity 承接。
- `startSession` 的 analyzer 在**后台线程**回调，Bitmap 短边 ≤ 480，只保最新帧。
- 相机由插件独占：重复 `startSession` 会先解绑旧会话。

### 5.7 生命周期与返回键

```kotlin
DisposableEffect(Unit) {
    val observer = object : PluginLifecycleObserver {
        override fun onResume() { /* ... */ }
        override fun onBackPressed(): Boolean = false  // true = 已消费，宿主不再 pop
    }
    host.lifecycle.addObserver(observer)
    onDispose { host.lifecycle.removeObserver(observer) }
}
```

`host.close()` 直接退出插件页。

### 5.8 回调必须用契约接口

```kotlin
// 正确
camera.requestPermission(object : PluginBooleanCallback {
    override fun onResult(granted: Boolean) { ... }
})

// 错误：编译能过，运行期 ClassCastException
camera.requestPermission { granted -> ... }
```

原因：Kotlin lambda 实现的是**插件侧**的 `Function2`，宿主侧的 lambda 类型不认。
所有跨边界的回调都用接口（契约里已提供 `PluginUriCallback` / `PluginBooleanCallback` /
`PluginBitmapCallback` / `PluginBitmapConsumer`）。

### 5.9 图片选择

```kotlin
host.pickImage(object : PluginUriCallback {
    override fun onResult(uri: Uri?) { /* uri 可能为 null */ }
})
```

Photo Picker，不需要权限。读流：

```kotlin
host.pluginContext.contentResolver.openInputStream(uri)
```

---

## 6. 硬性规则

1. 依赖一律 `compileOnly`；不要用 `implementation` 引入 compose / androidx / kotlin / coil / 协程。
2. 保留 `kotlin.stdlib.default.dependency=false`。
3. 不要打包 `com.ahu.ahutong.core.plugin.**`（契约必须由宿主加载）。
4. 只依赖 `core.plugin` 契约，不要静态引用宿主 `ui.*` / `data.*`。
5. 入口类 `public`、`public` 无参构造、与 `entryClass` 完全一致。
6. `id` 只允许 `[a-z0-9_]+`，全局唯一（同 id 视为同一插件，覆盖安装）。
7. 升级时 `ahup.json.version` 与 `versionName` 一起改。
8. 原生库只打 `arm64-v8a`（模板默认）。
9. 保持 R8 开启；入口类 `-keep` 与 `-dontwarn` 不要删。
10. 不要在 `createContentView` 里做网络/IO。
11. 图标固定文件名 `icon.png`，与 `ahup.json.icon` 一致。
12. 协程用宿主的 `kotlinx-coroutines-android`（模板已 `compileOnly`），不要换并发库。

---

## 7. 排错

| 现象 | 原因 | 处理 |
|---|---|---|
| `SDK location not found` | 没配 SDK 路径 | 见 §1 |
| 解析不到 `com.ahu.ahutong:plugin-api` | `sdk-repo/` 缺失或被改 | 恢复 `sdk-repo/`，确认 `settings.gradle.kts` 含该仓库 |
| `Failed to generate signing key with keytool` | 没有 JDK / `keytool` 不在 `JAVA_HOME` | 安装 JDK 17+ 并设置 `JAVA_HOME` |
| 安装弹窗 `E_FORMAT：包内缺少 ...` | 不是 `ahupPackage` 产物 | 重新构建 |
| `E_FORMAT：该插件是旧格式（v1）` | 旧格式包 | 用本模板重新打包 |
| `E_API_LEVEL：...` | 插件 `apiLevel` 高于宿主 | 降低 `apiLevel` 或升级宿主 |
| `E_SIGNER_CHANGED` | key 变了 / id 被占用 | 先在 App 内卸载旧版 |
| 装上了但卡片不出现 | 开发者开关关闭 / 装载失败 | 看插件区 `装载失败：...` 或 logcat |
| 点击闪退 `ClassCastException ... Function2` | 打包了 kotlin-stdlib | 检查 `gradle.properties` 与依赖是否为 `compileOnly` |
| 点击闪退 `ViewTreeLifecycleOwner not found` | 打包了 androidx | 同上，用 §4.4 确认类定义 |
| 装载失败 `未实现 AhuPlugin` | 打包了契约 | 契约必须是 `compileOnly` |
| `NoClassDefFoundError: androidx/...` | 用了宿主没有的库 | 只能用宿主已有的库（见下） |
| 内容被状态栏遮住 | 没处理 insets | `Modifier.systemBarsPadding()` |
| Git Bash 下 `adb push` 报路径错误 | MSYS 改写了 `/sdcard` | 用 `MSYS_NO_PATHCONV=1 adb push ...` 或 cmd/PowerShell |

宿主已提供的运行时库（可 `compileOnly`）：
Compose BOM 2025.10.01（ui / foundation / material3 / material-icons-extended）、
`io.coil-kt:coil-compose:2.7.0`、`kotlinx-coroutines-android:1.10.2`、
`kotlin-stdlib:2.2.21`；CameraX 经 `host.camera()` 使用，不要直接依赖。

---

## 8. 验收清单

1. `gradlew ahupPackage` 成功，打印 `AHUP ...` 与指纹。
2. `java tools/AhupCheck.java <包>` 输出 `RESULT = PASS`。
3. §4.4 自检：`class_defs_size` 是个位数，`Class descriptor` 中没有
   `androidx/`、`kotlin/`、`com/ahu/ahutong/core/plugin/`。
4. App 内安装：签名状态为「新作者 + 指纹」，安装无报错。
5. 小工具页「插件」分组出现卡片（图标、标题、作者正确）。
6. 点击进入，页面正常渲染，不闪退。
7. 返回键回到小工具页。
8. 旋转屏幕、切后台再回来，不崩。
9. 切换系统深浅色，`themeTokens().isDark` 与页面配色跟随。
10. 卸载后卡片消失；重装同包可再次打开。
11. 提升 `version` 用同一 key 重打包，覆盖安装成功。
12. 换 key 重打包，安装被锁并提示先卸载。

---

## 9. 边界

- **同进程运行**：插件能触及宿主内存，只装可信插件；开发者总开关默认关闭。
- **宿主库版本即契约**：插件用的是宿主的 Compose / 协程 / Coil 版本。
  需要新库或新 API，须先由宿主引入并发布新 SDK（`PLUGIN_API_LEVEL` 递增）。
- **不支持热重载**：每次改动都要重新打包、覆盖安装、重进插件页。
- **图标**：运行期以包内 `icon.png` 为准。
- **UI 边界是 View**：不要把 `@Composable` 函数作为契约参数。
- **无插件间通信**；拿不到学号、教务会话、其他插件的数据。
- 原生 `.so` 会由宿主从 APK 解出，但只支持 `arm64-v8a`（模板默认）。

---

## 附录：关键文件

| 想改什么 | 改哪里 |
|---|---|
| 入口类 / 包名 | `plugin/src/main/java/...`、`plugin/build.gradle.kts` |
| 标题 / 简介 / id / 版本 / 能力 / 图标名 | `plugin/ahup.json` |
| 图标 | `plugin/icon.png` |
| 依赖 | `plugin/build.gradle.kts`（只能 `compileOnly`） |
| R8 规则 | `plugin/proguard-rules.pro` |
| 打包逻辑 | `buildSrc/src/main/kotlin/ahup/AhupPackTask.kt`（一般不动） |
| 验签工具 | `tools/AhupCheck.java` |
| SDK 版本 | `sdk-repo/` 与 `plugin/build.gradle.kts` 中的坐标 |
