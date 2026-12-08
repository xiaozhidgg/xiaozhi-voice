# 开发文档

> 项目：xiaozhi-voice —— 我的世界（Java 版）距离语音聊天 mod
> mod id：`xiaozhi-voice`　命令：`/xiaozhivoice`
> 目标平台：Fabric / NeoForge / Forge × Minecraft 1.20.1 / 1.21.1（6 个构建目标）
> 许可证：MIT（复用的第三方代码保留原许可，见 [许可证与署名](#7-许可证与署名)）
> 仓库：https://github.com/xiaozhidgg/xiaozhi-voice（与 `vcconfig` addon 同仓库，分目录）

本文档面向参与开发的人，说明整体架构、模块划分、关键协议和实现约束。
任务拆分与进度见 [任务清单](TASKS.md)。

---

## 1. 设计目标

| 目标 | 说明 |
|---|---|
| **服务端单点配置** | 所有影响语音行为的配置只在服务端一份，客户端进服时自动获取，无需玩家手动配置 |
| **热重载** | OP 在游戏内改配置后立即生效，无需重启服务器 |
| **游戏内 UI 改配置** | OP 通过 GUI 修改服务端配置，不碰配置文件 |
| **客户端自动同步** | 配置变更后服务端主动推送给所有在线玩家，客户端自动应用 |
| **玩家零配置** | 玩家装上客户端 mod 即可用，进服自动连接语音服务 |
| **跨加载器互通** | Fabric / NeoForge / Forge 的玩家能在同一个服务器里互相通话 |

---

## 2. 架构总览

```
┌─────────────────────────────────────────────────────────────┐
│                        服务端 (Dedicated Server)             │
│                                                             │
│  ┌──────────────┐   ┌──────────────┐   ┌────────────────┐  │
│  │  ConfigStore │   │  VoiceServer │   │  ConfigGui     │  │
│  │  配置存储     │◄──┤  UDP 语音服务 │   │  OP 配置界面    │  │
│  │  + 热重载     │   │  认证/转发    │   │  (箱子 GUI)     │  │
│  └──────┬───────┘   └──────┬───────┘   └───────┬────────┘  │
│         │                  │                   │           │
│         └──────────────────┴───────────────────┘           │
│                            │                               │
│                    ┌───────▼────────┐                      │
│                    │  PacketRouter  │                      │
│                    │  MC 通道 + UDP │                      │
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
│  │ OpusEncoder 编码   │  │   │  │ OpusEncoder 编码   │     │
│  └─────────┬─────────┘  │   │  └─────────┬─────────┘     │
│            │            │   │            │               │
│  ┌─────────▼─────────┐  │   │  ┌─────────▼─────────┐     │
│  │ 3D 音频播放        │  │   │  │ 3D 音频播放        │     │
│  │ (OpenAL 空间定位)  │  │   │  │ (OpenAL 空间定位)  │     │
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

本项目与 `vcconfig`（SVC addon）是**同仓库的两个独立工程**：

```
xiaozhi-voice/                    # GitHub: xiaozhidgg/xiaozhi-voice
├── vcconfig/                     # 已有：Simple Voice Chat 配置管理 addon
│   ├── settings.gradle           # 独立 Gradle 工程
│   └── .github/workflows/        # 独立 CI（5 个目标）
└── xiaozhi-voice/                # 本项目：自研语音 mod
    ├── settings.gradle           # 独立 Gradle 工程
    ├── .github/workflows/        # 独立 CI（6 个目标）
    └── docs/
```

两个工程各自有独立的 `settings.gradle` 和 CI job，互不影响。
CI 触发时用路径过滤（`paths:`）避免互相触发。

### 3.0.1 本项目内部结构

```
xiaozhi-voice/
├── audio/              # 音频底层（复用 + 自研，无 MC 依赖）
│   ├── api/            # 接口定义
│   ├── opus/           # Opus 编解码
│   ├── mic/            # 麦克风采集
│   ├── speaker/        # 扬声器播放
│   ├── spatial/        # 3D 空间音频（自研）
│   ├── denoise/        # RNNoise 降噪（P7）
│   └── record/         # 录音（P7）
├── protocol/           # 协议定义（无 MC 依赖，跨加载器共用）
│   ├── packet/         # 包定义（编解码）
│   └── data/           # 数据结构（配置快照、玩家状态、群组）
├── common/             # 服务端与客户端共用逻辑
│   ├── config/         # 配置模型 + 热重载
│   ├── server/         # UDP 服务、认证、转发、群组、距离计算
│   ├── client/         # 客户端状态机、音频管线
│   └── gui/            # OP 配置 GUI
├── fabric/             # Fabric 平台适配
├── neoforge/           # NeoForge 平台适配
├── forge/              # Forge 平台适配
├── geyser/             # Bedrock 接入（P9）
└── docs/
```

### 3.1 `audio/` —— 音频底层

**来源**：改编自 [MC-U-Team/Voice-Chat](https://github.com/MC-U-Team/Voice-Chat) 的 `audio-client` 模块（Apache-2.0）。

**无 Minecraft 依赖**，可独立测试。

| 类 | 职责 | 来源 |
|---|---|---|
| `IOpusEncoder` / `IOpusDecoder` | 编解码接口 | 复用 |
| `PcmOpusEncoder` / `PcmOpusDecoder` | LWJGL Opus 封装 | 复用 |
| `MicroData` / `MicroRecorder` | 麦克风采集（`javax.sound`） | 复用 |
| `SpeakerData` / `SpeakerPlayer` | 扬声器播放（`javax.sound`） | 复用 |
| `SpatialAudio` | **3D 空间音频（OpenAL）** | **自研** |

**关键约束**：`audio-client` 原实现用 `javax.sound` 的 `SourceDataLine`，只能做平面播放。
3D 空间音频（距离衰减、方位、遮挡）必须用 OpenAL 另行实现，见 [3.6 空间音频](#36-空间音频)。

**关键接口契约**（复用部分，不可随意改动）：

```java
// 编码器：PCM → Opus
public interface IOpusEncoder extends NoExceptionCloseable {
    byte[] encode(byte[] pcm);   // 输入 960*2*2 字节 PCM（48kHz 立体声 20ms 帧）
    byte[] silence();            // 静音包，用于结束播放
}

// 解码器：Opus → PCM
public interface IOpusDecoder extends NoExceptionCloseable {
    byte[] decoder(byte[] opus);
}

// 采集：麦克风 → PCM
MicroData(String microName, int volume)
    boolean isAvailable()
    byte[] read(byte[] buffer)   // 阻塞读取
    void setMixer(String name)   // 切换输入设备

// 播放：PCM → 扬声器
SpeakerData(String speakerName, int volume)
    byte[] write(int id, byte[] array)   // id = 音频源 ID（每个说话者一个）
    void flush(int id)
```

### 3.2 `protocol/` —— 协议层

**无 Minecraft 依赖**，跨加载器共用同一份编解码实现，这是跨加载器互通的基础。

音频格式固定：**48kHz / 立体声 / 16-bit / 20ms 帧 / Opus 编码**。

20ms 帧意味着每包 PCM 为 `960 采样 × 2 声道 × 2 字节 = 3840 字节`，Opus 压缩后约 100~300 字节。

### 3.3 `common/config/` —— 配置系统

**这是本项目的核心需求之一**，设计要点：

1. **单一配置源**：所有配置只在服务端 `config/xiaozhi-voice/server.toml` 一份
2. **热重载**：改完立即生效，服务端运行时读取，不缓存
3. **配置快照**：客户端进服时收到完整快照，之后增量同步
4. **推送同步**：配置变更后服务端主动推送给所有在线玩家

配置分为三类，影响生效方式：

| 类别 | 生效方式 | 举例 |
|---|---|---|
| **实时** | 服务端每次发包时读取，改完下一帧生效 | 最大距离、耳语距离、群组开关、权限 |
| **需推送** | 服务端重发配置快照，客户端应用 | 编码模式、MTU、录音开关 |
| **需重连** | 客户端重连 UDP 语音服务后生效 | 语音端口、绑定地址 |

### 3.4 `common/server/` —— 服务端

**UDP 语音服务**（`VoiceServer`）职责：

- 监听独立 UDP 端口（默认 24454，可配置）
- 握手与认证（防伪造、防重放）
- 接收麦克风包 → 按距离/群组转发给目标玩家
- 保活（keep-alive）与超时清理
- 音频包加密（可选，AES）

**距离计算**（服务端做，不在客户端）：

```
1. 收到说话者的麦克风包
2. 遍历在线玩家，计算距离
3. 距离 > max_voice_distance → 丢弃
4. 距离 ≤ whisper_distance 且包标记为耳语 → 缩小转发范围
5. 其余情况 → 附加距离信息转发给目标玩家
```

**为什么距离计算在服务端**：客户端只负责按收到的距离信息做音量衰减，
这样服务端改距离配置能立即生效，客户端无需重连（对应配置分类的"实时"档）。

### 3.5 `common/client/` —— 客户端

**音频管线**：

```
麦克风 → MicroRecorder → OpusEncoder → UDP 发送
                                        ↓
扬声器 ← 3D 空间音频 ← OpusDecoder ← UDP 接收
```

**状态机**：`未连接 → 握手中 → 已认证 → 通话中`，支持自动重连。

### 3.6 空间音频

复用部分的 `SpeakerData` 只支持平面播放，3D 定位需自研：

- 用 LWJGL OpenAL 绑定（`org.lwjgl:lwjgl-openal`）
- 每个说话者一个音频源（Source），位置随玩家坐标实时更新
- 监听者（Listener）位置 = 本地玩家的相机位置
- 音量衰减：线性或反比模型，按配置选择
- 可选遮挡（方块遮挡时声音变闷）

---

## 4. 协议设计

### 4.1 MC 通道包（TCP）

| 包名 | 方向 | 用途 |
|---|---|---|
| `HelloPacket` | C→S | 客户端声明协议版本与兼容信息 |
| `WelcomePacket` | S→C | 服务端返回协议版本、语音 UDP 端口、密钥 |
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
| `KeepAlivePacket` | 双向 | 保活 |

**加密**：UDP 包用 AES-CBC 加密，密钥由 `SecretPacket` 下发。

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

| 键 | 类型 | 默认 | 生效 | 说明 |
|---|---|---|---|---|
| `port` | int | 24454 | 需重连 | UDP 语音端口 |
| `bind_address` | string | "" | 需重连 | 绑定地址，空 = 跟随 server.properties |
| `voice_host` | string | "" | 实时 | 客户端连接的语音地址（内网穿透用） |
| `max_voice_distance` | double | 48 | 实时 | 最大语音距离（方块） |
| `whisper_distance` | double | 24 | 实时 | 耳语距离 |
| `codec` | enum | VOIP | 需推送 | Opus 编码模式 |
| `mtu_size` | int | 1275 | 需推送 | 音频包最大字节数 |
| `enable_groups` | bool | true | 实时 | 是否允许群组 |
| `allow_recording` | bool | true | 需推送 | 是否允许客户端录音 |
| `keep_alive` | int | 1000 | 实时 | 保活间隔（毫秒） |
| `spectator_interaction` | bool | false | 实时 | 观战者能否通话 |
| `force_voice_chat` | bool | false | 实时 | 强制安装客户端 mod |
| `broadcast_range` | double | -1 | 实时 | 音频包广播范围，<0 = 跟随最大距离 |

### 5.2 配置推送流程

```
OP 在 GUI 改配置
      ↓
ConfigStore.set(key, value)  → 写入 TOML 文件 + 更新内存
      ↓
ConfigChangeEvent 触发
      ↓
   ┌──┴────────────────────────┐
   │  实时项：什么都不做         │  服务端下次发包即读取新值
   │  需推送项：广播 ConfigPacket │  所有在线玩家收到并应用
   │  需重连项：广播重连指令     │  客户端重连 UDP
   └──┬────────────────────────┘
      ↓
客户端应用新配置（无需退服）
```

### 5.3 OP 配置 GUI

**实现方式**：服务端箱子 GUI（自定义 `Container` 拦截点击），
**不注册 MenuType、不用 mixin**，客户端零改动。

**交互设计**：每个配置项占一行 9 格，把增减按钮做成独立格子。

```
[图标+名称+当前值] [-10] [-1] [+1] [+10] [重置] [ ] [ ] [ ]
```

**为什么不靠鼠标左右键区分增减**：服务端拦截容器点击时拿不到可靠的按键信息
（原版容器对左右键都传 `button=0`），所以把每个动作做成独立格子，
点哪个格子就是哪个动作。

**字符串项**（`voice_host`、`bind_address`）用命令输入：
`/xiaozhivoice set <key> <值>`。告示牌输入需 mixin 拦截回包，为保持零 mixin 而放弃。

---

## 6. 构建

### 6.1 工具链

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 17（1.20.1）/ 21（1.21.1） | 编译目标 |
| Gradle | 9.8.0 | Loom 1.19.x 要求 ≥9.8 |
| Fabric Loom | 1.19.x | Fabric 构建 |
| ModDevGradle | 2.0.x | NeoForge 构建 |
| ForgeGradle | 6.x | Forge 构建（**不支持 Gradle 9**） |

**工具链冲突**：Fabric Loom 要求 Gradle ≥9.8，而 ForgeGradle 不支持 Gradle 9。
两者无法共存于同一次构建，因此：
- Fabric / NeoForge 用 Gradle 9.8 + JVM 25 运行守护进程
- Forge 用 Gradle 8.10.2 + JVM 17/21
- `settings.gradle` 用 `-Pskip` 只包含本次构建的模块

### 6.2 构建命令

```bash
# 1.21.1
gradle :fabric:build   -Pmc=1.21.1 -Ploader=fabric   -Pskip=forge,neoforge
gradle :neoforge:build -Pmc=1.21.1 -Ploader=neoforge -Pskip=fabric,forge
gradle :forge:build    -Pmc=1.21.1 -Ploader=forge    -Pskip=fabric,neoforge

# 1.20.1
gradle :fabric:build   -Pmc=1.20.1 -Ploader=fabric   -Pskip=forge,neoforge
gradle :neoforge:build -Pmc=1.20.1 -Ploader=neoforge -Pskip=fabric,forge
gradle :forge:build    -Pmc=1.20.1 -Ploader=forge    -Pskip=fabric,neoforge
```

CI 用 GitHub Actions 矩阵编译 6 个目标，产物上传为 Artifacts。

> ⚠️ **1.20.1 的 NeoForge**：ModDevGradle 2.x 主要针对 1.20.2+，
> 1.20.1 可能需要用 ForgeGradle 的 NeoForge 变体或降级 ModDevGradle 版本。
> P0 阶段验证时若失败，降级为 5 个目标（1.20.1 只做 Fabric / Forge）。

### 6.3 settings.gradle 读参数的正确方式

settings 脚本里没有 `project` 对象，`Settings` 上也没有 `findProperty` 方法。
读 `-P` 参数必须用：

```groovy
def skip = providers.gradleProperty('skip').getOrElse('')
```

### 6.4 网络注意事项

`maven.neoforged.net` 在部分网络环境不可达（502），
`settings.gradle` 已配置 `maven.creeperhost.net` 镜像兜底。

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
| `org.lwjgl:lwjgl-opus` | BSD-3-Clause | Opus 编解码绑定 |
| `org.lwjgl:lwjgl-openal` | BSD-3-Clause | 3D 空间音频 |
| `de.maxhenkel.opus4j` | 待确认 | Opus 纯 Java 实现（备选） |
| `de.maxhenkel.rnnoise4j` | 待确认 | RNNoise 降噪（第三阶段） |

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
| UDP 端口需额外放行 | 服务器防火墙/云安全组需开 UDP 端口 | 文档说明，端口可配置 |
| NAT 穿透问题 | 内网穿透场景下客户端可能连不上 | 提供 `voice_host` 配置项 |
| IPv6 兼容性 | 部分环境 IPv6 下 UDP 不通 | 默认绑定 IPv4，可配置 |
| `javax.sound` 设备兼容性 | 少数声卡驱动异常 | 提供设备选择界面 + Java/OpenAL 双后端 |
| 跨版本协议兼容 | 客户端与服务端版本不匹配 | `HelloPacket` 握手校验，版本不兼容时提示 |
