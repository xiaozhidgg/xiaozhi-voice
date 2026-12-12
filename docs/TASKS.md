# 任务清单

> 项目：xiaozhi-voice —— 我的世界（Java 版）距离语音聊天 mod
> 配套文档：[开发文档](DEVELOPMENT.md)
> 更新日期：2026-12-12

---

## 已定事项

| 项 | 决定 |
|---|---|
| **mod id** | `xiaozhi-voice` |
| **命令** | `/xiaozhivoice` |
| **许可证** | MIT |
| **仓库** | `xiaozhidgg/xiaozhi-voice`，已清理为只保留本项目（旧 `vcconfig` 已删除） |
| **构建目标** | 6 个：1.21.1 × Fabric/NeoForge/Forge，1.20.1 × Fabric/NeoForge/Forge |
| **Bedrock 支持** | 后续再加（不在 P0~P8 范围） |
| **当前版本** | `0.4.6`（本地验证，未发布）；协议版本 `2` |

仓库目录结构（仓库根目录即 Gradle 工程根目录）：

```
xiaozhi-voice/
├── audio/  protocol/  common/  common-mc/
├── fabric/  neoforge/  forge/     # 各含 src/1_20_1、src/1_21_1
├── docs/
├── .github/workflows/build-xiaozhi-voice.yml
└── README.md
```

---

## 阶段总览

| 阶段 | 目标 | 估算代码量 | 产出 |
|---|---|---|---|
| **P0** | 工程骨架 + CI 跑通 | ~200 行 | 6 个平台能出空 jar |
| **P1** | 音频底层（复用 + 自研 3D） | ~800 行 | 音频模块可独立测试 |
| **P2** | 协议层 + 配置系统 | ~600 行 | 协议编解码、配置热重载 |
| **P3** | 服务端 UDP + 距离衰减 | ~700 行 | 服务端可收发音频 |
| **P4** | 客户端音频管线 + 3D 播放 | ~500 行 | 客户端可通话 |
| **P5** | OP 配置 GUI + 推送同步 | ~500 行 | **核心需求全部落地** |
| **P6** | 群组聊天 | ~400 行 | 群组功能 |
| **P7** | 降噪 + 3D 增强 + 录音 | ~450 行 | 音质提升 |
| **P8** | 跨加载器互通 + 代理支持 | ~600 行 | 完整互通 |
| **P9** | Bedrock / Geyser 支持 | ~600 行 | 基岩版接入 |
| **合计** | | **~5350 行** | |

**P5 结束即满足最初的全部三个需求**（热重载 / UI 改配置 / 服务端单点配置客户端自动同步），
且已可实际使用。P6 之后是功能增强。

---

## P0 · 工程骨架与 CI

**目标**：六个平台目标能编译出空 jar，CI 跑通。

**注意**：P0 时本项目与 `vcconfig/` 共仓库、位于子目录；
后来仓库清理为只保留本项目，workflow 移到根目录，
`build-xiaozhi-voice.yml` 直接以仓库根目录为工作目录。

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P0-1 | Gradle 多模块骨架（`audio` / `protocol` / `common` / 三平台） | `settings.gradle`、`build.gradle`、`gradle.properties` | — |
| P0-2 | 版本矩阵与工具链配置（6 个目标） | `build.gradle` 内 `matrix` 闭包 | P0-1 |
| P0-3 | `settings.gradle` 支持 `-Pskip` 只加载目标模块 | `settings.gradle` | P0-1 |
| P0-4 | 三平台 mod 元数据 | `fabric.mod.json`、`neoforge.mods.toml`、`mods.toml` | P0-1 |
| P0-5 | GitHub Actions 矩阵工作流（6 job） | `.github/workflows/build.yml` | P0-2 |
| P0-6 | 验证：6 个目标编译通过 | CI 绿色 | P0-5 |

**验收**：CI 六个 job 全绿，产出 6 个 jar。

**✅ P0 已完成（2026-12-08）**：6 个目标全部编译通过，产物验证无误。
远程 commit `35116b8b`。

**P0 阶段新发现（已写入本节）**：
- **GitHub 只识别仓库根目录的 `.github/workflows/`**，放在子目录不会被识别。
  P0 时两个工程共仓库，靠 `paths:` 过滤 + `working-directory` 区分；
  仓库清理后只剩一个工作流，无需再过滤。
- **NeoForge 1.20.1 的包名是 `net.minecraftforge`**，不是 `net.neoforged`
  （NeoForge 1.20.1 从 Forge 分叉，1.20.2 才改包名）。
  需要两个互斥的入口类，构建脚本按版本 `exclude` 另一个。
  同理，1.20.1 读 `META-INF/mods.toml`，1.20.2+ 读 `neoforge.mods.toml`，
  打包时按版本只保留对应的一个。
- NeoForge 1.20.1 的 Maven 坐标是 `net.neoforged:forge:1.20.1-47.1.106`
  （注意 group 是 `neoforged` 但 artifact 是 `forge`），用 ForgeGradle 6.0 构建，
  不是 ModDevGradle。

