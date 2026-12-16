# 长安 CS35 Plus 方控与 CarPlay 盒子指令

适用于 PlayAuto 的 CCPA、CCPW 连接会话。本文核对了 `main`（`10b6f74`）与 `S111-car` 的应用层代码。范围从车机 Android 广播到 USB Bulk OUT，不包含方向盘至车机的 CAN 帧。

**发给盒子的主命令固定为 `CMD 8`。** 每个动作子命令占 4 字节，按小端序编码。例如无通话时按下一曲，车机广播 `NEXT`，应用分发 `10002`，长安协议转换为 `10005`，盒子最终收到 `CMD 8 / 204`。应用内部的 `10001～10005` 不写入 USB 负载。

## 1. 按键速查

表中命令号均为十进制。`8 / 204` 表示主命令 8、负载整数 204。以下按长安协议的常用绑定列出，已学习的按键优先。

| 原车按键 | 触发方式 | 应用动作 → 长安动作 | 无通话 | 来电或通话中 |
|---|---|---|---|---|
| `PRE` 上一曲 | 首次 DOWN | `10001 → 10004` | 上一曲 `8 / 205` | 挂断或拒接 `8 / 301` |
| `NEXT` 下一曲 | 首次 DOWN | `10002 → 10005` | 下一曲 `8 / 204` | 接听 `8 / 300` |
| `VR` 语音短按 | 不满 800 ms，松手触发 | `200` | CarPlay 主页 `8 / 200` | 同左 |
| `VR` 语音长按 | 按住满 800 ms | `10003` | Siri，依次发 `8 / 5`、`8 / 6` | 同左 |
| `SRC` 音源键 | 首次 DOWN | 无内置绑定 | 由学习结果决定 | 由学习结果决定 |
| `MAIN` 面板触摸键 | DOWN | 无内置绑定 | 由学习结果决定 | 由学习结果决定 |

**分支决定默认行为。**

- `main` 在「设置 → 个性化 → 方控学习 → 方控协议」选择「长安 CS35Plus」。选中后 VR 有上述默认绑定，PRE 和 NEXT 需要分别学习「上一曲 / 挂断」与「下一曲 / 接听」。厂家广播只在 Activity 前台接收。
- `S111-car` 固定使用长安 CS35Plus 协议，内置 PRE、NEXT、VR 绑定。覆盖安装后，旧版的「通用」选择不再生效，已有的长安按键绑定继续生效。连接服务运行时可在后台接收厂家广播。
- 在 `main` 上执行 `build-apk.sh` 生成的两份 APK 共用方控代码。仅凭文件名 `AppleCarplay-S111.apk` 无法判断是否包含 `S111-car` 分支的后台接收和默认绑定。

## 2. 车机发给应用的广播

| 字段 | 类型 | 取值 |
|---|---|---|
| Intent Action | String | `com.coagent.intent.action.KEY_CHANGED` |
| Extra `Key_code` | String | `PRE`、`NEXT`、`VR`、`MAIN`、`SRC` |
| Extra `Key_state` | String | `DOWN`、`UP` |

字段名和取值区分大小写。上一曲是 `PRE`。接收器支持普通广播和有序广播，未调用 `abortBroadcast()`。其他车机应用仍可能响应同一按键。

- SRC 默认没有绑定动作。在 `S111-car` 的「设置 → 方控学习」中点击「播放 / 暂停」等目标功能，再按下并松开 SRC。学习成功后该功能下方显示「单击：厂家 SRC」。若绑定播放或暂停，手机接入后前后台均可发送 `8 / 203`。
- `S111-car` 切换菜单时自动取消正在进行的学习。「清除已学习按键」会恢复长安默认绑定，保留旧版通用协议的学习记录。
- PRE、NEXT、SRC 在运行时按下触发，松开只复位。学习时需按下再松开。重复 DOWN 不连发，丢失 UP 时，距上次 DOWN 超过 5 秒后允许重新识别。
- VR 用 DOWN 到 UP 的本地时间差区分长短按。长按触发后松手不补发主页。若计时任务尚未执行，UP 也会按持续时长判定。无需发送 `LONG_EVENT`。
- MAIN 允许只有 DOWN，相邻有效触发至少间隔 350 ms。
- 车机可能同时发厂家广播、Android 按键和媒体按键。应用对不同来源、相同归一化动作在 350 ms 内去重。Android 媒体键 `87`（下一曲）和 `88`（上一曲）在长安协议下也按上表分流。原车广播与 Android 键码是两种独立输入。

## 3. 应用如何判断电话状态

盒子上行 `CMD 7` 的音频负载有 12 字节头。当前实现仅在负载总长为 13 字节时，将偏移 12 处的一个无符号字节当作控制值。

| 上行音频控制值 | 本地 callState | PRE 下发 | NEXT 下发 |
|---|---|---|---|
| `14` 来电 | `2` | `301` | `300` |
| `4` 通话中 | `1` | `301` | `300` |
| `5` 通话结束 | `0` | `205` | `204` |

手机接入或断开时状态归零。当前实现将来电和通话中都按 `callState != 0` 处理，所以已接通后按 NEXT 仍发送 `300`。手机是否执行由实际会话决定。上行 `CMD 7` 的控制值 5 与下行 `CMD 8 / 5` 分属两种消息。

## 4. 在 PlayAuto 里发送

优先复用连接服务现有的 `sendSteeringCommand`。下面每行都是独立调用示例，实际按一次键只调用对应的一行。厂家接收器已处理的事件不要再发一次。

