# PlayAuto

AutoPlay 车载盒子 Android 应用，提供 CarPlay 投屏、音频播放和触控操作。

- 最低系统：Android 4.4（API 19）
- 目标版本：Android 15（API 35）
- 包名：`cn.autoplay.replacement`

## 主要功能

- **USB 连接**：自动发现、权限申请和协议心跳。
- **视频解码**：MediaCodec 硬解（默认）/ OpenH264 软解，默认 30fps、自适应 DPI。
- **导航数据悬浮窗** 在「仪表投射 → 仪表导航调试」单独开启，可拖动，显示转向、路口距离、路名、剩余里程和时间。需要悬浮窗权限。
- **音频与控制**：PCM 播放、麦克风上行、媒体按键、方控学习（固定长安 CS35Plus 协议）。
- **后台连接**：前台服务维持连接和音频。
- **界面**：标准版支持主题与自定义主页图片，S111 版采用原车侧栏和控件。两版都支持大灯联动。
- **盒子固件升级**：从 `api.paplink.cn` 检查并下载固件，经 USB 下发到盒子，实时显示进度。
- **统一升级页面**：盒子固件与软件更新共用全屏进度页，状态、配色与退出规则一致。
- **调试日志窗口**：悬浮窗实时显示盒子上报的命令（视频/音频/副屏帧按秒汇总），
  设置 → 更多设置 → 调试。
- **高级功能**：连续点击版本号六次解锁，含 Root 语音禁用等。

## 使用

1. 安装应用，连接 USB 盒子（VID `0x1314`，PID `0x1520` / `0x1521`）。
2. 授予 USB 权限，按需授予麦克风权限。
3. 通过盒子连接手机，等待进入 CarPlay。
4. 在标准版的「关于盒子」或 S111 版的「盒子配置」中点击 **盒子版本** 检查并升级固件。升级时会显示全屏进度，成功后默认发送重启指令（`CMD 206`）。升级期间请勿断电。

错误日志：**设置 → 更多设置 → 错误日志**。

### 导航日志上传

在 **设置 → 更多设置 → 导出导航日志** 中选择 **保存到文件** 或 **上传日志**。
点 **上传日志** 即打包并上传已保存的 TXT。通用版和 S111 版都使用
`app/src/main/res/raw/navigation_upload_endpoint.txt` 中的凭证接口地址。
目前预置 `http://82.157.174.100:8088/navigation-log/token`，只有这一接口使用 HTTP。
应用校验返回的对象地址和凭证与 `ebike-qiniu` 华南空间匹配后，通过 HTTPS 上传文件。
**设置 → 更多设置 → 导出诊断日志** 同样支持上传。新服务端将诊断日志放到
`diagnostic-logs/`，旧服务端继续使用 `navigation-logs/`，文件正文仍是完整的诊断报告。

应用请求 `GET <凭证接口>?filename=playauto-nav-YYYYMMDD-HHMMSS.txt`。
上传诊断日志时附加 `kind=diagnostic`。
接口返回 JSON，包含短期上传凭证 `token`、唯一对象名 `key` 和存储区域的
七牛 HTTPS 入口 `uploadUrl`（`*.qiniup.com`）。例如：

```json
{
  "token": "<短期上传凭证>",
  "key": "navigation-logs/<服务端生成的唯一名称>.txt",
  "uploadUrl": "https://up-z2.qiniup.com"
}
```

服务器使用七牛密钥签发仅允许写入该对象的短期凭证。应用使用同一个
`key` 将 UTF-8 TXT 直传七牛，凭证接口只接收建议文件名。

仓库内的华南签发服务用 Python 3.9+ 运行：

```sh
python3 tools/qiniu-navigation-token.py
```

通过服务端环境注入 `QINIU_AK`、`QINIU_SK`、`QINIU_SCOPE`（空间名）、
`QINIU_ZONE=Huanan` 和 `PLAYAUTO_NAV_UPLOAD_BEARER`（例如用
`openssl rand -hex 32` 生成）。服务监听 `127.0.0.1:8765`，
支持用 `PLAYAUTO_NAV_UPLOAD_PORT` 修改端口。HTTPS 网关对外提供凭证接口，
在网关设置身份识别或限流，并在转发到服务的 `/navigation-log/token` 时加入
`Authorization: Bearer <PLAYAUTO_NAV_UPLOAD_BEARER>`。七牛账号密钥和网关转发令牌
均由服务端保管。

## 相关文档

- [长安 CS35 Plus 方控协议与 USB 发包示例](docs/CS35Plus方控协议.md)
- `docs/box-protocol.md`：盒子 USB 协议完整命令表与帧格式
- `postman/`：固件接口的 Postman 集合与测试说明

