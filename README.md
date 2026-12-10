# 小志语音 · Xiaozhi Voice

Minecraft 的距离语音聊天 mod。**服务端单点配置，客户端自动同步，改配置不用重启。**

支持 Fabric / NeoForge / Forge × MC 1.20.1 / 1.21.1，共 6 个组合。

---

## 特性

**距离衰减**
超出配置距离就听不到。耳语范围更小。跨维度完全静默。

**热重载**
所有配置存在内存里，读取方每次现读，不缓存。改完下一帧就生效，不用重启服务端。

**服务端单点配置 + 客户端自动同步**
玩家不需要改任何本地文件。OP 改完配置，`PUSH` 类项目立即推送给所有在线客户端。

**OP 游戏内改配置**
按 **G → 服务端配置** 打开原生设置页。`/xiaozhivoice` 聊天菜单和管理指令仍可用。

**语音群组**
组内语音只发给同组成员。群主可在群组界面拖动接收距离（5–512 格，最右端为无限，默认无限）；有限距离仅限同维度。6 位易读 ID（去掉了 I/O/0/1），方便口头分享。

**衰减模型可选**
三种曲线随服务端配置切换，改完立即生效：
- `LINEAR` 线性——距离越远越轻，音量随距离均匀下降
- `INVERSE` 反比——近处清晰、远处降得快，更接近真实
- `THRESHOLD` 阈值——范围内全音量、超出立刻静音，没有"听不清"的中间态

**语音激活（免按键）**
不想按 V 键？把 `activation_mode` 设成 `VOICE_ACTIVITY`，检测到人声自动发送。
静音帧直接丢弃不发包，所以不会把环境噪声传给队友。

**客户端 HUD（玩家头像）**
屏幕上显示正在说话的玩家头像（用真实皮肤），旁边带名字。
- 说话的人头像外圈亮绿描边
- 自己的头像常驻（不说话时白色描边），否则 HUD 会整块消失找不到把手
- **G → 客户端设置 → 常规 → HUD 设置 → 拖动头像位置**，松开自动保存；可重置位置。
- HUD 设置里可调整 50%–200% 缩放，选择头像和名字、仅头像或仅名字；也可开启群组成员常驻。说话目标提示独立设置，可选标签、纯文字、仅说话时显示或关闭。

参考了 [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) 的 HUD 设计。

**音质处理**
自动增益（远近说话音量一致）、噪声门（压掉环境底噪）、语音活动检测（静音时不发包，省带宽）。

**加密**
AES-128-GCM，每会话独立密钥，序号防重放。

---

## 安装

从 [Releases](../../releases) 下载对应组合的 jar：

| 加载器 | MC 版本 | 文件名 |
|---|---|---|
| Fabric | 1.21.1 | `xiaozhi-voice-fabric-1.21.1-*.jar` |
| Fabric | 1.20.1 | `xiaozhi-voice-fabric-1.20.1-*.jar` |
| NeoForge | 1.21.1 | `xiaozhi-voice-neoforge-1.21.1-*.jar` |
| NeoForge | 1.20.1 | `xiaozhi-voice-neoforge-1.20.1-*.jar` |
| Forge | 1.21.1 | `xiaozhi-voice-forge-1.21.1-*.jar` |
| Forge | 1.20.1 | `xiaozhi-voice-forge-1.20.1-*.jar` |

**服务端和所有想说话的客户端都要装同一个文件**——协议需要两端都有 mod。

没装 mod 的客户端仍能正常进服，只是听不到语音、也说不了话。

