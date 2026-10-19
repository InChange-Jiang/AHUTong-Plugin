# AHUTong 插件开发指引（可执行版）

> 版本：format 3 / plugin-api 1.0.0 / PLUGIN_API_LEVEL 1
> 适用：`C:\Users\InChange_Jiang\Documents\AHUTong-plugins\template`
> 本指引里的每条命令都在本机实际跑过，输出为真实输出。

---

## 0. 先理解产物长什么样

一个 `.ahup` 就是一个 ZIP，里面三件东西：

```
manifest.json   元数据 + 签名 + 签名证书（Base64 X.509）
plugin.apk      你的插件 APK（只含你自己的类、资源、assets、.so）
icon.png        小工具页入口图标
```

关键点：**这个 `plugin.apk` 里不打包 Compose、androidx、Kotlin 标准库**。
它们在宿主里已经有一份，运行时由宿主的 ClassLoader 提供。
插件模板的 release APK 目前只有 **7,990 字节**（dex 里只有 6 个类），这是正确状态。

为什么必须这样：插件和宿主同进程、但用不同 ClassLoader 加载。
如果插件自己再打一份 `androidx` / `kotlin-stdlib`，就会出现两份同名类：

| 两份什么 | 症状 |
|---|---|
| `kotlin.jvm.functions.Function2` | 一点插件就崩：`ClassCastException: ... cannot be cast to kotlin.jvm.functions.Function2` |
| `androidx.compose.ui.platform.ViewTreeLifecycleOwner` 的 R.id | 一点插件就崩：`IllegalStateException: ViewTreeLifecycleOwner not found from ComposeView` |
| `com.ahu.ahutong.core.plugin.AhuPlugin` | 插件装得上但装载失败：`... 未实现 AhuPlugin` |

所以模板里**所有依赖都是 `compileOnly`**，并且 `gradle.properties` 里关掉了 Kotlin 标准库的自动依赖。
改模板时不要把这行删掉，也不要把任何 `compileOnly` 改成 `implementation`。

---

## 1. 环境前置（本机已具备）

| 项 | 要求 | 本机现状 |
|---|---|---|
| JDK | 17+（构建与 `keytool`/`java` 用） | Microsoft JDK 21.0.8 |
| Android SDK | platform 36 + build-tools 36 | `C:/Users/InChange_Jiang/AppData/Local/Android/Sdk` |
| Gradle | 用模板自带 wrapper（9.2.0），无需本机安装 | 已带 |
| Android Studio | **不需要**。命令行即可完成全部流程 | — |
| 真机 / adb | 装包与看日志 | 设备 `9bf694eb` |
| 宿主仓库 | 只在「首次发布 SDK」时需要 | `C:\Users\InChange_Jiang\Documents\AHUTong-Android` |

自检命令：

```bat
java -version
adb devices
```

---

## 2. 一次性准备

### 2.1 把 SDK 发布到本机 Maven（`mavenLocal`）

模板依赖两个坐标：

- `com.ahu.ahutong:plugin-api:1.0.0`（契约）
- `com.ahu.ahutong:plugin-platform:1.0.0`（BOM：锁定 compose / kotlin / 协程 / coil 版本）

本机**已经发布过**，路径在：

```
C:\Users\InChange_Jiang\.m2\repository\com\ahu\ahutong\plugin-api\1.0.0\
C:\Users\InChange_Jiang\.m2\repository\com\ahu\ahutong\plugin-platform\1.0.0\
```

换机器、或宿主契约有更新时，重新发布：

```bat
cd /d C:\Users\InChange_Jiang\Documents\AHUTong-Android
gradlew.bat :core:plugin-api:publishToMavenLocal :core:plugin-platform:publishToMavenLocal
```

期望结尾：`BUILD SUCCESSFUL`。

> 契约版本号在 `core/plugin-api/build.gradle.kts`（当前 1.0.0），
> 必须与 `core/plugin-api/.../AhuPlugin.kt` 里的 `PLUGIN_API_LEVEL` 同步递增。

### 2.2 生成签名密钥（每个插件 id 一把）

`.ahup` 用 RSA 自签名绑定 `id + version + entryClass + apk + icon`。
宿主用「首次安装记住指纹（TOFU）」判断作者是否变化。