**已知坑（从 vcconfig 项目实测得出）**：
- `plugins {}` 块不支持变量插值 → 用 `buildscript` + `apply plugin`
- Fabric Loom 1.19.x 要求 Gradle ≥9.8
- Loom 1.19.x 要求 Gradle 守护进程跑 JVM 25（编译目标仍用 17/21 toolchain）
- **ForgeGradle 不支持 Gradle 9** → Forge 必须用 Gradle 8.10.2
- settings 脚本读 `-P` 参数只能用 `providers.gradleProperty().getOrElse('')`
- `gradle wrapper` 命令会配置所有子项目，一个模块挂全挂 → CI 直接用 `gradle` 命令
- `maven.neoforged.net` 部分网络不可达 → 配 `maven.creeperhost.net` 镜像
- **1.20.1 的 NeoForge**：NeoForge 1.20.1 本身存在，但 ModDevGradle 2.x 主要针对 1.20.2+，
  1.20.1 可能需要用 ForgeGradle 的 NeoForge 变体或降级 ModDevGradle 版本。
  P0-6 验证时若失败，降级为 5 个目标。

---

## P1 · 音频底层

**目标**：`audio/` 模块完整，可脱离 Minecraft 独立测试。

### P1-A 复用部分（改编自 MC-U-Team/Voice-Chat，Apache-2.0）

| # | 任务 | 交付物 | 说明 |
|---|---|---|---|
| P1-1 | 引入 `audio-client` 源码并保留许可 | `audio/LICENSE`、`audio/NOTICE` | 必须保留 Apache-2.0 全文与署名 |
| P1-2 | Opus 编解码 | `IOpusEncoder`、`IOpusDecoder`、`PcmOpusEncoder`、`PcmOpusDecoder` | LWJGL Opus 绑定 |
| P1-3 | 麦克风采集 | `MicroData`、`MicroRecorder` | `javax.sound` |
| P1-4 | 扬声器播放 | `SpeakerData`、`SpeakerPlayer`、`SpeakerBuffer` | `javax.sound`，平面播放 |
| P1-5 | 工具类 | `AudioUtil`、`EndianUtil`、`ThreadUtil` | — |

### P1-B 自研部分

| # | 任务 | 交付物 | 说明 |
|---|---|---|---|
| P1-6 | OpenAL 3D 空间音频 | `audio/spatial/` | **复用部分只支持平面播放，3D 必须自研** |
| P1-7 | 音量衰减模型 | `audio/spatial/Attenuation.java` | 线性 / 反比；0.2.0 又加了阈值模型 THRESHOLD |
| P1-8 | 音频源管理 | `audio/spatial/SourceManager.java` | 每个说话者一个 Source，位置实时更新 |
| P1-9 | 监听者同步 | `audio/spatial/Listener.java` | 跟随本地玩家相机 |
| P1-10 | 单元测试 | `audio/src/test/` | 编解码往返、设备枚举（无设备时跳过） |

**✅ P1 已完成（2026-12-08）**：41 个单测全过，6 平台编译通过。

**实际交付**（与原计划的差异）：
- 类名调整：`IOpusEncoder` → `OpusEncoder`、`MicroData` → `Microphone`、
  `PcmOpusEncoder` → `LwjglOpusEncoder`（去掉 `Pcm` 前缀，因为编码后不是 PCM）
- **`speaker` 包未复用**：原实现基于 `javax.sound` 只能平面播放，
  且 `SpeakerBufferPusher` 在设备不可用时会 while 空转吃满 CPU。改用 OpenAL 自研。
- `SourceManager` / `Listener` 合并进 `SpatialAudioEngine`，减少一层抽象

**修复的原实现 bug**（4 个）：
1. `SpeakerBufferPusher` 设备不可用时 while 无 sleep，CPU 100%
2. `MicroData.read` 无设备时返回未初始化数组，发出噪声
3. Opus 编解码未检查返回值，负值导致越界
4. `changeVolume` 乘法溢出回绕（响的变静、静的变响）

**验收**：
- 48kHz 立体声 20ms 帧（3840 字节 PCM）编解码往返一致
- 3D 定位：声源在左侧时左声道音量 > 右声道
- 距离衰减：声源距离超过阈值后音量为 0

---

## P2 · 协议层与配置系统

**目标**：协议编解码可用，配置热重载机制就绪。

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P2-1 | 协议常量与版本号 | `protocol/Protocol.java` | — |
| P2-2 | MC 通道包定义 | `protocol/packet/*.java` | P2-1 |
| P2-3 | UDP 通道包定义 | `protocol/packet/udp/*.java` | P2-1 |
| P2-4 | 配置快照数据结构 | `protocol/data/ConfigSnapshot.java` | P2-1 |
| P2-5 | 玩家状态 / 群组数据结构 | `protocol/data/*.java` | P2-1 |
| P2-6 | 配置模型与 TOML 读写 | `common/config/ConfigStore.java` | P0-1 |
| P2-7 | 配置变更事件 | `common/config/ConfigChangeEvent.java` | P2-6 |
| P2-8 | 配置分类（实时/需推送/需重连） | `ConfigEntryDef` + 分类表 | P2-6 |
| P2-9 | 热重载验证 | 测试：改配置后服务端读取到新值 | P2-7 |

**验收**：协议编解码往返一致；改配置文件后服务端运行时读取到新值（不重启）。

**✅ P2 已完成（2026-12-08）**：80 个单测全过。

**实际交付**：
- `PacketBuffer` — VarInt / String / UUID 编解码，与 MC 的 `FriendlyByteBuf` 语义一致
- `McCodec` / `UdpCodec` — 两个通道的包分发
- MC 包 7 个：Hello / Welcome / Config / Secret / PlayerState / Group / Error
- UDP 包 5 个：Auth / AuthAck / Mic / Sound / KeepAlive
- `ConfigKey` — 17 项配置的元数据（类型、范围、生效方式、中文名、说明；0.2.0 新增 `attenuation_model`、`activation_mode`）
- `ConfigStore` — 热重载核心；值存 `ConcurrentHashMap`，读取方每次都现读不缓存
- `Toml` — 极简 TOML 读写（只支持扁平 key = value，容错跳过非法行）

