# 开发文档

> 项目：xiaozhi-voice —— 我的世界（Java 版）距离语音聊天 mod
> mod id：`xiaozhi-voice`　命令：`/xiaozhivoice`
> 目标平台：Fabric / NeoForge / Forge × Minecraft 1.20.1 / 1.21.1（6 个构建目标）
> 许可证：MIT（复用的第三方代码保留原许可，见 [许可证与署名](#7-许可证与署名)）
> 仓库：https://github.com/xiaozhidgg/xiaozhi-voice（单项目仓库，旧的 `vcconfig` 已移除）
> 当前开发版本：`0.4.6`（本地验证）　协议版本：`2`（本次不变）

本文档面向参与开发的人，说明整体架构、模块划分、关键协议和实现约束。
任务拆分、开发过程与版本记录见 [任务清单](TASKS.md)。

---

## 1. 设计目标

| 目标 | 说明 |
|---|---|
| **服务端单点配置** | 所有影响语音行为的配置只在服务端一份，客户端进服时自动获取，无需玩家手动配置 |
| **热重载** | OP 在游戏内改配置后立即生效，无需重启服务器 |
| **游戏内 UI 改配置** | OP 通过 GUI 修改服务端配置，不碰配置文件 |
| **客户端自动同步** | 推送项变更后，服务端向已完成兼容握手的在线客户端发送完整快照，客户端自动应用 |
| **玩家零配置** | 玩家装上客户端 mod 即可用，进服自动连接语音服务 |
| **跨加载器互通** | Fabric / NeoForge / Forge 的玩家能在同一个服务器里互相通话 |

---

## 2. 架构总览

```
┌─────────────────────────────────────────────────────────────┐
│                        服务端 (Dedicated Server)             │
│                                                             │
│  ┌──────────────┐   ┌──────────────┐   ┌────────────────┐  │
│  │  ConfigStore │   │  VoiceServer │   │  ConfigEditor  │  │
│  │  配置存储     │◄──┤  UDP 语音服务 │   │  OP 配置菜单    │  │
│  │  + 热重载     │   │  认证/转发    │   │ (聊天栏可点击)  │  │
│  └──────┬───────┘   └──────┬───────┘   └───────┬────────┘  │
│         │                  │                   │           │
│         └──────────────────┴───────────────────┘           │
│                            │                               │
│                    ┌───────▼────────┐                      │
│                    │ VoiceServerMgr │                      │
│                    │  MC 通道 + 装配 │                      │
│                    └───────┬────────┘                      │
└────────────────────────────┼───────────────────────────────┘
                             │
              ┌──────────────┴──────────────┐
              │                             │
┌─────────────▼──────────┐   ┌──────────────▼─────────────┐
│      客户端 A (Fabric)  │   │    客户端 B (Forge)         │
│                         │   │                            │
│  ┌───────────────────┐  │   │  ┌───────────────────┐     │
│  │ MicRecorder 采集   │  │   │  │ MicRecorder 采集   │     │
│  │ VAD/AGC/门 → Opus  │  │   │  │ VAD/AGC/门 → Opus  │     │
│  └─────────┬─────────┘  │   │  └─────────┬─────────┘     │
│            │            │   │            │               │
│  ┌─────────▼─────────┐  │   │  ┌─────────▼─────────┐     │
│  │ 3D 音频播放        │  │   │  │ 3D 音频播放        │     │
│  │ (OpenAL + 衰减模型)│  │   │  │ (OpenAL + 衰减模型)│     │
│  ├───────────────────┤  │   │  ├───────────────────┤     │
│  │ 头像 HUD（可拖拽） │  │   │  │ 头像 HUD（可拖拽） │     │
│  └───────────────────┘  │   │  └───────────────────┘     │
└─────────────────────────┘   └────────────────────────────┘
```

**两条通道，各司其职：**

| 通道 | 用途 | 特点 |
|---|---|---|
| **Minecraft 通道**（TCP，MC 自带） | 握手、认证密钥下发、配置同步、群组管理、玩家状态（静音/禁用/耳语） | 可靠、有序，受 MC 协议保护 |
| **UDP 语音通道**（独立端口） | 音频数据包传输 | 低延迟、可丢包 |

不用 MC 通道传音频的原因：TCP 的重传机制会给实时音频带来不可接受的延迟。

---

## 3. 模块划分

### 3.0 仓库布局

当前 GitHub 仓库 `xiaozhidgg/xiaozhi-voice` 只保留本项目一个 Gradle 工程。
早期与 `vcconfig`（SVC addon）共仓库、按子目录区分 CI 的结构已清理；
workflow 位于仓库根目录的 `.github/workflows/build-xiaozhi-voice.yml`。

```
xiaozhi-voice/                    # 仓库根目录 = Gradle 工程根目录
├── settings.gradle
├── build.gradle
├── gradle.properties
├── .github/workflows/            # 6 平台矩阵构建 + 单测 + tag 发版
├── audio/  protocol/  common/  common-mc/
├── fabric/  neoforge/  forge/
└── docs/
```

### 3.0.1 本项目内部结构

```
xiaozhi-voice/
├── audio/              # 音频底层（复用 + 自研，无 MC 依赖）
│   ├── api/            # 接口定义
│   ├── opus/           # LWJGL Opus 编解码
│   ├── mic/            # 麦克风采集（MicRecorder / Microphone）
│   ├── filter/         # VAD / AGC / 噪声门 / 串联链
│   ├── spatial/        # OpenAL 3D 空间音频 + 衰减模型（自研）
│   └── util/           # 字节序、PCM 统计等工具
├── protocol/           # 协议定义（无 MC 依赖，跨加载器共用）
│   ├── packet/         # 包定义（MC / UDP 编解码）
│   └── data/           # ConfigKey / ConfigSnapshot / PlayerVoiceState / VoiceGroup
├── common/             # 平台无关逻辑（独立编译、可单测）
│   ├── config/         # 配置模型 + 热重载
│   ├── server/         # UDP 服务、认证、转发、群组、距离计算
│   └── client/         # 客户端状态机、HUD 数据与布局、位置持久化
├── common-mc/          # 依赖 MC 但三 loader 共用：命令、菜单渲染、服务端管理器
├── fabric/             # Fabric 适配（src/1_20_1、src/1_21_1 分目录，下同）
├── neoforge/           # NeoForge 适配
├── forge/              # Forge 适配
└── docs/
```

### 3.1 `audio/` —— 音频底层

**来源**：改编自 [MC-U-Team/Voice-Chat](https://github.com/MC-U-Team/Voice-Chat) 的 `audio-client` 模块（Apache-2.0）。

**无 Minecraft 依赖**，可独立测试。

| 类 | 职责 | 来源 |
|---|---|---|
| `OpusEncoder` / `OpusDecoder` | 编解码接口 | 复用（改名） |
| `LwjglOpusEncoder` / `LwjglOpusDecoder` | LWJGL Opus 封装 | 复用（改名） |
| `Microphone` / `MicRecorder` | 麦克风采集（`javax.sound`） | 复用（改名） |
| `SpatialAudioEngine` / `SpatialSource` / `Attenuation` | **OpenAL 3D 空间音频** | **自研** |
| `VoiceActivityDetector` / `AutoGainControl` / `NoiseGate` / `MicFilterChain` | 语音检测与音质处理 | 自研 |

**关键约束**：`audio-client` 原实现的 `speaker` 包用 `javax.sound` 只能平面播放，
且设备不可用时 `SpeakerBufferPusher` 会 while 空转吃满 CPU，**本项目没有复用**。
播放统一走自研 OpenAL 实现，见 [3.6 空间音频](#36-空间音频)。

**关键接口契约**（当前代码）：

```java
// 编码器：PCM → Opus（输入 960*2*2 字节 PCM，48kHz 立体声 20ms 帧）
OpusEncoder.encode(byte[] pcm)      // 返回 Opus 包
OpusEncoder.silence()               // 可生成静音包，停止采集时不补发尾包
OpusDecoder.decode(byte[] opus)     // 返回 PCM

// 采集：麦克风 → 滤波 → Opus → 回调发包
new MicRecorder(Microphone microphone, Consumer<byte[]> packetConsumer)
start() / stop() / isRecording() / isSpeechDetected()
configureEncoder(String codec, int mtuSize) // 由采集线程在编码前应用

// 空间音频：主线程调用
SpatialAudioEngine.play(UUID speaker, Vec3 position, byte[] pcm, float maxDistance)
SpatialAudioEngine.playGroup(UUID speaker, Vec3 position, byte[] pcm)
SpatialAudioEngine.updateListener(Vec3 pos, Vec3 forward, Vec3 up)
SpatialAudioEngine.setAttenuation(Attenuation model)
```

`audio` 编译时引用与目标游戏一致的 LWJGL（1.20.1 用 3.3.1，1.21.1 用 3.3.3）。
Minecraft 自带 LWJGL 核心与 OpenAL，但不包含 Opus；最终 Mod JAR 仅额外打包 Opus Java 绑定及各系统原生库，避免重复打入核心和 OpenAL。

### 3.2 `protocol/` —— 协议层

**无 Minecraft 依赖**，跨加载器共用同一份编解码实现，这是跨加载器互通的基础。

音频格式固定：**48kHz / 立体声 / 16-bit / 20ms 帧 / Opus 编码**。

20ms 帧意味着每包 PCM 为 `960 采样 × 2 声道 × 2 字节 = 3840 字节`，Opus 压缩后约 100~300 字节。

`Protocol.VERSION = 2`（0.2.0 起）。注意 `ConfigSnapshot` 的 `encode/decode`
按字段顺序读写，**新增字段只能加在 record 末尾**，否则老客户端会整体错位。
六端通过 `ClientManager.sendHello()` 发送协议版本、模组版本和能力位。`Protocol.modVersion()` 从 `protocol:processResources` 按 `mod_version` 生成的 `xiaozhi-voice-version.txt` 读取版本，未处理资源时回退到 `dev`。版本字符串仅用于诊断，不参与协议协商。

### 3.3 `protocol/config/` —— 配置系统

**这是本项目的核心需求之一**，设计要点：

1. **单一配置源**：服务端配置保存在 `config/xiaozhi-voice/server.toml`，个人偏好由客户端单独保存
2. **热重载**：改完立即生效，服务端运行时读取，不缓存
3. **配置快照**：客户端完成握手后收到完整快照
4. **推送同步**：推送项变更后，服务端向已完成兼容握手的在线客户端发送完整快照

配置分为三类，影响生效方式：

| 类别 | 生效方式 | 举例 |
|---|---|---|
| **实时** | 服务端每次发包时读取，改完下一帧生效 | 最大距离、耳语距离、广播范围、强制握手 |
| **需推送** | 服务端重发配置快照，客户端应用 | 编码模式、MTU、保活间隔、群组开关 |
| **需重启** | 先保存，服务端下次启动时应用 | 语音端口、绑定地址 |

### 3.4 `common/server/` —— 服务端

**UDP 语音服务**（`VoiceServer`）职责：

- 监听独立 UDP 端口（默认 24454，可配置）
- 握手与认证（防伪造、防重放）
- 接收麦克风包 → 按距离/群组转发给目标玩家
- 保活（keep-alive）与超时清理
- 音频包加密（AES-128-GCM，见 4.2）

**距离计算**（服务端做，不在客户端）：

```
1. 丢弃空帧和超过 mtu_size 的 Opus 载荷。
2. 说话者在组内或包标记为群组时，只走群组路由。禁组或已退组则丢弃，不转附近。
3. 群组只发给同组成员；群距为 0 时不限距离，否则只发给同维度且在群距内的成员。
4. 附近语音只发给同维度玩家。broadcast_range 为负时用 max_voice_distance，否则取两者较小值。
5. 转发上限为 0 时关闭附近语音和耳语；耳语还需取上述上限和 whisper_distance 的较小值。
```

**为什么距离计算在服务端**：客户端只负责按收到的距离信息做音量衰减，
这样服务端改距离配置能立即生效，客户端无需重连（对应配置分类的"实时"档）。

### 3.5 `common/client/` —— 客户端

**音频管线**：

```
麦克风 → MicRecorder → VAD/AGC/噪声门 → OpusEncoder → UDP 发送
                                                       ↓
扬声器 ← OpenAL 3D 播放 ← 衰减模型 ← OpusDecoder ← UDP 接收
```

**状态机**：`DISCONNECTED → CONNECTING → CONNECTED`（失败进 `FAILED`），
断线按 1s → 2s → … → 30s 退避重连；重连时清空一次性密钥，
通过 MC 通道重新申请。

**触发方式**（`activation_mode`，服务端下发）：
- `PUSH_TO_TALK`（默认）：按住说话键录音，松开停止。
- `VOICE_ACTIVITY`：录音常开，`MicRecorder` 内 VAD 判定，静音帧直接丢弃不发包。

耳语是独立键位。连接后先同步一次，按下或松开时立即上报，不再受 500 ms 节流影响。

**采集和播放**：在按键模式下松开说话键、闭麦、输入音量归零或断线时，采集器使旧会话失效，异步停止、清空并关闭线路。下次采集重置 Opus 历史。测试和通话使用独立的录音器与回调；切设备时停止测试。`SpeakerDecoders` 按 UUID 分配解码器，最多 128 路，按最近使用顺序淘汰，闲置 5 秒后释放。静音或断开时同步清理相应的播放状态。

**实时字幕**：转写握手最多等待 1700 ms，每位说话者最多缓存 97 帧压缩语音。成功后按 40 ms 节奏发送，积压消退后恢复常规队列；超时或静音时丢弃等待中的音频。

**跨平台边界**：收包线程只入 `LinkedBlockingQueue`，OpenAL 调用必须在客户端主线程；
队列满时丢弃最旧包（语音场景新数据更重要）。`ClientEnvironment` 抽象掉平台差异
（玩家查询、按键、发包、相机、配置目录）。

**HUD**（0.3.0）：`ClientManager.speakers()` 给出结构化数据
（`SpeakerEntry(uuid, name, speaking, isSelf)`），渲染交给各平台。
`lastHeard` 用 500ms 超时判定"正在说话"，自己的头像常驻（否则 HUD 会消失、找不到拖拽把手）。
`HudLayout`（尺寸/命中/钳制/名字截断）与 `HudPosition`（Properties 持久化）是纯逻辑，可单测。

### 3.6 空间音频

复用部分的 `speaker` 包只支持平面播放，3D 定位完全自研：

- 用 LWJGL OpenAL 绑定（`org.lwjgl:lwjgl-openal`，compileOnly）
- 每个说话者一个 `SpatialSource`，位置随音频包刷新，空闲超时回收
- 附近语音在播放前将左右声道取平均，使用单声道做 3D 定位；群组保留立体声，使用相对于听者的原点。切换时先解绑旧缓冲队列，网络音频格式不变。
- 监听者（Listener）位置 = 本地玩家的相机位置
- `AL_ROLLOFF_FACTOR = 0`，禁用 OpenAL 自带衰减；每帧按 `Attenuation` 计算目标增益并写 `AL_GAIN`
- 三种可选模型（服务端 `attenuation_model` 下发，客户端收到 `ConfigPacket` 立即切换）：
  `LINEAR` 均匀下降 / `INVERSE` 近处清晰远处快降 / `THRESHOLD` 范围内全音量、超出静音。
  另有内部 `NONE` 用于群组无视距离。
- 遮挡/定向声源尚未实现（规划中的 P7 项）。

---

## 4. 协议设计

### 4.1 MC 通道包（TCP）

| 包名 | 方向 | 用途 |
|---|---|---|
| `HelloPacket` | C→S | 客户端声明协议版本与兼容信息 |
| `WelcomePacket` | S→C | 服务端返回协议版本、语音地址、UDP 端口与可选能力 |
| `ConfigPacket` | S→C | 完整配置快照（进服时 + 变更时） |
| `SecretPacket` | S→C | UDP 认证密钥（一次性） |
| `PlayerStatePacket` | C→S / S→C | 玩家状态变更（静音/禁用/耳语/群组） |
| `GroupPacket` | 双向 | 群组创建/加入/离开/列表 |
| `ErrorPacket` | S→C | 错误提示（版本不兼容等） |

### 4.2 UDP 通道包

| 包名 | 方向 | 用途 |
|---|---|---|
| `AuthPacket` | C→S | 用密钥认证，声明玩家 UUID |
| `AuthAckPacket` | S→C | 认证结果 |
| `MicPacket` | C→S | 麦克风音频数据（Opus 编码） |
| `SoundPacket` | S→C | 转发给目标玩家的音频数据 + 距离信息 |
| `KeepAlivePacket` | 双向 | 客户端定时发送，服务端加密回包，空闲时也能检测连接状态 |

**加密**：UDP 包用 **AES-128-GCM** 加密，密钥由 `SecretPacket` 一次性下发。
加密包的 64 位序号参与 IV 派生；最高位由服务端发包使用，客户端发包保持为 0，将同一会话密钥的两个方向分开。
`Crypto` 里对 JDK「同一 Cipher 实例不允许用相同 IV 加密两次」的保护做了自动重建兜底。

包首字节：`0x00` = 明文（仅认证包），`0x01` = 加密（后接 seq + 密文）。

### 4.3 跨加载器互通

协议层（`protocol/` 模块）不含任何 Minecraft 类，
Fabric / NeoForge / Forge 三个平台用**同一份编解码实现**，天然互通。

各平台只负责：
- 注册自定义包（平台 API 不同）
- 事件订阅（玩家进服/退服/移动/按键）
- 平台特有的 API 封装（配置界面、命令注册）

---

## 5. 配置系统详细设计

### 5.1 服务端配置项

权威定义是 `protocol/src/main/java/com/xiaozhi/voice/protocol/data/ConfigKey.java`（19 项）：

| 键 | 类型 | 默认 | 生效 | 取值范围/说明 |
|---|---|---|---|---|
| `port` | int | 24454 | 重启 | UDP 语音端口，1024~65535 |
| `bind_address` | string | "" | 重启 | 绑定地址，空 = 跟随 server.properties |
| `voice_host` | string | "" | 推送 | 客户端连接的语音主机（不含端口）；空 = 游戏连接的 IP。服务端配置页可检测并填入 IP |
| `voice_public_port` | int | 0 | 推送 | 对外公布的 UDP 端口；0 = 当前实际监听端口。内网穿透时填隧道对外端口，不会改变 `port` 的本地监听 |
| `voice_auto_detect_on_failure` | bool | false | 推送 | OP 开启后，客户端可在连接失败时用检测到的游戏 IP 重试一次，沿用公布的 UDP 端口；不改手填主机 |
| `max_voice_distance` | double | 48 | 实时 | 最大语音距离（1~512 格） |
| `whisper_distance` | double | 24 | 实时 | 耳语距离（1~256 格） |
| `broadcast_range` | double | -1 | 实时 | 附近语音和耳语的转发上限（-1~512 格）；负数跟随最大距离，0 禁止转发这两类语音，不影响群组 |
| `codec` | enum | VOIP | 推送 | VOIP / AUDIO |
| `attenuation_model` | enum | LINEAR | 推送 | LINEAR / INVERSE / THRESHOLD（0.2.0 新增） |
| `activation_mode` | enum | PUSH_TO_TALK | 推送 | PUSH_TO_TALK / VOICE_ACTIVITY（0.2.0 新增） |
| `mtu_size` | int | 1275 | 推送 | 单帧 Opus 载荷 256~1275 字节，不含协议与加密头；旧配置超上限时回退到默认值 |
| `enable_groups` | bool | true | 推送 | 关闭时暂停群组语音，保留成员关系，仍可主动退出 |
| `max_group_size` | int | 16 | 实时 | 群组人数上限，2~128 |
| `allow_recording` | bool | false | 推送 | 仅保留 v2 字段；未实现通话录音，Hello 不声明此能力，不控制字幕 |
| `keep_alive` | int | 1000 | 推送 | 保活间隔（200~10000 ms）；缩短后客户端下个 tick 发心跳，已有会话享有过渡宽限 |
| `spectator_interaction` | bool | false | 实时 | 观战者能否通话 |
| `force_voice_chat` | bool | false | 实时 | 要求登录或开启强制模式后 300 个服务端 tick 内完成 v2 Hello（20 TPS 时约 15 秒）；本地单人房主豁免，不检查 UDP 或麦克风 |
| `allow_pings` | bool | true | 实时 | 是否允许语音标记位置 |

"生效"列对应 `ApplyMode`：
- **LIVE（实时）**：服务端每次发包现读，改完下一帧生效，不推送。
- **PUSH（推送）**：服务端广播 `ConfigPacket`，客户端立即应用；衰减模型切换不重连，
  编码模式变化会清空旧播放状态；编码器在采集线程应用新模式和 MTU，不截断已编码的包。
- **RESTART（重启）**：仅写盘，下次启动生效。

TOML 解析容错优先：非法行跳过而不是报错，避免手改配置写错一个字符就起不来服务端。

### 5.2 配置推送流程

```
OP 在 GUI 或命令中改配置
      ↓
AdminConfigService → ConfigStore.applySaved(...) → 先写 TOML，成功后更新内存
      ↓
按变更项的 ApplyMode 处理
      ↓
   ┌──┴────────────────────────┐
   │  实时项：什么都不做         │  服务端下次发包即读取新值
   │  需推送项：广播 ConfigPacket │  已完成兼容握手的客户端收到并应用
   │  需重启项：仅保存           │  下次启动后生效
   └──┬────────────────────────┘
      ↓
客户端应用新配置（无需退服）
```

### 5.3 OP 配置菜单

**原生配置页**：在 **G → 服务端配置** 打开。支持查看和编辑同一套配置项，保存单项或恢复该项默认值。
客户端通过 MC 通道的 `AdminConfigPacket` 读写；服务端每次校验权限（OP 等级 ≥ 2，或集成服务器的本地房主），失败时不返回配置表。
`WelcomePacket` 末尾的可选能力位用于隐藏旧服不支持的入口，旧版语音协议仍可互通。

**保留的命令入口**：`/xiaozhivoice` 打开聊天栏可点击菜单，而不是箱子 GUI。

| 箱子 GUI（原计划） | 聊天栏菜单（实际） |
|---|---|
| 6 个目标都要注册 MenuType | 零注册 |
| 1.20.5 起 `ItemStack` 改为 DataComponents，三平台写法全不同 | 只用 `Component` + `ClickEvent`，跨版本稳定 |
| 要写 `AbstractContainerScreen` 子类 | 不需要渲染代码 |

代码分层：`common/ConfigEditor` 构建菜单数据（可单测），
`common-mc/ConfigMenuRenderer` 负责渲染；帮助命令 `VoiceCommand` 同样放在 `common-mc`。
OP 权限用 Brigadier 内建 `requires(s -> s.hasPermission(2))` 校验。

**交互设计**：每个配置项一行，点 `[+]/[-]` 步进，点数值用 `set` 命令精确输入；
按生效方式分组着色（绿=实时、黄=需推送、红=需重启）。字符串项
（`voice_host`、`bind_address`）只能用命令：

```
/xiaozhivoice
/xiaozhivoice set <key> <value>
/xiaozhivoice reset <key> / resetall / push / status
```

### 5.4 按键绑定

说话 / 耳语用 **MC 原生 `KeyMapping`**，不再直查 GLFW 键码：
`key.xiaozhi_voice.push_to_talk`（默认 V）、`key.xiaozhi_voice.whisper`（默认左 Alt）、
`key.xiaozhi_voice.groups`（默认 G，打开语音群组）。
玩家在「选项 → 控制 → 小志语音」里改，MC 自己写进 `options.txt`。

按 **G → 客户端设置** 可切换激活模式、调整总音量和在线玩家音量。音量设定为 0–150%，默认 100%，单人音量按 UUID 保存，和总音量相乘。激活方式默认跟随服务端，也可只在本机覆盖。设置与 HUD 共同写入客户端实例下的 `config/xiaozhi-voice-client.properties`，服务端配置不变。

调试页可显示输入与播放电平、UDP 保活 RTT、发送尝试、接收队列与播放丢弃。启用后每 5 秒向客户端日志写一行 `[VoiceDebug]`，只记录状态和计数，不保存音频；本地试听不联网，服务端试听只向本人回送；字幕麦克风测试会向配置的转写服务发送测试语音。三者均不向其他玩家广播。

注册方式按平台：Fabric 用 `KeyBindingHelper.registerKeyBinding`，
Forge / NeoForge 用 `RegisterKeyMappingsEvent.register`。
`ClientEnvironment.isPushToTalkDown()` / `isWhisperDown()` 屏蔽了这些差异，
`common` 只看到布尔值。Fabric 需显式依赖 `fabric-key-binding-api-v1`。

### 5.5 语音群组界面

六个客户端适配层注册同一个 Minecraft 原生快捷键，并在客户端 tick 结束时打开
`VoiceGroupScreen`（`common-mc` 的客户端代码）。群组操作不注册聊天指令；界面通过 MC 通道
发送现有 `GroupPacket`，协议版本和包格式保持不变。`LIST` 返回公开群组；
`UPDATE` 只给接收者返回自己的群组，空群组表示已离开。群主权限由服务端校验，
踢人、解散、成员离开或退服都会同步相关玩家的成员表和语音转发状态。

### 5.6 头像 HUD（0.3.0）

**平台事件差异**：

| 平台 / 版本 | HUD 入口 |
|---|---|
| Fabric 1.20.1 / 1.21.1 | `HudRenderCallback.EVENT` |
| Forge / NeoForge 1.20.1 | `RenderGuiEvent.Post` |
| Forge 1.21.1 | `AddGuiOverlayLayersEvent` + `LayeredDraw` |
| NeoForge 1.21.1 | `RegisterGuiLayersEvent` |

1.20.5 起 Mojang 改成分层渲染，`RenderGuiEvent` 在 Forge 1.21 已被移除；
NeoForge 的事件名和 Forge 也不同，不能互相推断，必须分别编译验证。

**绘制要点**：
- 皮肤纹理：1.20.1 用 `AbstractClientPlayer.getSkinTextureLocation()`，
  1.21.1 用 `getSkin().texture()`（`PlayerSkin` record）
- 两次 `blit`：脸部 UV `(8,8)` + 帽子层 UV `(40,8)`，16×16
- 说话中画绿色描边 `0xFF55FF55`；自己未说话时画半透明白描边 `0x60FFFFFF`
- 名字取 `PlayerView.name()`（MC 玩家显示名），超过 12 字符截断；
  是否显示由客户端 Properties 的 `hud.showNames` 决定，暂无游戏内开关

**拖拽与持久化**：
`HudLayout` 负责命中测试、屏幕钳制、名字截断（纯函数，单测覆盖）；
`HudPosition` 记录按下时的鼠标偏移避免"跳一下"，松手或界面打开时保存。
文件位置 `config/xiaozhi-voice-client.properties`，键 `hud.x` / `hud.y` / `hud.showNames`，
只在 dirty 时写盘。`ClientEnvironment.configDir()` 由六个平台各自提供目录
（NeoForge 1.21.1 的 `FMLPaths` 在 `net.neoforged.fml.loading` 包下）。

**踩过的坑**：`level.getPlayerByUUID()` 返回 `Player`，
必须 `instanceof AbstractClientPlayer` 才能拿皮肤纹理，否则编译/运行都不对。

---

## 6. 构建

### 6.1 工具链

| 组合 | Gradle | 运行 JVM | 编译目标 |
|---|---|---|---|
| Fabric 1.21.1 / 1.20.1 | 9.8.0 | 25 | 21 / 17 |
| NeoForge 1.21.1 | 9.8.0 | 25 | 21 |
| NeoForge 1.20.1 | 8.10.2（ForgeGradle） | 17 | 17 |
| Forge 1.21.1 | 8.10.2 | 21 | 21 |
| Forge 1.20.1 | 8.10.2 | 17 | 17 |

**工具链冲突**：Fabric Loom 要求 Gradle ≥9.8 且守护进程跑 JVM 25，
ForgeGradle 不支持 Gradle 9。两者无法在同一次构建中共存，因此：
- CI 用矩阵给每个组合单独指定 Gradle / JVM / `-Ptoolchain`
- `settings.gradle` 用 `-Pskip` 只加载本次需要的 loader 模块
- 仓库不带 wrapper jar，CI 用 `gradle/actions/setup-gradle` 安装 Gradle

**NeoForge 1.20.1 特殊性**：包名仍是 `net.minecraftforge`（1.20.2 才改 `net.neoforged`），
用 `net.neoforged:forge:1.20.1-47.1.106` + ForgeGradle 6.0 构建；
入口类与 `META-INF/mods.toml` 按版本互斥打包。

### 6.2 构建命令

```bash
# 1.21.1
gradle :fabric:build   -Pmc=1.21.1 -Ploader=fabric   -Ptoolchain=21 -Pskip=forge,neoforge
gradle :neoforge:build -Pmc=1.21.1 -Ploader=neoforge -Ptoolchain=21 -Pskip=fabric,forge
gradle :forge:build    -Pmc=1.21.1 -Ploader=forge    -Ptoolchain=21 -Pskip=fabric,neoforge

# 1.20.1
gradle :fabric:build   -Pmc=1.20.1 -Ploader=fabric   -Ptoolchain=17 -Pskip=forge,neoforge
gradle :neoforge:build -Pmc=1.20.1 -Ploader=neoforge -Ptoolchain=17 -Pskip=fabric,forge
gradle :forge:build    -Pmc=1.20.1 -Ploader=forge    -Ptoolchain=17 -Pskip=fabric,neoforge

# 纯 Java 模块单测（353 个用例）
gradle :audio:test :protocol:test :common:test -Pskip=fabric,forge,neoforge
```

各 loader 的 `jar` 任务显式把 `protocol` / `audio` / `common` 的 class 打进产物
（`from(project(':protocol').sourceSets.main.output)` 等），
否则 CI 能编译但装上会 `NoClassDefFoundError`。
CI 解压 jar 校验 `McCodec` / `VoiceServer` / `DistanceFilter` / `ClientManager` /
`VoiceServerManager` 等关键类必须存在。产物命名：
`xiaozhi-voice-{loader}-{mcVersion}-{mod_version}.jar`。

本地验收时按完整文件名取包，避免误检同目录的旧版或其他 MC 版本。除 CI 列出的关键类和 Opus 原生库，还要检查 `SpeakerDecoders`、`VoiceHandshake`、根目录的 `xiaozhi-voice-version.txt` 及加载器元数据，确认版本一致。

### 6.3 settings.gradle 读参数的正确方式

settings 脚本里没有 `project` 对象，`Settings` 上也没有 `findProperty` 方法。
读 `-P` 参数必须用：

```groovy
def skip = providers.gradleProperty('skip').getOrElse('')
```

### 6.4 网络注意事项

`maven.neoforged.net` 在部分网络环境不可达（502），
`settings.gradle` 已配置 `maven.creeperhost.net` 镜像兜底。
本机 `git push` 若走系统代理返回 502，用
`env -u HTTP_PROXY -u HTTPS_PROXY git push` 绕过。

### 6.5 发布流程

1. 每次正式发新功能或修复时递增小版本，例如 `0.4.0 → 0.4.1`。先更新 `gradle.properties` 的 `mod_version`，让 Mod 元数据、JAR 文件名与 Git 标签保持一致。仅在网络协议实际不兼容时才改 `Protocol.VERSION`。
2. 把对应版本的更新说明写到 `docs/releases/v<版本号>.md`，分清新增、修复、安装和兼容性；正式版与仅客户端的测试包分开标注。只补说明不升版本。
3. 确认 CI 的 build/test 全绿，附上六端 JAR 和 SHA-256 校验清单；正式更新用新标签和 Release，不覆盖旧版正式附件，也不移动旧标签。
4. 标签的 CI 发布作业使用该版本的更新说明；发布后核对公开页面、提交标签及附件。

**关键坑**：只写 `push.branches` 时 tag push 不会触发 workflow，
必须在 `on.push` 里显式加 `tags: ['v*']`。

已有 Release：`v0.1.0`（首版）、`v0.1.1`（按键可配置）、
`v0.2.0`（衰减模型 / 语音激活 / HUD）、`v0.3.0`（头像 HUD）。

---

## 7. 许可证与署名

### 7.1 第三方代码

`audio/` 模块中的 Opus 编解码、麦克风采集、扬声器播放改编自
[MC-U-Team/Voice-Chat](https://github.com/MC-U-Team/Voice-Chat)（Apache-2.0）。

**必须保留**：
- 原项目的 Apache-2.0 许可证全文（`audio/LICENSE`）
- 原项目版权声明与作者署名
- 在 README 中注明哪些部分来自 MC-U-Team

Apache-2.0 允许闭源再分发，也允许你的代码使用不同许可证。

### 7.2 第三方依赖库

| 库 | 许可证 | 用途 |
|---|---|---|
| `org.lwjgl:lwjgl-opus` | BSD-3-Clause | Opus 编解码绑定与原生库（随最终 Mod JAR 打包） |
| `org.lwjgl:lwjgl-openal` | BSD-3-Clause | 3D 空间音频（compileOnly） |

未引入 RNNoise / opus4j 等额外 native 依赖：VAD / AGC / 噪声门是纯 Java 实现，
避免三平台 × 两版本的 native 打包与加载负担。

### 7.3 本项目许可证

**MIT**。

`audio/` 模块中改编自 MC-U-Team 的部分仍适用 Apache-2.0，
文件头保留原版权声明，`audio/LICENSE` 保留 Apache-2.0 全文。
其余自研代码适用 MIT，仓库根目录放 `LICENSE`（MIT）。

Apache-2.0 与 MIT 兼容：MIT 代码可以包含 Apache-2.0 代码，
只要保留两者的许可声明。

---

## 8. 参考资料

| 项目 | 许可证 | 参考价值 |
|---|---|---|
| [MC-U-Team/Voice-Chat](https://github.com/MC-U-Team/Voice-Chat) | Apache-2.0 | **音频底层复用来源**，模块划分清晰 |
| [Plasmo Voice](https://github.com/plasmoapp/plasmo-voice) | LGPL-3.0 | 功能最全的参考，**仅参考设计思路，不复用代码** |
| [Simple Voice Chat](https://github.com/henkelmax/simple-voice-chat) | All Rights Reserved | **仅参考公开文档描述的行为，不读源码、不复用代码** |

> ⚠️ Simple Voice Chat 是保留所有权利的非开源许可，
> 本项目**不阅读其源码、不复用其代码**，只依据公开文档了解功能形态。

---

## 9. 已知风险与约束

| 风险 | 影响 | 应对 |
|---|---|---|
| UDP 端口需额外放行 | 服务器防火墙/云安全组需开 UDP 端口 | README 说明，端口可配置 |
| NAT 穿透问题 | 内网穿透场景下客户端可能连不上 | 提供 `voice_host` 配置项 |
| IPv6 兼容性 | 部分环境 IPv6 下 UDP 不通 | 默认绑定 IPv4，可配置 |
| `javax.sound` 设备兼容性 | 少数声卡驱动异常 | 音频初始化失败只禁用语音，不影响游戏 |
| 跨版本协议兼容 | 客户端与服务端协议版本不匹配 | `HelloPacket` + `WelcomePacket` 校验 `Protocol.VERSION`，不兼容时提示 |
| 配置字段顺序变动 | 老客户端解析新快照会整体错位 | 新字段只能追加在 `ConfigSnapshot` record 末尾 |
| 未做真实联机试听 | 逻辑与端到端单测通过，但未在多玩家实战环境验证音质 | 0.4.6 仍需实机验证麦克风启停、多人方位和跨加载器连接 |
| HUD 名字开关无游戏内入口 | 目前只能改客户端 Properties 文件 | `config/xiaozhi-voice-client.properties` 的 `hud.showNames=false`，后续可加设置项 |
| HUD 只显示说过话的人 | 客户端不知道"附近但没说话"的玩家 | 自己常驻；要显示全部玩家需服务端下发列表，属于更大改动 |