```bat
mkdir "%USERPROFILE%\.ahup\keys" 2>nul
keytool -genkeypair -v ^
  -keystore "%USERPROFILE%\.ahup\keys\hello_plugin.p12" ^
  -storetype PKCS12 -alias hello_plugin ^
  -keyalg RSA -keysize 2048 -validity 10000 ^
  -storepass ahup-dev -keypass ahup-dev ^
  -dname "CN=hello_plugin,O=AHUTong Plugin Dev,C=CN"
```

- 文件名、alias 建议都用插件 id。
- 默认口令 `ahup-dev`（打包任务默认值）。要换：
  `gradlew.bat ahupPackage -Pahup.keyPass=你的口令`
- 本机已有示例 key：`C:\Users\InChange_Jiang\.ahup\keys\hello_plugin.p12`
- **key 丢了就无法覆盖升级**（新 key = 新指纹 = 必须卸载旧版，或换 id）。
- 不要把 key 提交到仓库。

### 2.3 SDK 路径

`local.properties` 是 **git 忽略**的：`xcopy` 派生会带上，`git clone` 出来则没有，需要自己建。

`template\local.properties`：

```properties
sdk.dir=C:/Users/InChange_Jiang/AppData/Local/Android/Sdk
```

换机器改这一行，或设 `ANDROID_HOME`。缺这个文件时构建会报
`SDK location not found`。

---

## 3. 工程结构

```
template\
├─ settings.gradle.kts          # 仓库：google / mavenCentral / mavenLocal
├─ build.gradle.kts             # AGP 8.13.2 + Kotlin 2.2.21 + compose 插件
├─ gradle.properties            # kotlin.stdlib.default.dependency=false ← 不许删
├─ gradlew / gradlew.bat
├─ tools\AhupCheck.java         # 独立验签工具（与宿主算法一致）
└─ plugin\
   ├─ build.gradle.kts          # 全 compileOnly + ahupPackage 任务
   ├─ ahup.json                 # ★ 元数据的唯一来源（id/title/version/entryClass…）
   ├─ proguard-rules.pro        # 入口类 keep + 缺类 dontwarn
   ├─ icon.png                  # 小工具页图标（PNG）
   └─ src\main\
      ├─ AndroidManifest.xml    # 空 manifest（<manifest />）
      └─ java\com\example\helloplugin\HelloPlugin.kt
```

---

## 4. 开发循环：改 → 编 → 验 → 装

### 4.1 改哪些地方

新建一个插件时，按顺序改：

1. `plugin\src\main\java\...` 下建你的包和入口类（实现 `AhuPlugin`）。
2. `plugin\build.gradle.kts` 里的 `namespace` / `applicationId`。
3. `plugin\ahup.json`：
   - `id`：只允许 `[a-z0-9_]+`（运行期会用这个正则校验，不符合会构造失败）
   - `entryClass`：入口类全限定名，必须是 `public` 且有 `public` 无参构造
   - `title` / `summary` / `author` / `version` / `tint`（`0xFFRRGGBB`）
   - `capabilities`：`[]` / `["NETWORK"]` / `["PLUGIN_STORAGE"]` / `["CAMERA"]`，可组合
   - `apiLevel` 保持 `1`（只有用到新契约才递增）
4. 入口类里的 `meta`：`id/title/...` 与 `ahup.json` 保持一致。
   运行期宿主会用 `ahup.json` 覆盖 `meta`（含图标），代码里的值只是占位；
   但 `PluginMeta` 的 `init` 仍会校验 `id` 格式。

插件可以带自己的 `res/`（`plugin/src/main/res/`），`R.xxx` 指向插件自己的资源表；
**不要引用宿主的 `com.ahu.ahutong.R`**。`PluginIcon.Resource(...)` 只对编译期内置插件有意义，
运行期插件的小工具图标以包内 `icon.png` 为准。

### 4.2 构建 + 打包

```bat
cd /d C:\Users\InChange_Jiang\Documents\AHUTong-plugins\template
gradlew.bat ahupPackage
```

任务是 `assembleRelease` + 签名 + 打 ZIP。真实输出：

```
> Task :plugin:ahupPackage
AHUP  C:\Users\InChange_Jiang\Documents\AHUTong-plugins\template\plugin\build\ahup\hello_plugin-1.0.0.ahup  (59783 bytes)
signer fingerprint = 369149c9f1d98be26117258b9949581c9c4ba5328c6c45e250b1a32013c8c973

BUILD SUCCESSFUL in 5s
```

（字节数随内容微变，59～60 KB 量级属正常；APK 本身只有 7,990 B。）

产物：`plugin\build\ahup\<id>-<version>.ahup`
（`version` 取自 `ahup.json`。升级时记得同时改 `versionName`。）