**与原计划的差异**：
- `ConfigStore` 放在 **protocol 模块**而非 common：common 的源码被各 loader
  纳入编译无法独立测试，而 ConfigStore 无 MC 依赖，放 protocol 才能单测
- `ConfigChangeEvent` 改为 `ConfigStore.ChangeListener` 函数式接口，少一个类
- 麦克风/扬声器音量**移出** ConfigSnapshot：那是客户端本地设置，服务端不该管

**关键设计决定**：
- 枚举用**字符串**而非序号序列化，服务端加取值时老客户端只是不认识、不会错位
- `broadcast_range` 允许负数（-1 = 跟随最大距离），校验范围设为 [-1, 512]
- TOML 解析**容错优先**：非法行跳过而非报错，避免手改配置写错一个字符服务端起不来

---

## P3 · 服务端 UDP 与距离衰减

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P3-1 | UDP 服务框架 | `common/server/VoiceServer.java` | P1-2 |
| P3-2 | 握手与认证（密钥 + 防重放） | `common/server/Auth.java` | P3-1, P2-3 |
| P3-3 | 麦克风包接收与转发 | `common/server/PacketRouter.java` | P3-2 |
| P3-4 | 距离计算与过滤 | `common/server/DistanceCalc.java` | P3-3, P2-6 |
| P3-5 | 耳语处理 | `common/server/PacketRouter.java` | P3-4 |
| P3-6 | 音频包加密（计划 AES-CBC，实测改为 AES-GCM） | `common/server/Crypto.java` | P3-1 |
| P3-7 | 保活与超时清理 | `common/server/KeepAlive.java` | P3-1 |
| P3-8 | 玩家状态管理（静音/禁用/耳语） | `common/server/PlayerStateManager.java` | P2-5 |
| P3-9 | MC 通道包分发 | `common/server/McChannelHandler.java` | P2-2 |

**验收**：两个测试客户端互相收发音频包；距离超过配置值时包被丢弃。

**✅ P3 已完成（2026-12-08）**：63 个单测全过（含 11 个真实 UDP 端到端）。

**实际交付**（与原计划的类名差异）：
| 计划 | 实际 |
|---|---|
| `Auth` | `Authenticator`（更准确：它管密钥签发与验证，不只是"认证动作"） |
| `PacketRouter` | 合并进 `VoiceServer`（转发逻辑与 socket 强耦合，拆开反而要多传状态） |
| `DistanceCalc` | `DistanceFilter`（它不只算距离，还做完整转发决策） |
| `KeepAlive` | 合并进 `VoiceServer.tick()` |
| `McChannelHandler` | 推迟到 P4/P5（MC 通道由各平台层实现，common 只提供编解码） |

**新增的关键抽象**：
- `PlayerView` — 服务端眼中的玩家（UUID/位置/观战/在线/维度）
- `PlayerSource` — 在线玩家来源
- 这两个接口让服务端逻辑**完全不依赖 Minecraft**，因此可以单测

**发现并修正的设计缺陷**：
- 原设计给每个会话一个随机 `sessionTag` 参与 IV 派生，但该值由服务端生成、
  客户端无从得知 → 客户端根本无法加密。已去掉：GCM 只要求「同一密钥下 IV 不重复」，
  而每会话密钥独立、序号单调递增，IV 天然唯一。
- `Crypto` 复用 `ThreadLocal<Cipher>` 时，JDK 会拒绝「同一实例用相同 IV 加密两次」
  （`Cannot reuse iv for GCM encryption`，防 IV 重用的保护）。
  已加自动重建兜底，同时也暴露了"调用方必须保证序号唯一"这个约束。

**模块结构调整**：
- `common` 从「源码被各 loader 纳入编译」改为**独立编译**，只依赖 protocol + audio。
  这样才能独立测试。需要 MC 的代码（GUI/事件/命令）后续放各 loader 模块。
- 根 build.gradle 改用 `java-library` 插件，让 common 能用 `api` 把依赖透传给下游。
- `audio` 的 LWJGL 从 `implementation` 改为 `compileOnly`：
  MC 自带 LWJGL（1.20.1 是 3.3.1，1.21.1 是 3.3.3），打进 jar 会类冲突。
  只用 Opus/OpenAL 的稳定 API，跨版本签名未变。

**UDP 包格式**：
```
明文（仅认证）：[0x00][UdpCodec 编码的包]
加密（其余）：  [0x01][seq:long][AES-GCM 密文]
```

---

## P4 · 客户端音频管线

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P4-1 | 客户端状态机 | `common/client/ClientManager.java` | P3-9 |
| P4-2 | 握手与自动重连 | `common/client/Connection.java` | P4-1, P3-2 |
| P4-3 | 麦克风管线（采集→编码→发送） | `common/client/MicPipeline.java` | P1-3, P1-2 |
| P4-4 | 播放管线（接收→解码→3D 播放） | `common/client/SoundPipeline.java` | P1-6, P1-2 |
| P4-5 | 按键说话 / 语音激活 | `common/client/Activation.java` | P4-3 |
| P4-6 | 音频源位置同步（跟随玩家坐标） | `common/client/SourceTracker.java` | P4-4, P1-8 |
| P4-7 | 客户端设置界面 | `common/client/gui/` | P4-3, P4-4 |
| P4-8 | 设备选择界面（麦克风/扬声器） | `common/client/gui/DeviceScreen.java` | P4-7 |

