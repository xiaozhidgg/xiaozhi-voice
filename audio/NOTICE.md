# 第三方代码声明

本目录（`audio/`）的部分代码改编自下列开源项目，按原许可证使用。

---

## MC-U-Team/Voice-Chat

- 仓库：https://github.com/MC-U-Team/Voice-Chat
- 许可证：Apache License 2.0（全文见本目录 `LICENSE`）
- 原版权：Copyright (c) MC-U-Team

### 改编的文件

| 本项目文件 | 原文件 | 改动说明 |
|---|---|---|
| `api/SafeCloseable.java` | `api/NoExceptionCloseable.java` | 重命名，行为不变 |
| `api/OpusEncoder.java` | `api/opus/IOpusEncoder.java` | 重命名，补文档 |
| `api/OpusDecoder.java` | `api/opus/IOpusDecoder.java` | 重命名，补文档 |
| `opus/LwjglOpusEncoder.java` | `opus/PcmOpusEncoder.java` | 用 `AudioFormat` 常量；检查创建/编码返回值；输入长度防护 |
| `opus/LwjglOpusDecoder.java` | `opus/PcmOpusDecoder.java` | 检查解码返回值；失败输出静音帧；长度上限防护 |
| `mic/Microphone.java` | `micro/MicroData.java` | 无设备时返回静音而非未初始化数据；失败重试间隔 |
| `mic/MicRecorder.java` | `micro/MicroRecorder.java` | `AtomicBoolean` 替代 volatile；停止时发静音帧；空包跳过 |
| `util/AudioUtil.java` | `util/AudioUtil.java` | 重写 `changeVolume` 溢出钳制；补注释 |
| `util/ThreadUtil.java` | `util/ThreadUtil.java` | 中断时保留标志而非抛 `AssertionError` |

### 未复用的部分

原项目的 `speaker/` 包（`SpeakerData`、`SpeakerPlayer`、`SpeakerBuffer`、
`SpeakerBufferPusher`、`SpeakerLineInfo`）**未复用**。

原因：它们基于 `javax.sound.sampled.SourceDataLine`，只能做平面播放，
无法定位声源；且 `SpeakerBufferPusher` 在设备不可用时会 while 空转吃满 CPU。
本项目的播放改用 OpenAL 实现 3D 空间音频，见 `spatial/SpatialAudioEngine.java`。

---

## 本项目的原创部分

以下文件为原创，适用项目根目录的 MIT 许可证：

- `AudioFormat.java`
- `spatial/Attenuation.java`
- `spatial/Vec3.java`
- `spatial/AlContext.java`
- `spatial/SpatialSource.java`
- `spatial/SpatialAudioEngine.java`