```java
// 在同包代码中，service 为已绑定的 ConnectionService，已启用长安协议。
service.sendSteeringCommand(10001, "vendor"); // PRE，上一曲或挂断
service.sendSteeringCommand(10002, "vendor"); // NEXT，下一曲或接听
service.sendSteeringCommand(200,   "vendor"); // VR 短按，返回投屏主页
service.sendSteeringCommand(10003, "vendor"); // VR 长按，自动拆为 5 和 6
```

调用链为 `ConnectionService.sendSteeringCommand` → `sendMediaCommand` → `SteeringProtocol.playbackAction` → `BoxProtocolSession.steeringCommands` → `sendCarPlayCommand`。会话须满足 `protocolReady && phonePlugged && !closed`。返回成功表示应用接受了动作，也可能是去重命中，不保证手机已执行。

**不要直接调用 `BoxProtocolSession.sendMediaCommand(300)` 或 `(301)`。** 这两个数是转换后的 USB 子命令，该入口不接受它们。直接把 `10001`、`10002` 传到这个底层入口又会绕过长安映射，使接听、挂断方向相反。

## 5. 自己实现 USB 发送

在已握手的同一条 USB 会话上使用 Bulk OUT。每个子命令构成一帧，所有数值都是 32 位小端整数。

| 偏移 | 字段 | 明文示例 |
|---|---|---|
| 0–3 | magic | `AA 55 AA 55` |
| 4–7 | 负载长度 4 | `04 00 00 00` |
| 8–11 | 主命令 8 | `08 00 00 00` |
| 12–15 | 主命令按位取反 ~8 | `F7 FF FF FF` |
| 16–19 | 子命令，如下一曲 204 | `CC 00 00 00` |

与项目的 `writeFrame` 保持一致，先写 16 字节帧头，再单独写 4 字节负载。发生短写时补齐当前段，串行发送，防止其他帧插入帧头和负载之间。

| 功能 | 子命令 | 加密前 4 字节 |
|---|---:|---|
| 上一曲 | 205 | `CD 00 00 00` |
| 下一曲 | 204 | `CC 00 00 00` |
| 接听 | 300 | `2C 01 00 00` |
| 挂断或拒接 | 301 | `2D 01 00 00` |
| 播放 | 201 | `C9 00 00 00` |
| 暂停 | 202 | `CA 00 00 00` |
| 播放或暂停切换 | 203 | `CB 00 00 00` |
| CarPlay 主页 | 200 | `C8 00 00 00` |
| 投屏返回 | 106 | `6A 00 00 00` |
| Siri 第 1 帧 | 5 | `05 00 00 00` |
| Siri 第 2 帧 | 6 | `06 00 00 00` |

Siri 在达到长按阈值时连续排入两帧，每帧各有一个完整的 CMD 8 帧头。应用没有在 5 和 6 之间再等待 800 ms。

**加密会话**中，收到 `CMD 240` 确认后，CMD 8 的帧头以 `BB 55 BB 55` 开始，负载使用当前会话参数加密。上表列的是加密前的值，不能直接拼到加密帧头后。复用项目的编码器即可。

```java
// 位于 BoxProtocolSession 的控制发送线程中，value 为表里的 USB 子命令。
byte[] payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(value).array();
byte[] frame = ProtocolFrame.encode(8, payload, cryptEnabled, nonce);
writeFrame(frame);
```

## 6. 验证与排查

在测试设备上连接 CarPlay，确认没有来电或通话，退出按键学习状态。使用长安协议并确认 NEXT 已绑定。多台设备连接时，在每个 `adb` 后加 `-s 设备序列号`。

先在一个终端观察日志。

```sh
adb logcat -v time -s AutoPlayKeys:I AutoPlayConnection:I '*:S'
```

在另一个终端模拟一次厂家「下一曲」广播。命令只发给 PlayAuto。

```sh
adb shell am broadcast -a com.coagent.intent.action.KEY_CHANGED -p cn.autoplay.replacement --es Key_code NEXT --es Key_state DOWN
adb shell am broadcast -a com.coagent.intent.action.KEY_CHANGED -p cn.autoplay.replacement --es Key_code NEXT --es Key_state UP
```

| 观察到的日志 | 如何判断 |
|---|---|
| 没有 `vendor_broadcast` | 检查协议选择、前后台接收条件、广播 Action 和包名 |
| 只有 `vendor_broadcast` | 检查两个字符串字段、绑定、学习状态及手机接入状态 |
| `Duplicate steering event suppressed` | 同一个动作由不同来源重复上报，已去重 |
| `command_queued ... callState=0 wireCommands=[204]` | 下一曲映射正确，接下来检查 USB 写入和手机响应 |
| `command_rejected` | 检查 USB 协议是否就绪、手机是否接入、会话是否已关闭 |
| `已写入 USB：CMD 8 / 300` 或 `301` | 接听或挂断已写入，需结合后续电话状态确认执行效果。普通切歌没有这条专用日志 |

## 7. 源码索引

- [VendorKeys.java](../app/src/main/java/cn/autoplay/replacement/VendorKeys.java) 和 [SteeringProtocol.java](../app/src/main/java/cn/autoplay/replacement/SteeringProtocol.java) 定义按键、长按判定和协议映射。
- [MainActivity.java](../app/src/main/java/cn/autoplay/replacement/MainActivity.java) 和 [ConnectionService.java](../app/src/main/java/cn/autoplay/replacement/ConnectionService.java) 负责接收、去重与分发。
- [BoxProtocolSession.java](../app/src/main/java/cn/autoplay/replacement/BoxProtocolSession.java) 处理电话状态、子命令和分段写入。[ProtocolFrame.java](../app/src/main/java/cn/autoplay/replacement/ProtocolFrame.java) 负责帧编码。
- [盒子 USB 协议](box-protocol.md) 提供基础协议背景。方控行为以上述版本的发送代码为准。