**验收**：两个客户端进同一服务器，近距离能互相听到声音，距离拉远后音量衰减直至听不到。

**✅ P4 已完成（2026-12-08，GUI 部分延到 P5）**：89 个 common 测试全过（含 10 个客户端 UDP 测试）。

**实际交付**（大幅合并，减少抽象层）：
| 计划 | 实际 |
|---|---|
| `ClientManager` + `Connection` + `MicPipeline` + `SoundPipeline` + `Activation` + `SourceTracker`（6 个类） | **合并为 `ClientManager` + `VoiceClient`**（2 个类） |
| `Import` 见下 | 这些职责本身耦合紧密（tick 里要同时做播放、按键、保活、重连）， 拆成 6 个类会导致每个都要传一堆状态，反而更难读 |

**实际结构**：
- `ClientEnvironment` — 平台抽象（本地玩家、相机、按键、发包、通知）
- `ClientManager` — 状态机 + 主线程 tick（播放/位置/按键/保活/重连）
- `VoiceClient` — UDP 连接、认证、加密收发、收包队列

**关键设计**：
- **跨线程边界**：OpenAL 只能在主线程调用，而收包在独立线程。
  用 `LinkedBlockingQueue` 做边界，网络线程入队、主线程 `drainIncoming` 出队播放。
  队列满时丢弃**最旧**的包——语音场景下新数据比旧数据重要。
- **密钥一次性**：用掉即清空 `secret`，重连要重新走 MC 通道申请。
- **重连退避**：1s → 2s → 4s → … → 上限 30s。
- **音频初始化失败不影响游戏**：`initialize()` 捕获所有 `Throwable`，
  失败时 `audioEngine = null`，`tick()` 里跳过音频部分，状态机仍正常工作。

**发现并修复的协议 bug**：
`WelcomePacket.protocolVersion()` 被显式重写为返回 `Protocol.VERSION`（客户端自己的常量），
盖掉了 record 字段（服务端的实际版本）→ **版本不兼容永远检测不出来**。
已删除该重写，并在 `McPacket` 接口加注释说明这个陷阱。

**后续补完**：
- 0.1.1：按键改成 MC 原生 `KeyMapping`，玩家可在控制设置里改键。
- 0.2.0：`updateTalking()` 支持 `VOICE_ACTIVITY` 免按键模式（录音常开 + VAD 过滤）。
- 0.3.0：头像 HUD 替代纯文本 HUD（见 F 节）。
- 客户端设置界面、设备选择界面仍未做（需要各平台 Screen 类）。

**验收**：两个客户端进同一服务器，近距离能互相听到声音，距离拉远后音量衰减直至听不到。

---

## P5 · OP 配置 GUI 与推送同步 ⭐

**核心需求所在。** 完成后即满足最初的全部三个要求。

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P5-1 | 服务端箱子 GUI 容器 | `common/gui/ConfigContainer.java` | P0-1 |
| P5-2 | 界面渲染（每项一行 9 格） | `common/gui/ScreenRenderer.java` | P5-1, P2-8 |
| P5-3 | 点击状态机 | `common/gui/ConfigScreen.java` | P5-2 |
| P5-4 | 命令注册（`/xiaozhivoice`、`/xiaozhivoice set`、`/xiaozhivoice push`） | 各平台 `*Command.java` | P5-3 |
| P5-5 | 配置推送（广播 `ConfigPacket`） | `common/config/ConfigPusher.java` | P2-7, P3-9 |
| P5-6 | 客户端应用新配置 | `common/client/ConfigApplier.java` | P5-5, P4-1 |
| P5-7 | 需重连项触发重连 | `common/client/Connection.java` | P5-6 |
| P5-8 | OP 权限校验 | `common/gui/` | P5-4 |
| P5-9 | 界面内显示生效方式提示 | `ScreenRenderer.java` | P2-8 |

**验收**：
- OP 用 `/xiaozhivoice` 打开界面，改 `max_voice_distance`，两个客户端立即按新距离衰减
- 改 `codec`，客户端收到推送并应用（无需退服）
- 改 `port`，客户端重连到新端口
- 非 OP 玩家无法打开界面
- 物品无法从界面拿走

---

### ✅ P5 完成情况（2026-12-08）

**核心链路已在 Fabric 1.21.1 上完整跑通，CI 7 个 job 全绿。**

#### GUI 方案变更（重要）

原计划用**箱子 GUI 容器**，实际改用**聊天栏可点击菜单**。理由：

| 箱子 GUI | 聊天栏菜单 |
|---|---|
| 要为 6 个目标各注册 MenuType | 零注册 |
| 1.20.5 后 `ItemStack` 从 NBT 改成 DataComponents，三平台写法全不同 | 只用 `Component` + `ClickEvent`，跨版本稳定 |
| 需要写 `AbstractContainerScreen` 子类，渲染 API 有版本差异 | 不需要渲染代码 |

功能上未打折扣：每个配置项一行，点 `[+]/[-]` 调整、点数值用命令精确设置、
按生效方式分组着色（绿=实时、黄=需推送、红=需重启）。另提供
`/xiaozhivoice set <键> <值>` 用于输入任意值。

#### 实际交付