### 4.3 独立验签（每次打包后都跑）

```bat
java tools\AhupCheck.java plugin\build\ahup\hello_plugin-1.0.0.ahup
```

期望：

```
id/version/entry = hello_plugin / 1.0.0 / com.example.helloplugin.HelloPlugin
fingerprint match = true
signature valid   = true
cert subject      = CN=hello_plugin,O=AHUTong Plugin Dev,C=CN
RESULT            = PASS
```

`RESULT = FAIL` 说明打包没走签名任务（直接装了 unsigned apk？），不要发给任何人。

### 4.4 结构自检（可选，确认真的没打包宿主库）

把包里的 APK 拆出来，用 `dexdump` 看**定义了哪些类**：

```bat
cd /d %TEMP%
mkdir ahupx 2>nul
cd ahupx
jar xf C:\Users\InChange_Jiang\Documents\AHUTong-plugins\template\plugin\build\ahup\hello_plugin-1.0.0.ahup
jar xf plugin.apk
C:\Users\InChange_Jiang\AppData\Local\Android\Sdk\build-tools\36.0.0\dexdump.exe -l plain classes.dex | findstr "Class descriptor"
```

示例插件期望只有 6 个类：

```
Class descriptor  : 'La/a;'
Class descriptor  : 'La/b;'      ← R8 改名后的 lambda/内部类
...
Class descriptor  : 'Lcom/example/helloplugin/HelloPlugin;'
```

**注意**：不要用 `grep "androidx/compose" classes.dex` 判断——DEX 的字符串池里
会有对宿主类的方法签名引用，字符串搜出来 `PRESENT` 属于误报。
只有 “Class descriptor” / `class_defs_size` 才算“定义了这个类”。

### 4.5 推到真机并安装

```bat
adb push plugin\build\ahup\hello_plugin-1.0.0.ahup /sdcard/Download/
```

（Git Bash 里 `adb push` 会被 MSYS 改写路径，加前缀：`MSYS_NO_PATHCONV=1 adb push ...`）

App 内路径：

1. 底部导航 → **小工具** 页 → 滑到底部 **插件** 卡片
2. 打开 **开发者选项：允许安装插件**（首次需读 10 秒须知）
3. 点 **安装插件包（.ahup）** → 选择 Download 里的包
4. 确认弹窗会显示：标题/版本、作者、API/SDK、声明能力、签名状态
5. 点 **安装** → 插件出现在上方列表，同时出现在小工具页的「插件」分组
6. 点卡片进入插件页；返回键由宿主接管

签名状态说明：

| 状态 | 含义 |
|---|---|
| 官方开发 | 团队证书（开发者拿不到，不用管） |
| 同一作者（已信任） | 与已装版本指纹相同 |
| 新作者 + 指纹 | 首次安装，TOFU 记住 |
| 签名无效 | 载荷被动过，**不要装** |
| 未签名 | 只能开发者模式装，风险自负 |

同 id 覆盖安装时指纹变了 → 安装按钮被锁，提示先卸载。

### 4.6 看日志

```bat
adb logcat -s PluginRegistry:V RuntimePluginLoader:V AhupInstaller:V PluginRoute:V PluginCameraService:V
```

- `PluginRegistry`：`插件注册表：内置 0 个，运行期 1 个`
- `RuntimePluginLoader`：装载失败会打完整异常
- `AhupInstaller`：`插件已安装：xxx v1.0.0（format 3，API 1）`
- `PluginRoute`：`创建插件视图失败：<id>`

即使 logcat 不可用，插件区列表下方也会直接显示 `装载失败：<id>: <异常>`。

---

## 5. 契约速查

### 5.1 `AhuPlugin`

```kotlin
interface AhuPlugin {
    val meta: PluginMeta
    val capabilities: Set<PluginCapability>
    fun createContentView(context: Context, host: PluginHostServices): View
    fun onDestroy()
}
```

- `createContentView` 在主线程调用，返回**填满父容器**的 View（宿主用 `AndroidView` 承载）。
- 宿主离开插件页时调 `onDestroy()`，这里释放相机、停止动画、取消自己的线程/协程。

最小实现（模板里的 `HelloPlugin`）：

