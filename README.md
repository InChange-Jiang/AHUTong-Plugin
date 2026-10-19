# AHUTong 插件开发

用 Kotlin + Compose 写插件，打包成 `.ahup`，装进安大通。

这个仓库是**完整可运行**的：克隆下来直接构建，不需要安大通主仓库、不需要 Android Studio、
不需要预先准备签名密钥。

---

## 快速开始

```bash
git clone https://github.com/InChange-Jiang/AHUTong-Plugin.git my-plugin
cd my-plugin
./gradlew ahupPackage          # Windows: gradlew.bat ahupPackage
```

产物：

```
plugin/build/ahup/hello_plugin-1.0.0.ahup
```

首次构建会自动生成签名密钥（`~/.ahup/keys/<插件id>.p12`，口令默认 `ahup-dev`）。

独立验签：

```bash
java tools/AhupCheck.java plugin/build/ahup/hello_plugin-1.0.0.ahup
# RESULT = PASS
```

推到手机并安装：

```bash
adb push plugin/build/ahup/hello_plugin-1.0.0.ahup /sdcard/Download/
```

安大通 → 小工具 → 插件 → 打开「开发者选项：允许安装插件」→「安装插件包（.ahup）」。

---

## 写自己的插件

示例插件（`HelloPlugin.kt`）已经演示了 Compose UI、主题跟随、点击交互。
把它改成你的插件，只需要改四处：

1. 包名 / 类名（`plugin/src/main/java/`）；
2. `plugin/build.gradle.kts` 的 `namespace` / `applicationId`；
3. `plugin/ahup.json`：`id`、`title`、`summary`、`author`、`entryClass`、`capabilities`；
4. 入口类里的 `meta`（与 `ahup.json` 一致）。

然后重新 `ahupPackage`、验签、安装。

完整的契约说明、能力（网络/存储/相机）、主题、insets、排错表和验收清单见
**[PLUGIN-DEV-GUIDE.md](PLUGIN-DEV-GUIDE.md)**。

---

## 环境要求

| 项 | 要求 |
|---|---|
| JDK | 17+ |
| Android SDK | platform 36、build-tools 36 |
| 网络 | 首次构建需访问 Google Maven / Maven Central |
| 测试设备 | 支持插件（format 3 / PLUGIN_API_LEVEL 1）的安大通版本 |

SDK 路径通过 `ANDROID_HOME` 或 `local.properties` 的 `sdk.dir` 指定。

---

## 必须知道的三件事

1. **依赖一律 `compileOnly`。** 插件运行时用的是宿主里的 Compose、androidx、Kotlin 与协程；
   自己打包一份会导致点开即崩（`Function2` / `ViewTreeLifecycleOwner` 两类崩溃）。
   模板已经配好，不要改成 `implementation`。
2. **插件与宿主同进程。** 只安装可信来源的插件；安大通的插件开发者开关默认关闭。
3. **插件不用自带签名 APK。** `plugin.apk` 是 `.ahup` 的载荷，信任由 `.ahup` 的 RSA 签名保证。

---

## 目录

```
sdk-repo/          随仓库分发的 plugin-api / plugin-platform（Maven 布局）
buildSrc/          ahupPackage（签名 + 打 ZIP）与密钥自动生成
plugin/            示例插件；你的代码写在这里
tools/             AhupCheck —— 独立复算签名与指纹
PLUGIN-DEV-GUIDE.md 完整开发文档
```

---

## 遇到问题

```bash
adb logcat -s PluginRegistry:V RuntimePluginLoader:V AhupInstaller:V PluginRoute:V
```

安装/装载失败的具体原因也会直接显示在小工具页的插件区下方
（`装载失败：<id>: <异常>`）。常见报错对照见完整文档的「排错」一节。

---

## License

[GPL-3.0](LICENSE)。`sdk-repo/` 中的 `plugin-api` 来自 AHUTong 主程序，遵循同一协议。
