# WP ColorOS Module

在 ColorOS 17 上配合 Windows Phone 桌面使用的 Xposed 模块。将系统状态栏、三键导航、通知和操作中心与 WP 桌面衔接，并为应用打开、返回桌面和解锁提供转场。

## 已验证搭配

| 模块 | 桌面 | 设备 | 系统桌面 | SystemUI |
| --- | --- | --- | --- | --- |
| 0.14 | 1.0.4-zh.18 | 一加 Ace 6（PLQ110），ColorOS 17 | 17.3.12 | 17.99.02 |

配套桌面的仓库和源码分支见 [Windows Phone Launcher 中文版](https://github.com/littleANT800/windowsphonelauncher/tree/zh)。模块使用桌面的包名 `rocks.gorjan.gokiwp.zh` 获取主题及锁屏预览等数据。

## 真机演示

以下画面均来自一加 Ace 6（PLQ110），系统为 ColorOS 17.0.0.104。状态栏、三键导航、上推解锁和应用转场均使用模块 0.14 拍摄。

### WP 状态栏与三键导航

在系统「显示与亮度」里也能看到 WP 状态栏。双卡信号在左侧，Wi-Fi、电池和时间在右侧。

<img src="docs/preview/status-bar.png" width="620" alt="系统设置顶部的 WP 状态栏，左侧为双卡信号，右侧为 Wi-Fi、电池和时间">

屏幕底部从左到右是返回、Windows 和搜索。点中间的 Windows 键回到磁贴首页，点放大镜进入桌面的应用搜索。

<img src="docs/preview/three-key-navigation.png" width="620" alt="系统设置底部的三个 WP 导航键，依次为返回箭头、Windows 标志和搜索图标">

### 操作中心与上推解锁

| 从普通应用下拉操作中心 | 从无密码锁屏上推到桌面 |
| --- | --- |
| <img src="docs/preview/action-center.gif" width="240" alt="从系统设置顶部下拉，先露出快捷开关，继续下拉显示两条测试通知，再向上收起"> | <img src="docs/preview/swipe-to-unlock.gif" width="240" alt="猫咪锁屏壁纸随手指上移，停在半途时露出相册磁贴，继续上推后回到磁贴首页"> |
| 浅拉先看快捷开关，再向下拖动手柄就能看到通知。上推收起后仍停在原来的应用。 | 锁屏跟着手指向上移动，下面的磁贴保持原位。录屏中途停了一下，可以看清两层的交界。 |

正式版会阻止系统录下通知面板。操作中心这段取自同机适配测试，两条通知均为测试数据。

### 打开应用与返回桌面

| 点首页磁贴打开系统「设置」 | 在系统「显示与亮度」点 Windows 键 |
| --- | --- |
| <img src="docs/preview/open-app.gif" width="300" alt="点击桌面上的设置磁贴后，首页磁贴依次翻走，系统设置页面侧翻展开"> | <img src="docs/preview/return-home.gif" width="300" alt="点击 Windows 键后，系统设置页面先侧翻退场，接着首页磁贴逐块翻入"> |
| 磁贴先依次翻走，随后「设置」页面从侧面展开。 | 当前页面先侧翻退场，随后首页磁贴逐块翻入。 |

两段转场都截取屏幕上半部，并以半速循环播放，方便对照翻转方向和先后顺序。

## 构建与使用

使用 JDK 21 和 Android SDK Platform 36，在仓库根目录运行 `./gradlew :app:assembleDebug`。APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，包名为 `rocks.gorjan.gokiwp.turnstile`。

在支持 Xposed 的设备上安装 APK，在 LSPosed 中启用模块并勾选系统桌面（`com.android.launcher`）及系统界面（`com.android.systemui`）。重新启动所选进程或重启手机后生效。其他系统版本的适配状态请以实际测试为准。

导航图标的来源和许可见 [NOTICE](app/src/main/assets/NOTICE)。

## 支持维护者

如果你喜欢这个模块，可以用微信扫描下方赞赏码，支持后续的 ColorOS 适配。用手机浏览时，可以保存图片，再从微信「扫一扫」的相册中选择。

<img src="https://raw.githubusercontent.com/littleANT800/littleANT800/main/assets/wechat-reward.png" width="320" alt="littleANT800 的微信赞赏码">