```kotlin
class HelloPlugin : AhuPlugin {
    override val meta = PluginMeta(
        id = "hello_plugin",
        title = "Hello Plugin",
        summary = "Template sample plugin",
        icon = PluginIcon.Resource(0),   // 运行期被包内 icon.png 覆盖
        tint = 0xFF607D8B,
        version = "1.0.0",
        author = "example"
    )

    override val capabilities: Set<PluginCapability> = emptySet()

    override fun createContentView(context: Context, host: PluginHostServices): View =
        ComposeView(context).apply {
            setContent { HelloScreen(host) }
        }

    override fun onDestroy() {}
}
```

### 5.2 Compose + 主题 + insets

插件自己建 `ComposeView`，它会有自己的 Recomposer（正常现象）。宿主不消费插件子树的 insets，
所以**插件必须自己处理**，否则内容会顶到状态栏/被导航条压住：

```kotlin
@Composable
private fun Root(host: PluginHostServices) {
    val t = host.themeTokens()
    val scheme = if (t.isDark) darkColorScheme(
        primary = Color(t.primary), onPrimary = Color(t.onPrimary),
        background = Color(t.background), surface = Color(t.surface),
        onSurface = Color(t.onSurface), onSurfaceVariant = Color(t.onSurfaceVariant)
    ) else lightColorScheme(/* 同上 */)
    MaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .systemBarsPadding()) {
            // 你的 UI
        }
    }
}
```

`PluginThemeTokens` 字段：`isDark / primary / onPrimary / background / surface /
onSurface / onSurfaceVariant / cornerRadiusDp / bodyFontSizeSp`（颜色是 ARGB Long）。

### 5.3 能力（capabilities）

| 能力 | 提供的方法 | 未声明就调用的后果 |
|---|---|---|
| `NETWORK` | `host.http()` | 抛 `PluginCapabilityDeniedException` |
| `PLUGIN_STORAGE` | `host.storage()` / `host.filesDir()` | 同上 |
| `CAMERA` | `host.camera()` | 同上 |
| —（无需声明） | `host.pickImage()` / `host.close()` / `host.lifecycle` / `host.themeTokens()` | — |

代码里的 `capabilities` 是**唯一生效**的来源；`ahup.json` 里的列表只用于安装弹窗展示，
两边要写成一致（否则用户看到的能力和实际不符）。

### 5.4 HTTP（阻塞式，必须后台线程）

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

- 没有默认参数，六个参数都要显式写（契约刻意如此）。
- 这个客户端**不带**宿主的 Cookie / 登录态 / 拦截器，就是裸 OkHttp。
- `PluginHttpResponse`：`code / headers / body`。

### 5.5 存储

```kotlin
host.storage().putString("draft", json)
val draft = host.storage().getString("draft")
host.filesDir()   // File，插件私有目录
```

命名空间按插件 id 隔离，卸载时一起清空。只支持 String / Long / Boolean。

### 5.6 相机

```kotlin
val camera = host.camera()
if (!camera.hasPermission()) {
    camera.requestPermission(object : PluginBooleanCallback {
        override fun onResult(granted: Boolean) { /* granted 后继续 */ }
    })
}
val preview: View = camera.createPreviewView()
val session = camera.startSession(preview, null)   // null = 不要逐帧分析
session.capture(object : PluginBitmapCallback {
    override fun onSuccess(bitmap: Bitmap) { /* 主线程 */ }
    override fun onError(message: String) { /* 失败 */ }
})
session.setTorch(true)
// 离开页面必须关：onDestroy() 里 session.close()
```

- 权限弹窗由宿主 Activity 承接。
- `startSession` 的 analyzer 回调在**后台线程**，Bitmap 短边 ≤ 480，只保最新帧。
- 宿主 Activity 的相机被插件独占：重复 `startSession` 会先解绑旧会话。

### 5.7 生命周期与返回键

```kotlin
DisposableEffect(Unit) {
    val observer = object : PluginLifecycleObserver {
        override fun onResume() { /* ... */ }
        override fun onBackPressed(): Boolean { /* true = 已消费 */ ; return false }
    }
    host.lifecycle.addObserver(observer)
    onDispose { host.lifecycle.removeObserver(observer) }
}
```

`host.close()` 直接退出插件页。

### 5.8 回调不能用 lambda

宿主的 API 已经全部改成契约接口，就是为了避开这个问题。你自己写的接口如果要在
插件和宿主之间传，也必须是**契约里的接口或你自己定义的接口**，
不能把 Kotlin lambda 交给宿主——lambda 实现的是**插件侧**的 `Function2`，宿主不认。