## 两个版本如何维护

在 `main` 上维护两个构建变体。新功能和修复先放入 `app/src/main`，两套界面分别接入。原车界面在 `app/src/s111` 维护，合并前的实现可查阅提交 `c1d889d`。

| 位置 | 维护内容 |
| --- | --- |
| `app/src/main` | `CarPlayActivity` 管理生命周期、投屏和手机回连，`SharedSettings` 处理方控学习、音频设置和仪表测试。连接服务、USB 协议、音频收发和更新逻辑也在此目录 |
| `app/src/standard` | 标准版主页、主题、个性化、设置页与资源 |
| `app/src/s111` | 原车主页、侧栏、开关、滑块、壁纸和桌面图标 |
| `app/src/testDebug` | 两版共用的 Android 4.4（API 19）回归测试 |

两版都固定使用长安 CS35Plus，保留已学习的长安按键。标准版从「设置 → 个性化 → 方控学习」进入，S111 版从左侧菜单进入。两版都可在盒子设置中选择「指定回连手机」，向当前已配对的手机发起一次回连。自动回连仍由盒子选择手机。

每个变体的 `EditionPreferences` 集中处理两项差异。标准版保留 OEM 车标和升级后重启选项。S111 版的 CarPlay OEM 按钮固定显示长安车标和“长安”文字，覆盖安装时保留标准版的车标偏好。S111 版在固件升级成功后自动重启盒子。

## 构建

需要 Java 17、Android SDK 35、Android Gradle Plugin 8.9.2。

```sh
./build-apk.sh
gradle :app:assembleStandardDebug :app:assembleS111Debug
gradle :app:testStandardDebugUnitTest :app:testS111DebugUnitTest
```

发布用 `./build-apk.sh`。脚本分别编译两版代码并运行协议自测，生成
`build/manual/AppleCarplay-Release.apk` 和 `build/s111/AppleCarplay-S111.apk`。
两份 APK 使用相同包名、版本和签名，互相覆盖安装。同一设备上只能保留一个版本。
Gradle 调试包位于 `app/build/outputs/apk/{standard,s111}/debug/`。
也可用 `./build-playauto-s111.sh /path/to/AppleCarplay-S111.apk` 构建并将 S111 版复制到指定路径。

`build-apk.sh` 会为每次构建生成：

- `versionName`：`YYYY.MM.DD.HHMM`（东八区时间）
- `versionCode`：`YYMMDDHH`（8 位，单调递增且不溢出 int）

## 发布更新

在线更新优先检查 GitHub Release，并按已安装的版本选择对应的附件。Release 接口不可用时读取仓库根目录的 `update.json`，其中 `url` 用于标准版，`urlS111` 用于 S111 版：

```json
{
  "version": "2026.11.13.1700",
  "versionCode": 2,
  "url": "https://github.com/<owner>/<repo>/releases/download/v2026.11.13.1700/AppleCarplay-Release.apk",
  "urlS111": "https://github.com/<owner>/<repo>/releases/download/v2026.11.13.1700/AppleCarplay-S111.apk",
  "notes": "更新说明"
}
```

旧 S111 版需要先手动覆盖安装带版本标识的新 S111 APK，之后可在线更新对应版本。

发布时必须让 `version` **大于** 已安装版本的 `versionName`。客户端判断规则：

- 两侧 `version` 都符合 `YYYY.MM.DD.HHMM` → 以版本号字符串为准（推荐，构建脚本自动生成）
- 任一格式不符 → 退回比较 `versionCode`

> 历史问题：`versionCode` 曾硬编码为 1，而 `update.json` 写 2，导致新构建的版本被提示「升级」到更旧的版本。现已改为以 `versionName` 为主、`versionCode` 仅兜底；`build-apk.sh` 也会动态生成 `versionCode`。

## 签名

所有构建**必须**使用同一份密钥，否则 Android 会拒绝覆盖安装（应用内更新提示
「签名不一致」/ `INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。

- 固定密钥：`keys/playauto.keystore`（别名 `androiddebugkey`，口令 `android`），
  已随仓库提交，CI 与本地共用
- 可用环境变量覆盖：`PLAYAUTO_KEYSTORE` / `PLAYAUTO_KEY_ALIAS` /
  `PLAYAUTO_KS_PASS` / `PLAYAUTO_KEY_PASS`
- 密钥丢失或更换后，已安装的应用必须先卸载才能重装；请自行备份该文件

> 历史问题：脚本原先在 `build/debug.keystore` 不存在时自动生成密钥，而 `build/`
> 与 `*.keystore` 都被 gitignore，导致 **CI 每次构建都生成新密钥**，每个 release
> 的证书都不同（曾实测到 3 个不同指纹），在线更新必然失败。
