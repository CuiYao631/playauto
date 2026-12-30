<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/playauto_launcher.png" width="76" height="76" alt="">
</p>

<h1 align="center">PlayAuto</h1>

<p align="center">
  <strong>在安卓车机上使用无线 CarPlay</strong><br>
  用车机大屏看导航、听音乐、接打电话，用方向盘按键切歌或唤醒 Siri。
</p>

<p align="center">
  <a href="https://github.com/CuiYao631/playauto/releases">版本记录</a> ·
  <a href="#首次连接">首次连接</a> ·
  <a href="#常见问题">常见问题</a>
</p>

## 选择版本

车机需运行 **Android 4.4 或更高版本**，并搭配 **CPC200-CCPA** 或 **CPC200-CCPW** 盒子。

| 标准版 | S111 原车风格版 |
| :---: | :---: |
| ![标准版主页，深色背景与蓝白 CarPlay 图标](docs/screenshots/home.png) | ![S111 版主页，原车壁纸与银色 CarPlay 图标](docs/screenshots/s111-home.png) |
| 可换主题、主页图片和车标 | 原车壁纸与侧栏，固定长安车标 |
| [设置预览](docs/screenshots/settings.png) · [方控学习](docs/screenshots/steering.png) | [设置预览](docs/screenshots/s111-settings.png) · [方控学习](docs/screenshots/s111-steering.png) |
| **[下载标准版 APK](https://github.com/CuiYao631/playauto/releases/latest/download/AppleCarplay-Release.apk)** | **[下载 S111 版 APK](https://github.com/CuiYao631/playauto/releases/latest/download/AppleCarplay-S111.apk)** |

升级或切换版本时，从上表下载对应的 APK，在车机上直接覆盖安装即可。同一台车机只能保留一个版本。

## 首次连接

1. **安装应用。** 在车机上安装所选版本，打开桌面上的「Apple CarPlay」。
2. **连接盒子。** 将盒子插入车机的 USB 数据接口，按提示授权。要接打电话或使用 Siri，请允许应用访问麦克风。
3. **配对 iPhone。** 打开蓝牙和 Wi-Fi，在 iPhone 的蓝牙列表中选择盒子，按提示允许使用 CarPlay。

下次上车，盒子会尝试自动回连。已连接时，点一下应用主页的 **CarPlay 图标** 就能回到投屏画面。

配合新版 S111Launcher，连接 CarPlay 后可点桌面电话卡片打开「电话」，点音乐卡片打开「正在播放」。未连接时仍打开原车蓝牙电话和本地音乐。

投屏时，来电由 CarPlay 显示。授予悬浮窗权限后，在应用主页、设置、车机桌面或其他应用中也能接听或拒接来电。接听后，弹窗显示「通话中」和「挂断」按钮，通话结束后自动收起。

## 常用设置

| 功能 | 设置路径 |
| --- | --- |
| 方控 | 标准版选「个性化 → 方控学习」，S111 版直接点左侧「方控学习」 |
| 导航 | 导航设置 → 导航数据悬浮窗 |
| 夜间 | 显示 → 夜间模式。S111 版默认「大灯联动」，标准版默认「跟随手机」，覆盖安装保留已选模式 |
| 麦克风 | 更多设置 → 音频。麦克风降噪、回声消除默认开启，自动增益默认跟随系统 |
| 独立音量 | 更多设置 → 音频 → 独立音量。两版识别到 S111 原车系统后，媒体、导航、Siri 和通话分别跟随原车多媒体、导航、语音提示和电话音量，铃声可单独设置。其他系统仍可手动调整五路。同步效果取决于盒子固件 |
| 定位 | 导航设置 → 车机 GPS 定位共享 |
| 封面 | 导航设置 → 歌曲封面显示，配合 S111 科技桌面使用 |
| 盒子固件 | 标准版进入「关于盒子 → 固件更新」，S111 版进入「盒子配置 → 固件更新」。选择与盒子型号匹配的本地 `.img` 文件，确认后开始更新 |

两版默认向兼容的仪表发送转向、剩余距离和时间。导航数据悬浮窗可单独开关。若手机已开始导航但仪表没有提示，可从导航日志查看盒子是否上报了路线数据。

在 S111 原车系统上，导航、通话和 Siri 会优先使用对应的播放通道。车机不支持某个通道时，该路声音会改用媒体通道，实际使用情况可在诊断日志中查看。CarPlay 出现画面后，应用会将车机时间发给盒子。

在「环境检测」可查看车机支持哪些麦克风音效。通话或使用 Siri 时，可查看各项音效实际是否启用。

两版均适配长安 CS35 Plus 的方向盘按键。仪表导航和大灯联动依赖原车组件，可在「设置 → 环境检测」中查看组件状态。

## 常见问题

<details>
<summary><strong>配对了多台手机，怎么连接指定的 iPhone？</strong></summary>

在标准版的「设置 → 关于盒子」或 S111 版的「设置 → 盒子配置」中，点「指定回连手机」并选择已配对的 iPhone。这个选择只对本次连接生效。

</details>

<details>
<summary><strong>打开应用后一直没有连接，先检查什么？</strong></summary>

先进入「设置 → 环境检测」，检查车机能否识别盒子。如果盒子已就绪，确认 iPhone 的蓝牙和 Wi-Fi 都已打开，再点主页的 CarPlay 图标尝试回连。盒子正在升级时，请保持供电和 USB 连接。

</details>

<details>
<summary><strong>连接异常或仪表导航不准，怎么反馈？</strong></summary>

进入「设置 → 更多设置」。连接问题选「导出诊断日志」，转向或距离显示异常选「导出导航日志」。可以保存到文件，也可以选择上传。反馈时请注明盒子型号和问题发生的时间。日志可能包含路线或设备信息，分享前请先检查。

</details>

---

[开发与发布](docs/开发与发布.md) · [盒子通信协议](docs/box-protocol.md) · [方控协议](docs/CS35Plus方控协议.md) · [仪表导航](docs/仪表导航控制说明.md) · [副屏导航与歌词](docs/dashboard-nav-lyrics.md)