```kotlin
// 正确
camera.requestPermission(object : PluginBooleanCallback {
    override fun onResult(granted: Boolean) { ... }
})
// 错误（编译能过，运行期 ClassCastException）
camera.requestPermission { granted -> ... }
```

### 5.9 图片选择

```kotlin
host.pickImage(object : PluginUriCallback {
    override fun onResult(uri: Uri?) { /* uri 可能为 null */ }
})
```

Photo Picker，不需要权限。读流用 `host.pluginContext.contentResolver.openInputStream(uri)`。

---

## 6. 硬约束清单（违反会崩或装不上）

1. **依赖一律 `compileOnly`**：compose / androidx / kotlin / coil / 协程。
   宿主里没有的库不能加（会被打包进来，且可能和宿主版本冲突）。
2. 保留 `kotlin.stdlib.default.dependency=false`。
3. **不要打包 `com.ahu.ahutong.core.plugin.**`**（契约必须由宿主加载）。
4. 不要把压缩包的 `plugin.apk` 换成带签名 APK 直接塞进去——
   `plugin.apk` 允许是 unsigned；`.ahup` 的签名才是信任边界。
5. 只能依赖 `core.plugin` 契约；**不要引用宿主的 `com.ahu.ahutong.ui.*` / `data.*`**，
   那些类不在契约里，宿主升级即崩。
6. 入口类：`public`、`public` 无参构造、类名与 `ahup.json` 的 `entryClass` 一致。
7. `id` 只允许 `[a-z0-9_]+`，且全局唯一（同 id = 同一插件，会覆盖安装）。
8. 升级版本：`ahup.json.version` 与 `build.gradle.kts.versionName` 一起改。
9. 原生库只打 `arm64-v8a`（模板默认）。宿主安装时会从 APK 的 `lib/` 里解出来。
10. R8 保持开启；入口类的 `-keep` 与 `-dontwarn` 不要删（模板已配好）。
11. 不要在 `createContentView` 里做网络/IO；在后台线程做，回主线程更新 UI。
12. 图标文件名保持 `icon.png`：打包任务固定把它写进 ZIP，`ahup.json` 的 `icon` 也要指同一个名字。
13. 协程用宿主的 `kotlinx-coroutines-android`（模板已 `compileOnly`），不要换成其他并发库。

---

## 7. 排错对照表

| 现象 | 原因 | 处理 |
|---|---|---|
| 构建报 `Could not find com.ahu.ahutong:plugin-api` | 没发布 SDK | 执行 §2.1 |
| 构建报 keystore 不存在 | 没生成 key | 执行 §2.2（文件名必须是 `<id>.p12`） |
| 安装弹窗 `E_FORMAT：包内缺少 ...` | 包不是 `ahupPackage` 产的 | 重新 `gradlew ahupPackage` |
| `E_FORMAT：该插件是旧格式（v1）` | 手工塞了旧包 | 用新模板重打 |
| `E_API_LEVEL：...` | `apiLevel` 高于宿主 | 宿主升级，或把 `apiLevel` 改回 1 |
| `E_SIGNER_CHANGED` | 换了 key 或 id 重复 | App 内卸载旧版再装 |
| 装上了但卡片不出现 | 开发者开关关了 / 装载失败 | 看插件区 `装载失败：...` 或 logcat `RuntimePluginLoader` |
| 点击闪退 `ClassCastException ... Function2` | 打包了 kotlin-stdlib | 检查 `gradle.properties` 与依赖是否 `compileOnly` |
| 点击闪退 `ViewTreeLifecycleOwner not found` | 打包了 androidx | 同上；用 §4.4 确认类定义 |
| 装载失败 `未实现 AhuPlugin` | 打包了契约 | 去掉对 `plugin-api` 的 `implementation`，只留 `compileOnly` |
| `NoClassDefFoundError: androidx/camera/...` | 用了宿主没有的库 | 只能用宿主已有的库（见下） |
| 插件被状态栏遮住 | 没处理 insets | `Modifier.systemBarsPadding()` |
| `adb push` 报 `remote secure_mkdirs() failed` | Git Bash 改写了路径 | `MSYS_NO_PATHCONV=1 adb push ...` 或用 cmd |

**宿主已提供的运行时库**（可 `compileOnly`）：
compose-bom 2025.10.01（ui / foundation / material3 / material-icons-extended）、
`io.coil-kt:coil-compose:2.7.0`、`kotlinx-coroutines-android:1.10.2`、
`kotlin-stdlib:2.2.21`、CameraX（经 `host.camera()`，不要直接依赖）。