| 计划 | 实际 | 说明 |
|---|---|---|
| `ConfigContainer` / `ScreenRenderer` / `ConfigScreen` | `ConfigEditor`（common）+ `ConfigMenuRenderer`（common-mc） | 数据构建与渲染分离，前者可完整单测 |
| `*Command.java`（各平台） | `VoiceCommand`（common-mc，一份） | Brigadier 是 Mojang 独立库，跨版本 API 一致 |
| `ConfigPusher` | `VoiceServerManager.pushConfigToAll()` | — |
| `ConfigApplier` / 重连 | `ClientManager.onConfig()` | P4 已实现 |
| OP 权限校验 | `Commands.literal(...).requires(s -> s.hasPermission(2))` | Brigadier 内建 |

#### 三个核心需求的落地位置

| 需求 | 实现 | 状态 |
|---|---|---|
| **热重载**（改了不用重启） | `ConfigStore` 值存 `ConcurrentHashMap`，读取方每次现读不缓存 | ✅ 已测 |
| **UI 改配置** | `/xiaozhivoice` 菜单（可点击）+ `set` 命令 | ✅ Fabric 1.21.1 |
| **服务端单点配置客户端自动同步** | `ApplyMode.PUSH` 的项改完立即 `pushConfigToAll()` | ✅ Fabric 1.21.1 |

#### 平台适配进度

| 目标 | 编译 | 语音功能 | 网络 API |
|---|---|---|---|
| **fabric 1.21.1** | ✅ | ✅ **完整可用** | `CustomPacketPayload` + `PayloadTypeRegistry` |
| **fabric 1.20.1** | ✅ | ✅ **完整可用** | `Identifier` + `PacketByteBuf` |
| **neoforge 1.21.1** | ✅ | ✅ **完整可用** | `RegisterPayloadHandlersEvent` |
| **neoforge 1.20.1** | ✅ | ✅ **完整可用** | `SimpleChannel`（包名全是 `net.minecraftforge`） |
| **forge 1.21.1** | ✅ | ✅ **完整可用** | `ChannelBuilder` + `CustomPayloadEvent.Context` |
| **forge 1.20.1** | ✅ | ✅ **完整可用** | `NetworkRegistry.ChannelBuilder` + `NetworkEvent.Context` |

**2026-12-08 更新：6/6 全部完整可用。**

#### 六个目标的 API 差异（查源码确认）

| 组合 | 通道构建 | handler 上下文 |
|---|---|---|
| Fabric 1.21.1 | `PayloadTypeRegistry.playC2S().register(TYPE, CODEC)` | `ServerPlayNetworking.Context` |
| Fabric 1.20.1 | `ServerPlayNetworking.registerGlobalReceiver(Identifier, ...)` | 裸 `PacketByteBuf` |
| NeoForge 1.21.1 | `event.registrar("1").playToServer(TYPE, CODEC, handler)` | `IPayloadContext` |
| NeoForge 1.20.1 | `NetworkRegistry.ChannelBuilder.named(...)`（同 Forge） | `NetworkEvent.Context` |
| Forge 1.21.1 | `ChannelBuilder.named(...).networkProtocolVersion(int)` | `CustomPayloadEvent.Context` |
| Forge 1.20.1 | `NetworkRegistry.ChannelBuilder.named(...)` | `NetworkEvent.Context` |

#### 三个易错点（都踩过）

1. **`ResourceLocation.fromNamespaceAndPath` 是 1.21 才有的**
   1.20.1 要用 `new ResourceLocation(ns, path)`。
   （Forge 1.20.1 刚好加了兼容方法，NeoForge 1.20.1 没有，所以只有后者报错。）

2. **`ClientTickEvent` 在 Forge/NeoForge 是 `TickEvent.ClientTickEvent`**
   内部类，不是独立顶层类；且用 `.phase == Phase.END` 判断 tick 阶段，
   `.Post` / `.Pre` 是 NeoForge 1.21 才有的独立类。

3. **`PacketDistributor.PLAYER.with()` 在 Forge 1.21.1 收 `ServerPlayer`**
   而不是 `Supplier<ServerPlayer>`，与 1.20.1 和 NeoForge 都不同。

**为什么每个目标都要单独写适配层**：Fabric 在 MC 1.20.5 重写了整个网络 API
（`PacketByteBuf` → `CustomPayload`），三平台又各有自己的通道注册方式。
这部分代码**无法共享**，每个目标一份网络适配层（约 150 行/目标）。

**但业务逻辑全部可复用**：UDP 语音、距离衰减、加密、配置热重载、
命令、菜单渲染都在 `common` / `common-mc` 里。补一个目标只需写它的
`*Networking` + `*Server` + `*Client` 三个薄适配类，不碰业务逻辑。
这套分层让 A 阶段（6/6 平台适配）只改 loader 目录，common 单测保持全绿。

#### 目录结构（按版本隔离）

```
fabric/src/main/          两版本共用的资源（fabric.mod.json）
fabric/src/1_21_1/java/   1.21.1 专用（VoicePayload/FabricNetworking/FabricServer/FabricClient）
fabric/src/1_20_1/java/   1.20.1 专用（目前仅最小入口）
```

`build.gradle` 里按 `mcVersion` 选目录：`srcDirs += ["src/${mcVersion.replace('.', '_')}/java"]`

---

