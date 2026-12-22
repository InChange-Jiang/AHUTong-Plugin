# AHUTong 插件开发指引

面向插件作者。按本文操作，**不需要 AHUTong 主仓库的任何源码**。

- 包格式：`.ahup` v3
- SDK：`com.ahu.ahutong:plugin-api:1.0.0`（PLUGIN_API_LEVEL = 1）
- 模板：本仓库（`sdk-repo/` 内已随包提供 SDK 与依赖版本，可离线解析）

---

## 0. 先理解运行模型

插件是一个 APK，但不是独立 App：它由安大通加载、在安大通进程内运行。
一个 `.ahup` 包就是：

```
manifest.json    元数据 + 签名 + 签名证书（Base64 X.509）
plugin.apk       你的代码 + 你打包的库（自己的类、res、assets、.so）
icon.png         小工具页入口图标
```

`.ahup` 由构建任务自动生成，不要手工拼。

**插件自带运行库，只有一小部分由宿主提供。** 宿主是 R8 混淆过的正式包，它自己的 Compose、协程、
Kotlin 都已经被改名裁剪，插件按原名去找是找不到的——所以这些库必须由插件自己打包，R8 会像普通
App 一样裁剪，示例插件的 release 包约 0.6 MB，用了图片/网络库的插件几 MB 是正常的。

模板把依赖分成两类，**不要改这个分法**：

| 由宿主提供（`compileOnly`，不打包） | 版本 | 为什么 |
|---|---|---|
| `androidx.lifecycle`（runtime / viewmodel / savedstate 支撑 / ktx） | 2.9.4 | 宿主通过 View 树上的标签把 `LifecycleOwner`、`ViewModelStoreOwner` 等对象递给插件，两边的类必须是同一个 |
| `androidx.savedstate` | 1.3.3 | 同上（`SavedStateRegistryOwner`） |
| `androidx.activity`（activity / activity-ktx） | 1.11.0 | 同上（`OnBackPressedDispatcherOwner`、`ComponentActivity`） |
| `kotlinx.serialization`（core） | 1.8.1 | savedstate 的公开签名直接用到 |
| Kotlin 标准库里的几组：`kotlin.jvm.functions.*`、`kotlin.coroutines.*`、`kotlin.reflect.K*`、`kotlin.properties.*`、顶层 `kotlin.*` | 2.2.21 | 宿主公开签名里直接递出/收回 `Function`、`Continuation`、`KClass`、`Lazy` 等类型 |
| `com.ahu.ahutong:plugin-api`（契约） | 1.0.0 | 入口类型必须是同一份，否则 `instance is AhuPlugin` 恒为 false |

这些版本由 `sdk-repo/` 里的 `plugin-platform` 钉死，和宿主一致；**它们就是契约**。

| 插件自带（`implementation`，随 R8 裁剪打包） | 模板默认 |
|---|---|
| Compose（ui / foundation / material3，按需加 icons-extended、navigation-compose…） | BOM 2025.10.01 |
| `kotlinx-coroutines-android` | 1.10.2 |
| Coil Compose（按需） | 2.7.0 |
| Kotlin 标准库的其余部分 | 2.2.21（buildSrc 自动拆分） |
| 任何别的库：OkHttp、Retrofit、Room、DataStore、kotlinx-serialization-json…… | 你自己定版本 |

原因一句话：**一个类在运行期只能有一份**。宿主会把它那份 `LifecycleOwner`、`Function2` 等对象递进插件，
插件如果自己还打包了一份同名类，ART 看到的是两个不同的类型，表现为点开即崩。反过来，宿主没有
按原名保留的库（Compose、协程……），插件不带就找不到。

| 错误做法 | 运行期症状 |
|---|---|
| 把宿主提供的库改成 `implementation`，或某个依赖把整个 `kotlin-stdlib` 带进来 | 点开插件即崩：`ClassCastException: ... cannot be cast to kotlin.jvm.functions.Function2` / `ArrayStoreException: ... ProvidedValue` / `IncompatibleClassChangeError` |
| Compose、协程等用 `compileOnly`（旧模板的做法） | 点开插件即崩：`NoClassDefFoundError` / `NoSuchMethodError`（宿主 R8 后不按原名提供） |
| 打包 `com.ahu.ahutong.core.plugin.*`（契约） | 插件能安装但装载失败：`<入口类> 未实现 AhuPlugin` |