Fabric 还需要 [Fabric API](https://modrinth.com/mod/fabric-api)。

---

## 使用

### 1. 启动服务端

第一次启动会在 `config/xiaozhi-voice/server.toml` 生成配置：

```toml
port = 24454                  # UDP 语音端口，需在防火墙放行
max_voice_distance = 48.0     # 最大可听距离（格）
whisper_distance = 24.0       # 耳语距离
codec = "VOIP"                # 编码模式
enable_groups = true          # 允许语音群组
max_group_size = 16           # 群组人数上限
attenuation_model = "LINEAR"  # LINEAR / INVERSE / THRESHOLD
activation_mode = "PUSH_TO_TALK"  # PUSH_TO_TALK / VOICE_ACTIVITY
```

### 2. OP 改配置

按 **G → 服务端配置**，点任一设置进行编辑、保存或恢复默认。页内标明实时生效、保存后推送、需重启三种方式；端口和绑定地址要重启服务端。此入口只对 OP 显示。

也可以在游戏里执行：

```
/xiaozhivoice
```

打开可点击菜单，按生效方式分组着色（绿=实时、黄=需推送、红=需重启）：

```
▌ 实时生效（改完下一帧即生效）
  最大语音距离：48.0  [+] [-]
  耳语距离：24.0  [+] [-]

▌ 保存后自动推送给在线玩家
  编码模式：VOIP  [切换]

▌ 需重启服务端
  语音端口：24454  [+] [-]
```

也可以直接设值：

```
/xiaozhivoice set max_voice_distance 96
/xiaozhivoice set port 25565
/xiaozhivoice reset max_voice_distance    # 恢复单项默认
/xiaozhivoice resetall                    # 恢复全部默认
/xiaozhivoice push                        # 手动推送配置给所有在线玩家
/xiaozhivoice status                      # 查看运行状态
```

### 3. 说话

| 操作 | 默认按键 |
|---|---|
| 说话 | 按住 **V** |
| 耳语 | 按住 **左 Alt**（范围更小） |
| 麦克风闭麦 / 开麦 | **M** |
| 关闭 / 开启语音收听 | **J** |

说话、耳语和群组快捷键都能改：**选项 → 控制 → 小志语音**。改完自动保存到 `options.txt`。

耳语是独立键位而不是「说话 + 修饰键」的组合，所以可以绑到鼠标侧键或任何你顺手的键上。

未入群自动使用附近语音；加入群组后发给组内成员，无需再切换频道。「客户端设置 → 麦克风测试」可进行本机试听、服务器回环和阈值校准。服务器回环只回给发起者，显示收到回包时的 UDP 往返耗时，不包含采集和播放缓冲。

### 4. 群组

在游戏中按 **G** 打开「语音群组」，普通玩家也可以使用。可在 **选项 → 控制 → 小志语音** 里改键。

- **创建**：填写群组名，按需设置密码，选择公开或仅凭 ID 加入。
- **加入**：点击公开群组，或手动输入队友分享的 6 位 ID；带密码的群组需输入密码。
- **管理**：查看成员、复制 ID、离开群组；只有群主可以踢人或解散，操作前会提示确认。

群组是临时的，服务端重启即清空。

**本地音频与换肤**：G → 客户端设置 → 常规 → 音频设备可以换语音麦克风、输出，并到麦克风测试页试听。群员列表和音量页均可单独静音；取消静音恢复原音量。独立换肤的贴图放在资源包的 `assets/xiaozhi-voice/textures/gui/`，只影响本 Mod 的按钮、滑块和面板，未提供的贴图用默认外观。

---

## 从源码构建

需要 JDK 21（Forge 1.21.1 用 21，Fabric 需要 JVM 25 跑 Gradle，见下方说明）。

```bash
# Fabric 1.21.1
./gradlew :fabric:build -Pmc=1.21.1 -Ploader=fabric -Ptoolchain=21 -Pskip=forge,neoforge

# 产物在 fabric/build/libs/xiaozhi-voice-fabric-1.21.1-0.4.0.jar
```

`-Pskip` 让 Gradle 只加载需要的加载器插件——三个加载器的 Gradle 插件互相冲突，不能同时存在。

**工具链说明**：Fabric Loom 1.19.x 要求 Gradle ≥9.8 且守护进程跑 JVM 25，而 ForgeGradle 不支持 Gradle 9。所以六个组合用两套工具链：

| 组合 | Gradle | JVM | 编译目标 |
|---|---|---|---|
| Fabric 1.21.1 / 1.20.1 | 9.8.0 | 25 | 21 / 17 |
| NeoForge 1.21.1 | 9.8.0 | 25 | 21 |
| NeoForge 1.20.1、Forge | 8.10.2 | 17 或 21 | 17 / 21 |

CI 里已经配好，本地构建时按上表选。

---

## 项目结构

```
audio/        音频底层：Opus 编解码、OpenAL 3D、VAD/AGC/噪声门
protocol/     协议定义：包编解码、配置项、无 MC 依赖
common/       平台无关逻辑：UDP 服务、距离判定、群组、客户端状态机
common-mc/    MC 共享层：命令、菜单渲染、服务端管理器（三 loader 共用）
fabric/       Fabric 适配（1.21.1 / 1.20.1 分目录）
neoforge/     NeoForge 适配（同上）
forge/        Forge 适配（同上）
docs/         设计文档与任务清单
```

**为什么这么分层**：`audio` 和 `protocol` 和 `common` 完全不依赖 Minecraft，所以能跑单元测试。353 个测试里包含 21 个真实 UDP 端到端测试（真 socket、真认证、真加解密）。

`common-mc` 依赖 MC 但三个加载器共用，把命令、菜单、服务端装配这些"逻辑相同但要用 MC 类"的代码集中起来。

各 loader 目录只放网络适配——六个组合有**六套完全不同的网络 API**：

| 组合 | 通道构建方式 |
|---|---|
| Fabric 1.21.1 | `PayloadTypeRegistry` + `CustomPacketPayload` |
| Fabric 1.20.1 | `registerGlobalReceiver(Identifier, ...)` + `PacketByteBuf` |
| NeoForge 1.21.1 | `RegisterPayloadHandlersEvent` + `IPayloadContext` |
| NeoForge 1.20.1 | `SimpleChannel` + `NetworkEvent.Context` |
| Forge 1.21.1 | `ChannelBuilder` + `CustomPayloadEvent.Context` |
| Forge 1.20.1 | `SimpleChannel` + `NetworkEvent.Context` |

这部分无法共用，必须各写一份。

---

## 已知限制

- **还没做过真实联机测试**：所有验证都在单进程内完成（协议编解码、UDP 收发、距离判定、群组逻辑），没有真正起客户端听过声音。0.3.0 仍是"逻辑完备但未经实战"的版本。
- 群组不落盘，服务端重启即清空。

---

## 致谢

音频底层（Opus 编解码封装、OpenAL 3D 音频引擎）改编自 [MC-U-Team/Voice-Chat](https://github.com/MC-U-Team/Voice-Chat)（Apache-2.0），详见 `audio/LICENSE` 与 `audio/NOTICE.md`。

---

## 许可证

MIT