## P6 · 群组聊天

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P6-1 | 群组数据模型与持久化 | `common/server/GroupManager.java` | P3-8 |
| P6-2 | 创建 / 加入 / 离开 | `GroupManager` + 包处理 | P6-1 |
| P6-3 | 密码保护群组 | `GroupManager` | P6-2 |
| P6-4 | 群组音频转发（无视距离） | `PacketRouter` | P6-2, P3-3 |
| P6-5 | 客户端群组界面 | `common-mc/src/main/java/com/xiaozhi/voice/mc/client/VoiceGroupScreen.java` | P6-2 |
| P6-6 | 群组图标 HUD | `common/client/hud/GroupHud.java` | P6-5 |
| P6-7 | 邀请 / 踢人 | `GroupManager` | P6-2 |

---

## P7 · 音质增强

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P7-1 | RNNoise 降噪集成 | `audio/denoise/Rnnoise.java` | P1-3 |
| P7-2 | 自动增益（AGC） | `audio/agc/` | P1-3 |
| P7-3 | 语音活动检测（VAD） | `audio/vad/` | P1-3 |
| P7-4 | 方块遮挡（声音变闷） | `audio/spatial/Occlusion.java` | P1-6 |
| P7-5 | 定向声源（未面向你时更安静） | `audio/spatial/Directional.java` | P1-6 |
| P7-6 | 立体声声源 | `audio/spatial/Stereo.java` | P1-6 |
| P7-7 | 录音（多轨） | `audio/record/` | P1-2 |

---

## P8 · 互通与代理

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P8-1 | 三平台协议一致性验证 | 测试：Fabric 客户端 ↔ Forge 服务端 | P4-2 |
| P8-2 | Velocity 插件 | `velocity/` | P3-1 |
| P8-3 | BungeeCord 插件 | `bungeecord/` | P3-1 |
| P8-4 | 协议版本协商与降级 | `protocol/Protocol.java` | P8-1 |
| P8-5 | 语音转发密钥（跨代理） | `common/server/ForwardingSecret.java` | P8-2 |

---

## P9 · Bedrock / Geyser 支持

基岩版玩家无法装 Java 版 mod，需额外做一个接入层。

| # | 任务 | 交付物 | 依赖 |
|---|---|---|---|
| P9-1 | Geyser 扩展 | `geyser/` | P3-1 |
| P9-2 | WebRTC / WebSocket 桥接 | `bridge/` | P9-1 |
| P9-3 | 基岩版网页语音界面 | `web/` | P9-2 |
| P9-4 | 位置同步（基岩版 → 服务端） | `bridge/` | P9-3 |

**限制**：基岩版走网页接入，无法使用原生 3D 空间定位，只能做平面播放 + 距离衰减。

---

## 决策记录

| # | 事项 | 决定 | 理由 |
|---|---|---|---|
| Q1 | mod 名称 | `xiaozhi-voice` / 命令 `/xiaozhivoice` | 与现有 `xiaozhitpa`、`xiaozhi-server-sleep` 命名一致 |
| Q2 | 项目许可证 | **MIT** | 最宽松；复用的 Apache-2.0 部分单独保留原许可 |
| Q3 | 仓库 | 原复用 `xiaozhidgg/xiaozhi-voice` 分目录，**现已清理为只保留本项目** | 旧 `vcconfig` addon 不再需要，单仓库单工程减少 CI/路径过滤复杂度 |
| Q4 | 1.20.1 NeoForge | **做**，共 6 个目标 | NeoForge 1.20.1 存在；已用 ForgeGradle 6.0 验证通过，6/6 全绿 |
| Q5 | Bedrock 支持 | 后续再加（P9） | 不阻塞 Java 版开发 |

---

## 变更记录

| 日期 | 变更 |
|---|---|
| 2026-12-08 | 初版，基于 vcconfig（SVC addon）的实测经验编写 |
| 2026-12-08 | 五项待确认事项全部确定：名称/许可证/仓库/6 目标/Bedrock 延后；新增 P9 阶段 |
| 2026-12-08 | **P0 完成**：6 个目标编译通过。记录 GitHub 工作流必须放根目录、NeoForge 1.20.1 包名差异 |
| 2026-12-08 | **P1 完成**：音频底层 41 个单测全过。不复用 speaker 包（CPU 空转），改 OpenAL 自研 3D |
| 2026-12-08 | **P2 完成**：协议层 + 配置系统 80 个单测全过。ConfigStore 因可测性放 protocol 模块 |
| 2026-12-08 | **P3 完成**：服务端 UDP + 距离衰减 63 个单测全过（含 11 个真实 UDP 端到端）。共 184 个测试 |
| 2026-12-08 | **P4 完成**：客户端管线 89 个单测全过（含 10 个客户端 UDP）。共 210 个测试。修 WelcomePacket 版本校验 bug |
| 2026-12-08 | **P5 完成**：OP 配置菜单 + 推送同步。核心需求三件全部落地（Fabric 1.21.1）。GUI 改为聊天栏菜单以避开 6 目标注册难题。共 235 个测试 |
| 2026-12-08 | **C+B 完成**：音质增强（VAD/AGC/噪声门）+ 群组聊天。313 个测试 |
| 2026-12-08 | **A 完成**：平台适配 6/6 全部可用。查 Forge 源码确认了 ChannelBuilder 的用法差异 |
| 2026-12-08 | **v0.1.1 发布**：按键可配置（MC 原生 KeyMapping），修 mod 描述乱码、jar 缺类、CI tag 不触发 |
| 2026-12-08 | **v0.2.0 发布**：衰减模型可选、语音激活模式、文本 HUD；协议版本升到 2 |
| 2026-12-08 | **v0.3.0 发布**：HUD 改为玩家头像（真实皮肤 + 名字 + 说话高亮 + 可拖拽持久化） |
| 2026-12-08 | 文档更新：仓库清理为单项目；DEVELOPMENT/TASKS 同步到 0.3.0 现状（353 个测试） |