---

## 8. 验收清单（给验证用的 agent）

跑完 §4 后逐条确认：

1. `gradlew.bat ahupPackage` → `BUILD SUCCESSFUL`，打印 `AHUP ... .ahup (xxxx bytes)`。
2. `java tools\AhupCheck.java <包>` → `RESULT = PASS`。
3. §4.4 `dexdump`：`class_defs_size` 是个位数（示例为 6），
   `Class descriptor` 里**没有** `androidx/`、`kotlin/`、`com/ahu/ahutong/core/plugin/`。
4. `adb push` 成功，App 内安装弹窗显示「新作者 + 指纹」，安装后无报错。
5. 小工具页「插件」分组出现卡片（图标、标题、作者正确）。
6. 点击进入：页面正常渲染，**不闪退**。
7. 按返回键：回到小工具页（不是退出 App）。
8. 旋转屏幕、切后台再回来：不崩。
9. 切系统深浅色：`host.themeTokens().isDark` 跟着变，页面配色跟随。
10. App 内卸载：卡片消失；重装同包可再次打开。
11. 改 `ahup.json.version` 后重打包 → 覆盖安装成功（同一 key，指纹不变）。
12. 换一把 key 重打包 → 安装按钮被锁并提示先卸载。

---

## 9. 已知边界（不是 bug）

- **同进程运行**：插件能触及宿主内存，所以只装可信插件；开发者总开关默认关闭。
- **宿主库版本即契约**：插件用的是宿主的 Compose/协程/Coil 版本。
  需要新库或新 API → 先在宿主加，再发新 SDK（`PLUGIN_API_LEVEL` 递增）。
- **不支持热重载**：每次改动都要 `ahupPackage` → 覆盖安装 → 重进插件页。
- **图标**：运行期以包内 `icon.png` 为准，代码里的 `PluginIcon` 会被覆盖。
- **入口 UI 边界是 View**：不要把 `@Composable` 函数作为契约参数跨出去。
- **无插件间通信**，也拿不到学号/教务会话/其他插件数据。

---

## 10. 从模板派生一个新插件的完整示例

```bat
xcopy /E /I C:\Users\InChange_Jiang\Documents\AHUTong-plugins\template C:\Users\InChange_Jiang\Documents\AHUTong-plugins\my_plugin
cd /d C:\Users\InChange_Jiang\Documents\AHUTong-plugins\my_plugin
```

> 若用 `git clone` 而不是 `xcopy`，先按 §2.3 补 `local.properties`。
> 上面这套「clone → 改 id/类名 → 生成 key → 打包 → 验签」已用 `flow_test` 实际跑通：
> `RESULT = PASS`，dex 里只有 6 个类，APK 7,998 B。

1. 改 `plugin\ahup.json`：`id = "my_plugin"`、`title`、`summary`、`author`、
   `entryClass = "com.example.myplugin.MyPlugin"`、`capabilities = ["NETWORK"]`。
2. 改 `plugin\build.gradle.kts`：`namespace` / `applicationId`。
3. 把 `HelloPlugin.kt` 重命名为 `MyPlugin.kt`，改包名/类名/`meta.id`。
4. 生成 key：

```bat
keytool -genkeypair -v -keystore "%USERPROFILE%\.ahup\keys\my_plugin.p12" ^
  -storetype PKCS12 -alias my_plugin -keyalg RSA -keysize 2048 -validity 10000 ^
  -storepass ahup-dev -keypass ahup-dev ^
  -dname "CN=my_plugin,O=AHUTong Plugin Dev,C=CN"
```

5. `gradlew.bat ahupPackage` → `java tools\AhupCheck.java plugin\build\ahup\my_plugin-1.0.0.ahup`
6. 装机验收。

---

## 附：关键文件速查

| 想改什么 | 改哪里 |
|---|---|
| 入口类/包名 | `plugin/src/main/java/...`、`plugin/build.gradle.kts` |
| 标题/简介/作者/id/版本/能力/图标名 | `plugin/ahup.json` |
| 图标 | `plugin/icon.png`（建议 192×192 或 512×512 PNG） |
| 依赖 | `plugin/build.gradle.kts`（只能 compileOnly） |
| R8 规则 | `plugin/proguard-rules.pro` |
| 打包逻辑 | `buildSrc/src/main/kotlin/ahup/AhupPackTask.kt`（一般不动） |
| 验签工具 | `tools/AhupCheck.java` |
