# WP ColorOS Module

在 ColorOS 17 上配合 Windows Phone 桌面使用的 Xposed 模块。将系统状态栏、三键导航、通知和操作中心与 WP 桌面衔接，并为应用打开、返回桌面和解锁提供转场。

## 已验证搭配

| 模块 | 桌面 | 设备 | 系统桌面 | SystemUI |
| --- | --- | --- | --- | --- |
| 0.14 | 1.0.4-zh.18 | 一加 Ace 6（PLQ110），ColorOS 17 | 17.3.12 | 17.99.02 |

配套桌面的仓库和源码分支见 [Windows Phone Launcher 中文版](https://github.com/littleANT800/windowsphonelauncher/tree/zh)。模块使用桌面的包名 `rocks.gorjan.gokiwp.zh` 获取主题及锁屏预览等数据。

## 构建与使用

使用 JDK 21 和 Android SDK Platform 36，在仓库根目录运行 `./gradlew :app:assembleDebug`。APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，包名为 `rocks.gorjan.gokiwp.turnstile`。

在支持 Xposed 的设备上安装 APK，在 LSPosed 中启用模块并勾选系统桌面（`com.android.launcher`）及系统界面（`com.android.systemui`）。重新启动所选进程或重启手机后生效。其他系统版本的适配状态请以实际测试为准。

导航图标的来源和许可见 [NOTICE](app/src/main/assets/NOTICE)。

## 支持维护者

如果你喜欢这个模块，可以通过[微信赞赏 littleANT800](https://github.com/littleANT800/littleANT800/blob/main/sponsor.md)，支持后续的 ColorOS 适配。