---

## C · 音质增强（2026-12-08 完成）

| 组件 | 作用 | 关键设计 |
|---|---|---|
| `PcmStats` | RMS / 峰值 / 过零率 | 16-bit LE 采样读写，缩放带钳制 |
| `VoiceActivityDetector` | 判断是否说话 | 自适应噪声底 + 过零率校验 + 双阈值挂起 |
| `AutoGainControl` | 音量归一 | 降快升慢 + 软限幅（tanh）防削波 |
| `NoiseGate` | 静音时压底噪 | 淡入淡出，避免咔哒声 |
| `MicFilterChain` | 串联 | VAD → AGC → 门（顺序不可换） |

**为什么不用 RNNoise**：需要额外 native 库，三平台 × 两版本的打包和加载
都是负担。这套纯 Java 方案已能解决环境噪声与音量不均两个主要问题。

**带宽收益**：非语音帧不发包，语音从恒定 ~400kbps 降到只有说话时才占。

**参数教训**：噪声门 `releaseRate` 最初设 0.15，注释写"约 20 帧淡出"，
实际 `0.85^20 ≈ 0.04` 远未到静音，需要 43 帧。已改为 0.25（约 24 帧 / 480ms）。

---

## B · 群组聊天（2026-12-08 完成）

`GroupManager`：
- 创建 / 加入 / 离开 / 踢人 / 转让 / 解散
- 密码存 SHA-256（不存明文），群组对象里根本没有密码字段
- 6 位 ID，去掉易混字符 I/O/0/1，便于口头分享
- 所有者离开自动转移给第一个剩余成员；最后一人离开则解散
- 群组是临时的，服务端重启即清空

**群组入口**（普通玩家可用，不需要 OP）：默认按 G 打开语音群组界面；支持创建、公开列表、按 ID 加入、密码输入、查看成员、复制 ID、离开、踢人和解散。

**设计要点**：群组动作通过 MC 通道发送 `GroupPacket`，服务端由 `GroupService` 统一校验并同步成员状态。同组音频仍无视距离（见 P3）。

**删掉的死代码**：原设计的"每人最多创建 3 个群组"永远触发不了——
`playerGroup` 已保证一人只能在一个群组，离开时所有权转移或群组解散。

---

## D · 按键可配置（v0.1.1，2026-12-08 完成）

| 变更 | 内容 |
|---|---|
| 需求 | 玩家能在 MC 控制设置里改说话键 / 耳语键，不再硬编码键码 |
| 实现 | 六个平台统一用 MC 原生 `KeyMapping`；Fabric 走 `KeyBindingHelper`，Forge/NeoForge 走 `RegisterKeyMappingsEvent` |
| 键位 | `key.xiaozhi_voice.push_to_talk`（默认 V）、`key.xiaozhi_voice.whisper`（默认左 Alt） |
| 分层 | `ClientEnvironment.isPushToTalkDown()` / `isWhisperDown()` 屏蔽平台差异，common 不碰 GLFW |
| 依赖 | Fabric 需 `fabric-key-binding-api-v1`（漏加会编译失败） |

**同期修复**：
- `gradle.properties` 里中文 `mod_description` 写进 mods.toml 变乱码 → 统一 `\uXXXX` 转义（Gradle 按 ISO-8859-1 读 properties）
- 首版 jar 只有 loader 自己的 class，装上就 `NoClassDefFoundError` → 三个 loader 的 `jar` 任务显式打包 `audio` / `protocol` / `common` 输出，CI 加 jar 内容校验
- tag push 不触发 Release → workflow 的 `on.push` 补 `tags: ['v*']`

---

## E · 衰减模型 / 语音激活 / HUD 文本版（v0.2.0，2026-12-08 完成）

| 需求 | 实现 |
|---|---|
| 衰减模型可选 | `ConfigKey.ATTENUATION_MODEL`，值 `LINEAR` / `INVERSE` / `THRESHOLD`；`Attenuation.byName()` 用 `Locale.ROOT` 转小写；客户端收到 `ConfigPacket` 立即 `setAttenuation()`，不重连不重启 |
| 为什么手写增益 | `SpatialSource` 把 `AL_ROLLOFF_FACTOR` 设为 0，禁用 OpenAL 自带衰减；`SpatialAudioEngine` 每帧按距离计算增益写 `AL_GAIN`，否则切换模型无法实时生效 |
| 语音激活（免按键） | `ConfigKey.ACTIVATION_MODE`：`PUSH_TO_TALK` / `VOICE_ACTIVITY`。后者录音常开，`MicRecorder` 内 VAD 判断，静音帧不发包；耳语仍是独立键位 |
| 客户端 HUD（文本版） | `HudRenderer` 生成状态文本（说话/耳语/群组/附近人数/触发方式），六个平台各自挂渲染事件 |
| 协议 | `Protocol.VERSION` 从 1 升到 **2**，旧的 `ConfigSnapshot` 新增两个字段且**追加在末尾**（否则编解码错位） |

**踩坑**：
- Forge 1.21.1 的 `RenderGuiEvent` 已被移除 → 改 `AddGuiOverlayLayersEvent`；
  NeoForge 1.21.1 用 `RegisterGuiLayersEvent`，两者事件名不同