模板的依赖块、排除块和 `buildSrc` 里的标准库拆分都是为了守住这两条。写完用 `ahupAbiCheck`（§2.6）
对着正式包 APK 核一遍，比记规则可靠。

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
| 测试设备 | 安大通 3.5.3 及以上（见 §9「宿主版本」） |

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

任务会：拆分标准库 → 编译 release → R8（裁剪你打包的库）→ 用你的密钥签名 → 打成 `.ahup`。

成功输出示例：

```
> Task :plugin:splitStdlib
stdlib split: 741 classes bundled, 245 host-owned (compileOnly)
> Task :plugin:ahupPackage
AHUP  <工程目录>/plugin/build/ahup/hello_plugin-1.0.0.ahup  (634949 bytes)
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

Git Bash 下要加 `MSYS_NO_PATHCONV=1`，否则 `/sdcard/...` 会被改写成 Windows 路径。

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

即使 logcat 不可用，插件管理区列表下方也会直接显示 `装载失败：<id>: <异常>`；
插件页内崩溃会在下次进入插件区时显示「上次崩溃」一行，点「复制结果」即可拿到完整堆栈。

### 2.6 ABI 核对（发布前必跑）

```bash
gradlew ahupAbiCheck -Pahup.hostApk=/path/to/ahutong-release.apk
```

`hostApk` 是正式发布的安大通 APK（或你准备支持的那个版本）。任务会把插件 dex 里每一条指向外部的
引用，按 ART 的解析规则（类层次 + 名字 + 描述符）在宿主里逐条找出来，并标出跨类加载器会出问题的
引用。`ABI check PASSED` 才能发布；失败时看 `plugin/build/ahup/abi-report.txt`：

| 标记 | 含义 | 处理 |
|---|---|---|
| `CLASS` / `MEMBER` / `TYPE` | 宿主里没有这个类 / 成员 / 签名类型 | 用了宿主没按原名保留的库（改成 `implementation`），或调了 §5.10 的 API |
| `IDENTITY` | 签名里出现插件也打包了的类 | 该类应由宿主提供，检查依赖块 |
| `BOUNDARY` | 插件打包了宿主拥有的类 | 同上 |
| `BASE` | 插件某个类的父类/接口两边都没有 | 依赖缺失 |
| `ABSTRACT` | 插件类实现了宿主的类型，却缺一个抽象方法 | R8 没拿到宿主库：恢复 `ahupHostLibraryRules` 与 `proguardFiles` 第三个文件 |
| `documented-unsupported ... (warning)` | 调了 §5.10 里按名字能解析、运行期会崩的 API | 换成替代写法 |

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
│  ├─ AhupKeyTask.kt            # 首次构建自动生成密钥
│  ├─ AhupSplitStdlibTask.kt    # 把标准库拆成「宿主拥有」和「随插件打包」两半
│  ├─ AhupHostLibraryRulesTask.kt # 生成 -libraryjars：让 R8 认识宿主提供的类
│  └─ AhupAbiCheckTask.kt       # ahupAbiCheck：对着宿主 APK 核对引用
└─ plugin/
   ├─ build.gradle.kts          # 依赖分两类 + 排除块 + R8 库规则 + ahupPackage / ahupAbiCheck 任务
   ├─ ahup.json                 # ★ 元数据的唯一来源
   ├─ proguard-rules.pro        # 入口类 keep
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

### 4.3 加依赖

普通库（OkHttp、Retrofit、Room、navigation-compose、Coil……）和普通 Android 工程一样写
`implementation`，版本自己定；Compose 系列的版本来自 `plugin-platform`，不用写。

`plugin/build.gradle.kts` 里的 `HOST_PROVIDED`、`HOST_GROUP_ONLY`、`hostLibs`、`configurations { exclude ... }`
这一块，`compileOnly(files(...host-owned...))` / `implementation(files(...bundled...))` 两行，以及
`proguardFiles(...)` 的第三个文件（`ahupHostLibraryRules` 生成的 `-libraryjars`）**不要动**——那是
「哪些类由宿主提供」的边界，并且让 R8 在裁剪时认识这些类：少了它，R8 会把实现宿主接口的方法
（`onStateChanged` 这类）当死代码删掉，插件装得上、一点开就 `AbstractMethodError`。只有宿主发布新版 SDK 时才会变。

### 4.4 构建、验签、装机

重复第 2 节的 2.1 → 2.2 → 2.4，发布前加 2.6。

升级版本时同时改 `ahup.json.version` 和 `versionName`，用同一把 key 重新打包即可覆盖安装。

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
- 离开插件页时宿主调用 `onDestroy()`：在这里释放相机、停止动画、取消自己的协程作用域。
- 插件自己建的 `ComposeView` 会有独立的 Recomposer，这是正常的。
- 插件传入的 `context` 是插件专属的：`filesDir` / `cacheDir` / `getSharedPreferences` 都按插件 id 隔离，
  `resources` 是插件自己的资源表，`classLoader` 是插件的。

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
val scope = rememberCoroutineScope()          // 或在插件类里自建一个，onDestroy 时 cancel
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
- 想用自己的 OkHttp / Retrofit 也可以，`implementation` 进来即可。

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

`host.close()` 直接退出插件页。Compose 侧的 `BackHandler`、`LocalLifecycleOwner`、`viewModel()`
照常可用（它们是插件自带的 Compose 胶水）。

### 5.8 回调必须用契约接口

```kotlin
// 正确
camera.requestPermission(object : PluginBooleanCallback {
    override fun onResult(granted: Boolean) { ... }
})