- 学习了 Simple Voice Chat 的 HUD 交互形态（只看公开文档，不读源码）

---

## F · 玩家头像 HUD（v0.3.0，2026-12-08 完成）

| 需求 | 落地 |
|---|---|
| 真实皮肤头像 | 从 `AbstractClientPlayer` 取皮肤纹理：1.20.1 用 `getSkinTextureLocation()`，1.21.1 用 `getSkin().texture()`；画脸部 UV `(8,8)` + 帽子层 `(40,8)`，各 16×16 |
| 名字可设置 | 显示 `PlayerView.name()`（MC 显示名）；`hud.showNames=false` 可只留头像；名字超 12 字符截断 |
| 说话高亮 | `lastHeard` 时间戳 + 500ms 超时判定；说话者绿色描边 `0xFF55FF55` |
| 自己常驻 | `speakers()` 永远把自己排第一；没说话时半透明白描边 `0x60FFFFFF`，避免 HUD 整块消失、找不到拖拽把手 |
| 拖拽 + 保存 | `HudPosition` 记录按下偏移避免跳变，松手写 `config/xiaozhi-voice-client.properties`（`hud.x` / `hud.y` / `hud.showNames`），只在 dirty 时落盘 |
| 屏幕钳制 | `HudLayout.clampX/clampY` 按头像块尺寸算边界，至少留一行可见，换分辨率也拖得回来 |

**平台事件对照**：

| 平台 / 版本 | HUD 入口 |
|---|---|
| Fabric 1.20.1 / 1.21.1 | `HudRenderCallback.EVENT` |
| Forge / NeoForge 1.20.1 | `RenderGuiEvent.Post` |
| Forge 1.21.1 | `AddGuiOverlayLayersEvent` |
| NeoForge 1.21.1 | `RegisterGuiLayersEvent` |

**坑**：`level.getPlayerByUUID()` 返回 `Player`，必须转 `AbstractClientPlayer` 才能拿皮肤；
NeoForge 1.21.1 的 `FMLPaths` 在 `net.neoforged.fml.loading` 包下，不在旧包。

---

## 历史状态（截至 2026-12-08）

| 项 | 状态 |
|---|---|
| 6 平台 CI | 全绿（6 个构建 job + 1 个单测 job） |
| 单元测试 | **353 个**：audio 92 / protocol 81 / common 180（含真实 UDP 端到端） |
| Release | v0.1.0 / v0.1.1 / v0.2.0 / v0.3.0 均已发布并附 6 个 jar |
| 协议版本 | 2（0.2.0 起，0.3.0 兼容） |
| 待办 | 真实联机试听；客户端设置界面；P6~P9 剩余项；HUD 名字开关的游戏内入口 |

---

## v0.4.6 · 稳定性回归（2026-12-12，本地）

[版本说明](releases/v0.4.6.md) · [构建矩阵与命令](DEVELOPMENT.md#6-构建)

| 检查项 | 本轮修复与自动化证据 |
|---|---|
| 采集生命周期 | 停采、快速重启、零音量、切设备及测试回调隔离；模拟驱动阻塞与旧帧晚到 |
| 多人解码 | 按 UUID 隔离，128 路上限、5 秒闲置与静音/断线清理 |
| 空间播放 | 附近单声道定位、群组立体声；OpenAL Soft 空输出后端验证切换队列与声道数 |
| 编码与载荷 | 原生 Opus 模式热切换、重置、256～1275 字节上限；UDP 丢弃空帧和超限包 |
| 耳语 | 连接时同步、快速按下和松开不漏报 |
| 字幕起始帧 | 模拟延迟握手，验证缓存上限、按序发送、超时和静音丢弃 |
| 禁组与退组 | 保留组籍，允许主动离开；通过 UDP 回环验证禁组与在途包不转附近 |
| 保活与配置 | 仅变更时推送保活和群组开关，缩短周期有过渡宽限；广播上限不覆盖群距 |
| 握手与权限 | 强制握手和录音预留项默认关闭，兼容 Hello 不依赖 UDP；协议 v2 不变，六端资源版本 0.4.6 |

**本地结果**：Gradle 9.8.0 强制重跑三模块测试，JDK 21 / LWJGL 3.3.3 与 JDK 17 / LWJGL 3.3.1 各通过 **438 项**（audio 102、protocol 84、common 252），各 0 失败、0 错误、0 跳过。按 CI 的 Gradle 9.8.0 / 8.10.2、运行时 17 / 21 / 25 矩阵逐个离线构建，六端均成功。逐包校验 CRC、CI 的 13 个条目、关键新增类、元数据、版本资源及本项目字节码（Java 17 / 21）。

**环境记录**：本地 MSYS 缺少 `cygpath` 和 `unzip`，使用 Windows Gradle 启动器与 Python 标准库验包。首次离线测试未解析到 OpenAL 3.3.3 Windows 原生依赖，联网重跑成功。NeoForge 1.21.1 复用本机独立缓存和镜像初始化脚本，产物在 `neoforge/build/release-neo21/libs/`，其余在各模块的 `build/libs/`。本地日志和校验和位于 `build/verify-046/`，不随源码提交。

**实机待测**：实际声卡启停与热切换、多人移动时方位和音质、跨加载器联机、可选客户端进服与强制握手超时、本地房主豁免、弱网保活与真实字幕服务。未触发远程 CI 或发布。