// 错误：契约回调是普通接口，不是 fun interface
camera.requestPermission { granted -> ... }
```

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

### 5.10 暂不可用的 AndroidX API

宿主的 lifecycle / activity 有一批公开方法会把**协程对象**（`CoroutineScope`、`Flow`、挂起 lambda）
在两边递来递去，而协程是插件自带的，两边各一份——这些方法按名字能解析，调用即崩。`ahupAbiCheck`
会把它们列为 warning。

| 不要用 | 用这个 |
|---|---|
| `lifecycleScope`、`viewModelScope` | `rememberCoroutineScope()`；或在插件类里自建 `CoroutineScope(SupervisorJob() + Dispatchers.Main)`，`onDestroy` 里 `cancel()` |
| `collectAsStateWithLifecycle`、`LifecycleResumeEffect`、`LifecycleStartEffect`、`currentStateAsState`、`flowWithLifecycle`、`repeatOnLifecycle`、`withStateAtLeast` | `collectAsState()` + `LaunchedEffect`；需要跟随生命周期就用 §5.7 的 `host.lifecycle` 观察者，或 `LocalLifecycleOwner` + `DisposableEffect` 监听事件 |
| `ActivityResultLauncher.launch(input, ActivityOptionsCompat)` | `launch(input)` |
| `ComponentActivity.addOnConfigurationChangedListener { }` 等 `androidx.core` 的 Consumer 回调 | `LocalConfiguration`、`DisposableEffect` |
| livedata 的 `Transformations` | 不建议用 livedata；用 `StateFlow` / Compose 状态 |

其余 lifecycle / savedstate / activity 的公开 API（约 97%）都可用。

---

## 6. 硬性规则

1. 宿主提供的库保持 `compileOnly`（§0 的表）；其余库一律正常 `implementation`，不要把 Compose / 协程写成 `compileOnly`。
2. 保留 `kotlin.stdlib.default.dependency=false`（buildSrc 会拆分标准库）。
3. 不要打包 `com.ahu.ahutong.core.plugin.**`（契约必须由宿主加载）。
4. 只依赖 `core.plugin` 契约，不要静态引用宿主 `ui.*` / `data.*`。
5. 入口类 `public`、`public` 无参构造、与 `entryClass` 完全一致。
6. `id` 只允许 `[a-z0-9_]+`，全局唯一（同 id 视为同一插件，覆盖安装）。
7. 升级时 `ahup.json.version` 与 `versionName` 一起改。
8. 原生库只打 `arm64-v8a`（模板默认）。
9. 保持 R8 开启；入口类 `-keep` 不要删；不要加一揽子 `-dontwarn androidx.**`——缺类是真实问题。
10. 不要在 `createContentView` 里做网络/IO。
11. 图标固定文件名 `icon.png`，与 `ahup.json.icon` 一致。
12. 协程随便用（已打包）；不要用 §5.10 里的宿主协程 API。
13. 发布前 `ahupAbiCheck` 必须 PASSED。

---

## 7. 排错

| 现象 | 原因 | 处理 |
|---|---|---|
| `SDK location not found` | 没配 SDK 路径 | 见 §1 |
| 解析不到 `com.ahu.ahutong:plugin-api` / `plugin-platform` | `sdk-repo/` 缺失或被改 | 恢复 `sdk-repo/`，确认 `settings.gradle.kts` 含该仓库 |
| `Failed to generate signing key with keytool` | 没有 JDK / `keytool` 不在 `JAVA_HOME` | 安装 JDK 17+ 并设置 `JAVA_HOME` |
| R8 报 `Missing class androidx.lifecycle...` | 宿主提供的库被从 `compileOnly` 里删了 | 恢复 `HOST_PROVIDED` 那一段 |
| 安装弹窗 `E_FORMAT：包内缺少 ...` | 不是 `ahupPackage` 产物 | 重新构建 |
| `E_FORMAT：该插件是旧格式（v1）` | 旧格式包 | 用本模板重新打包 |
| `E_API_LEVEL：...` | 插件 `apiLevel` 高于宿主 | 降低 `apiLevel` 或升级宿主 |
| `E_SIGNER_CHANGED` | key 变了 / id 被占用 | 先在 App 内卸载旧版 |
| 装上了但卡片不出现 | 开发者开关关闭 / 装载失败 | 看插件区 `装载失败：...` 或 logcat |
| 点击闪退 `ClassCastException ... Function2` / `ArrayStoreException ... ProvidedValue` / `IncompatibleClassChangeError` | 插件打包了宿主提供的类（某个依赖带进了整个 kotlin-stdlib，或边界库被改成 `implementation`） | 保留排除块；跑 `ahupAbiCheck` 看 `BOUNDARY` / `IDENTITY` |
| 点击闪退 `AbstractMethodError ... onStateChanged` 之类 | R8 删掉了实现宿主接口的方法：`-libraryjars` 规则丢了 | 恢复 `ahupHostLibraryRules` / `proguardFiles` 第三个文件；`ahupAbiCheck` 会以 `ABSTRACT` 标出 |
| 点击闪退 `NoClassDefFoundError` / `NoSuchMethodError` | 用了宿主没有按原名提供的库，或调了 §5.10 的 API | 自带的库改成 `implementation`；对照 §5.10 |
| 装载失败 `未实现 AhuPlugin` | 打包了契约 | 契约必须是 `compileOnly` |
| `ahupAbiCheck` FAILED | 调了宿主没有的成员 / 打包了宿主的类 | 看 `abi-report.txt`，按 §2.6 的表处理 |
| 内容被状态栏遮住 | 没处理 insets | `Modifier.systemBarsPadding()` |
| Git Bash 下 `adb push` 报路径错误 | MSYS 改写了 `/sdcard` | 用 `MSYS_NO_PATHCONV=1 adb push ...` 或 cmd/PowerShell |

插件页内崩溃：下次进入插件区会多一行「上次崩溃」，点「复制结果」就是完整堆栈。

---

## 8. 验收清单

1. `gradlew ahupPackage` 成功，打印 `AHUP ...` 与指纹。
2. `java tools/AhupCheck.java <包>` 输出 `RESULT = PASS`。
3. `gradlew ahupAbiCheck -Pahup.hostApk=<正式包 APK>` 输出 `ABI check PASSED`。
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
- **边界库版本即契约**：§0 表里由宿主提供的库，版本由 `plugin-platform` 钉死，与宿主一致；
  其余库（Compose、协程、Coil、OkHttp……）随插件打包，版本自定。需要宿主提供新的库或新 API，
  须先由宿主引入并发布新 SDK（`PLUGIN_API_LEVEL` 递增）。
- **宿主版本**：本模板产物需要安大通 **3.5.3 及以上**（从这一版起宿主支持插件自带运行库）；
  更早的宿主上会点击闪退。
- **包体**：示例插件约 0.6 MB；带 Coil / OkHttp 等库的插件几 MB 是正常的，R8 已裁剪。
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
| 依赖（普通库） | `plugin/build.gradle.kts` 的 `dependencies`，写 `implementation` |
| 宿主提供的库（边界） | `plugin/build.gradle.kts` 的 `HOST_PROVIDED` / 排除块——只有宿主升 SDK 时才动 |
| R8 规则 | `plugin/proguard-rules.pro` |
| 打包逻辑 | `buildSrc/src/main/kotlin/ahup/AhupPackTask.kt`（一般不动） |
| 标准库拆分 | `buildSrc/src/main/kotlin/ahup/AhupSplitStdlibTask.kt`（一般不动） |
| R8 库规则 | `buildSrc/src/main/kotlin/ahup/AhupHostLibraryRulesTask.kt`（一般不动） |
| ABI 核对 | `buildSrc/src/main/kotlin/ahup/AhupAbiCheckTask.kt`（一般不动） |
| 验签工具 | `tools/AhupCheck.java` |
| 宿主库版本 | `sdk-repo/com/ahu/ahutong/plugin-platform/` |
